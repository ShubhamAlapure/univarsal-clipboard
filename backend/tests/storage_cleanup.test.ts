import { describe, expect, it, vi } from 'vitest';
import { SupabaseClient } from '@supabase/supabase-js';
import { SupabaseEncryptedBlobStorage } from '../src/repositories/storageRepository.js';

describe('SupabaseEncryptedBlobStorage listObjects and batched deleteObjects', () => {
  it('paginates listObjects across pages and nested virtual folders', async () => {
    const page1 = Array.from({ length: 100 }, (_, i) => ({
      id: `file-${i}`,
      name: `item-${i}.enc`,
    }));
    const page2 = [
      { id: null, name: 'nested' },
      { id: 'file-100', name: 'item-100.enc' },
    ];
    const nestedPage = [{ id: 'file-nested', name: 'deep.thumb.enc' }];

    const listMock = vi.fn(async (prefix: string, opts: { offset?: number }) => {
      if (prefix === 'user-1' && opts.offset === 0) return { data: page1, error: null };
      if (prefix === 'user-1' && opts.offset === 100) return { data: page2, error: null };
      if (prefix === 'user-1/nested' && opts.offset === 0) return { data: nestedPage, error: null };
      return { data: [], error: null };
    });

    const mockSupabase = {
      storage: {
        from: () => ({
          list: listMock,
        }),
      },
    } as unknown as SupabaseClient;

    const storage = new SupabaseEncryptedBlobStorage(mockSupabase, 'clipboard-images', '/tmp');
    const paths = await storage.listObjects('user-1');

    expect(paths).toHaveLength(102);
    expect(paths).toContain('user-1/item-0.enc');
    expect(paths).toContain('user-1/item-100.enc');
    expect(paths).toContain('user-1/nested/deep.thumb.enc');
    expect(listMock).toHaveBeenCalledTimes(3);
  });

  it('deduplicates and batches deleteObjects in chunks of 100 and surfaces errors', async () => {
    const removeMock = vi.fn(async () => ({ data: [], error: null }));
    const mockSupabase = {
      storage: {
        from: () => ({
          remove: removeMock,
        }),
      },
    } as unknown as SupabaseClient;

    const storage = new SupabaseEncryptedBlobStorage(mockSupabase, 'clipboard-images', '/tmp');
    const paths = Array.from({ length: 150 }, (_, i) => `user-1/obj-${i}.enc`);
    await storage.deleteObjects([...paths, 'user-1/obj-0.enc', '']);

    expect(removeMock).toHaveBeenCalledTimes(2);
    expect(removeMock.mock.calls[0][0]).toHaveLength(100);
    expect(removeMock.mock.calls[1][0]).toHaveLength(50);

    const failingRemove = vi.fn(async () => ({ data: null, error: { message: 'bucket unavailable' } }));
    const failingSupabase = {
      storage: {
        from: () => ({
          remove: failingRemove,
        }),
      },
    } as unknown as SupabaseClient;
    const failingStorage = new SupabaseEncryptedBlobStorage(failingSupabase, 'clipboard-images', '/tmp');
    await expect(failingStorage.deleteObjects(['user-1/a.enc'])).rejects.toThrow('Supabase storage delete failed: bucket unavailable');
  });
});
