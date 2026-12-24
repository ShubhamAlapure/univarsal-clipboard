import fs from 'node:fs/promises';
import path from 'node:path';
import { SupabaseClient } from '@supabase/supabase-js';
import { AppConfig } from '../config/env.js';
import { NotFoundError } from '../utils/errors.js';

export interface EncryptedBlobStorage {
  putObject(objectPath: string, data: Buffer): Promise<void>;
  getObject(objectPath: string): Promise<Buffer>;
  deleteObjects(objectPaths: string[]): Promise<void>;
  listObjects(prefix: string): Promise<string[]>;
  putTempChunk(uploadId: string, chunkIndex: number, data: Buffer): Promise<void>;
  assembleTempChunks(uploadId: string, totalChunks: number): Promise<Buffer>;
  cleanupTempChunks(uploadId: string): Promise<void>;
}

export class LocalEncryptedBlobStorage implements EncryptedBlobStorage {
  constructor(private readonly rootDir: string) {}

  private resolveSafePath(relativePath: string): string {
    const cleaned = path.normalize(relativePath).replace(/^(\.\.(\/|\\|$))+/, '');
    const full = path.resolve(this.rootDir, cleaned);
    const rootResolved = path.resolve(this.rootDir);
    if (!full.startsWith(rootResolved + path.sep) && full !== rootResolved) {
      throw new Error('Unsafe storage path');
    }
    return full;
  }

  async putObject(objectPath: string, data: Buffer): Promise<void> {
    const target = this.resolveSafePath(path.join('objects', objectPath));
    await fs.mkdir(path.dirname(target), { recursive: true });
    await fs.writeFile(target, data);
  }

  async getObject(objectPath: string): Promise<Buffer> {
    const target = this.resolveSafePath(path.join('objects', objectPath));
    try {
      return await fs.readFile(target);
    } catch {
      throw new NotFoundError('Encrypted image object not found', 'STORAGE_OBJECT_NOT_FOUND');
    }
  }

  async deleteObjects(objectPaths: string[]): Promise<void> {
    for (const objectPath of objectPaths) {
      if (!objectPath) continue;
      const target = this.resolveSafePath(path.join('objects', objectPath));
      await fs.rm(target, { force: true });
    }
  }

  async listObjects(prefix: string): Promise<string[]> {
    const cleanPrefix = prefix.replace(/^\/+|\/+$/g, '');
    const targetDir = this.resolveSafePath(path.join('objects', cleanPrefix));
    const results: string[] = [];

    const walk = async (dir: string, relBase: string): Promise<void> => {
      let entries;
      try {
        entries = await fs.readdir(dir, { withFileTypes: true });
      } catch {
        return;
      }
      for (const entry of entries) {
        const full = path.join(dir, entry.name);
        const rel = relBase ? `${relBase}/${entry.name}` : entry.name;
        if (entry.isDirectory()) {
          await walk(full, rel);
        } else if (entry.isFile()) {
          results.push(rel);
        }
      }
    };

    await walk(targetDir, cleanPrefix);
    return results;
  }

  async putTempChunk(uploadId: string, chunkIndex: number, data: Buffer): Promise<void> {
    const target = this.resolveSafePath(path.join('tmp_chunks', uploadId, `${chunkIndex}.part`));
    await fs.mkdir(path.dirname(target), { recursive: true });
    await fs.writeFile(target, data);
  }

  async assembleTempChunks(uploadId: string, totalChunks: number): Promise<Buffer> {
    const parts: Buffer[] = [];
    for (let i = 0; i < totalChunks; i++) {
      const target = this.resolveSafePath(path.join('tmp_chunks', uploadId, `${i}.part`));
      parts.push(await fs.readFile(target));
    }
    return Buffer.concat(parts);
  }

  async cleanupTempChunks(uploadId: string): Promise<void> {
    const dir = this.resolveSafePath(path.join('tmp_chunks', uploadId));
    await fs.rm(dir, { recursive: true, force: true });
  }
}

export class SupabaseEncryptedBlobStorage implements EncryptedBlobStorage {
  private readonly chunkFallback: LocalEncryptedBlobStorage;

  constructor(
    private readonly supabase: SupabaseClient,
    private readonly bucket: string,
    tempRootDir: string,
  ) {
    this.chunkFallback = new LocalEncryptedBlobStorage(tempRootDir);
  }

  async putObject(objectPath: string, data: Buffer): Promise<void> {
    const { error } = await this.supabase.storage
      .from(this.bucket)
      .upload(objectPath, data, {
        contentType: 'application/octet-stream',
        upsert: true,
      });
    if (error) {
      throw new Error(`Supabase storage upload failed: ${error.message}`);
    }
  }

  async getObject(objectPath: string): Promise<Buffer> {
    const { data, error } = await this.supabase.storage.from(this.bucket).download(objectPath);
    if (error || !data) {
      throw new NotFoundError('Encrypted image object not found', 'STORAGE_OBJECT_NOT_FOUND');
    }
    const arr = await data.arrayBuffer();
    return Buffer.from(arr);
  }

  async deleteObjects(objectPaths: string[]): Promise<void> {
    const clean = [...new Set(objectPaths.filter(Boolean))];
    if (clean.length === 0) return;

    const batchSize = 100;
    for (let i = 0; i < clean.length; i += batchSize) {
      const batch = clean.slice(i, i + batchSize);
      const { error } = await this.supabase.storage.from(this.bucket).remove(batch);
      if (error) {
        throw new Error(`Supabase storage delete failed: ${error.message}`);
      }
    }
  }

  async listObjects(prefix: string): Promise<string[]> {
    const cleanPrefix = prefix.replace(/^\/+|\/+$/g, '');
    const results: string[] = [];
    const queue: string[] = [cleanPrefix];
    const visited = new Set<string>();

    while (queue.length > 0) {
      const currentPrefix = queue.shift()!;
      if (visited.has(currentPrefix)) continue;
      visited.add(currentPrefix);

      let offset = 0;
      const limit = 100;
      while (true) {
        const { data, error } = await this.supabase.storage.from(this.bucket).list(currentPrefix, {
          limit,
          offset,
          sortBy: { column: 'name', order: 'asc' },
        });
        if (error) {
          throw new Error(`Supabase storage list failed: ${error.message}`);
        }
        if (!data || data.length === 0) break;

        for (const entry of data) {
          if (!entry.name || entry.name === '.' || entry.name === '..') continue;
          const fullPath = currentPrefix ? `${currentPrefix}/${entry.name}` : entry.name;
          if (!entry.id) {
            queue.push(fullPath);
          } else {
            results.push(fullPath);
          }
        }

        if (data.length < limit) break;
        offset += data.length;
      }
    }

    return results;
  }

  async putTempChunk(uploadId: string, chunkIndex: number, data: Buffer): Promise<void> {
    return this.chunkFallback.putTempChunk(uploadId, chunkIndex, data);
  }

  async assembleTempChunks(uploadId: string, totalChunks: number): Promise<Buffer> {
    return this.chunkFallback.assembleTempChunks(uploadId, totalChunks);
  }

  async cleanupTempChunks(uploadId: string): Promise<void> {
    return this.chunkFallback.cleanupTempChunks(uploadId);
  }
}

export function createBlobStorage(config: AppConfig, supabaseAdmin: SupabaseClient | null): EncryptedBlobStorage {
  if (config.STORAGE_PROVIDER === 'supabase' && supabaseAdmin) {
    return new SupabaseEncryptedBlobStorage(
      supabaseAdmin,
      config.SUPABASE_STORAGE_BUCKET,
      config.LOCAL_STORAGE_DIR,
    );
  }
  return new LocalEncryptedBlobStorage(config.LOCAL_STORAGE_DIR);
}
