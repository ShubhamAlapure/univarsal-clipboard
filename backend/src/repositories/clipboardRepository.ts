import { DatabasePool } from '../config/database.js';
import { ClipboardItem, ContentType, ImageUploadSession } from '../types/domain.js';

export class ClipboardRepository {
  constructor(private readonly pool: DatabasePool) {}

  async findByIdForUser(id: string, userId: string): Promise<ClipboardItem | null> {
    const res = await this.pool.query(
      `SELECT * FROM public.clipboard_items
       WHERE id = $1 AND user_id = $2`,
      [id, userId],
    );
    if (res.rowCount === 0) return null;
    return this.mapRow(res.rows[0]);
  }

  async findRecentDuplicate(params: {
    userId: string;
    contentHash: string;
    windowSeconds?: number;
  }): Promise<ClipboardItem | null> {
    const windowSecs = params.windowSeconds ?? 30;
    const res = await this.pool.query(
      `SELECT * FROM public.clipboard_items
       WHERE user_id = $1
         AND content_hash = $2
         AND created_at >= now() - ($3 * interval '1 second')
         AND (expires_at IS NULL OR expires_at > now() OR is_pinned = true)
       ORDER BY created_at DESC
       LIMIT 1`,
      [params.userId, params.contentHash, windowSecs],
    );
    if (res.rowCount === 0) return null;
    return this.mapRow(res.rows[0]);
  }

  async create(params: {
    id: string;
    userId: string;
    sourceDeviceId: string;
    sourceDeviceName: string;
    contentType: ContentType;
    encryptedContent: string | null;
    encryptionNonce: string;
    keyVersion: number;
    contentHash: string;
    storagePath: string | null;
    thumbnailPath: string | null;
    thumbnailNonce: string | null;
    mimeType: string | null;
    fileSize: number | null;
    imageWidth: number | null;
    imageHeight: number | null;
    isPinned: boolean;
    isFavorite: boolean;
    expiresAt: Date | null;
  }): Promise<ClipboardItem> {
    const res = await this.pool.query(
      `INSERT INTO public.clipboard_items (
         id, user_id, source_device_id, source_device_name, content_type,
         encrypted_content, encryption_nonce, key_version, content_hash,
         storage_path, thumbnail_path, thumbnail_nonce, mime_type, file_size,
         image_width, image_height, is_pinned, is_favorite, expires_at
       )
       VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10, $11, $12, $13, $14, $15, $16, $17, $18, $19)
       ON CONFLICT (id) DO UPDATE
         SET updated_at = public.clipboard_items.updated_at
       RETURNING *`,
      [
        params.id,
        params.userId,
        params.sourceDeviceId,
        params.sourceDeviceName,
        params.contentType,
        params.encryptedContent,
        params.encryptionNonce,
        params.keyVersion,
        params.contentHash,
        params.storagePath,
        params.thumbnailPath,
        params.thumbnailNonce,
        params.mimeType,
        params.fileSize,
        params.imageWidth,
        params.imageHeight,
        params.isPinned,
        params.isFavorite,
        params.expiresAt ? params.expiresAt.toISOString() : null,
      ],
    );
    return this.mapRow(res.rows[0]);
  }

  async list(params: {
    userId: string;
    contentType?: ContentType;
    deviceId?: string;
    pinned?: boolean;
    favorite?: boolean;
    since?: string;
    limit: number;
    offset: number;
  }): Promise<{ items: ClipboardItem[]; total: number }> {
    const clauses: string[] = [
      'user_id = $1',
      '(expires_at IS NULL OR expires_at > now() OR is_pinned = true)',
    ];
    const values: unknown[] = [params.userId];
    let idx = 2;

    if (params.contentType) {
      clauses.push(`content_type = $${idx++}`);
      values.push(params.contentType);
    }
    if (params.deviceId) {
      clauses.push(`source_device_id = $${idx++}`);
      values.push(params.deviceId);
    }
    if (params.pinned !== undefined) {
      clauses.push(`is_pinned = $${idx++}`);
      values.push(params.pinned);
    }
    if (params.favorite !== undefined) {
      clauses.push(`is_favorite = $${idx++}`);
      values.push(params.favorite);
    }
    if (params.since) {
      clauses.push(`created_at > $${idx++}`);
      values.push(params.since);
    }

    const whereClause = clauses.join(' AND ');

    const countRes = await this.pool.query(
      `SELECT count(*)::int AS total FROM public.clipboard_items WHERE ${whereClause}`,
      values,
    );
    const total = Number(countRes.rows[0]?.total ?? 0);

    const listRes = await this.pool.query(
      `SELECT * FROM public.clipboard_items
       WHERE ${whereClause}
       ORDER BY is_pinned DESC, created_at DESC
       LIMIT $${idx++} OFFSET $${idx++}`,
      [...values, params.limit, params.offset],
    );

    return {
      items: listRes.rows.map((r) => this.mapRow(r)),
      total,
    };
  }

  async updateFlags(params: {
    id: string;
    userId: string;
    isPinned?: boolean;
    isFavorite?: boolean;
    recomputedExpiresAt?: Date | null;
  }): Promise<ClipboardItem | null> {
    const res = await this.pool.query(
      `UPDATE public.clipboard_items
       SET is_pinned = COALESCE($3, is_pinned),
           is_favorite = COALESCE($4, is_favorite),
           expires_at = CASE
             WHEN $3 IS TRUE THEN NULL
             WHEN $3 IS FALSE THEN $5
             ELSE expires_at
           END
       WHERE id = $1 AND user_id = $2
       RETURNING *`,
      [
        params.id,
        params.userId,
        params.isPinned ?? null,
        params.isFavorite ?? null,
        params.recomputedExpiresAt ? params.recomputedExpiresAt.toISOString() : null,
      ],
    );
    if (res.rowCount === 0) return null;
    return this.mapRow(res.rows[0]);
  }

  async deleteById(id: string, userId: string): Promise<ClipboardItem | null> {
    const res = await this.pool.query(
      `DELETE FROM public.clipboard_items
       WHERE id = $1 AND user_id = $2
       RETURNING *`,
      [id, userId],
    );
    if (res.rowCount === 0) return null;
    return this.mapRow(res.rows[0]);
  }

  async deleteManyByIds(ids: string[], userId: string): Promise<ClipboardItem[]> {
    const res = await this.pool.query(
      `DELETE FROM public.clipboard_items
       WHERE user_id = $1 AND id = ANY($2::uuid[])
       RETURNING *`,
      [userId, ids],
    );
    return res.rows.map((r) => this.mapRow(r));
  }

  async clearForUser(userId: string, includePinned: boolean): Promise<ClipboardItem[]> {
    const res = await this.pool.query(
      `DELETE FROM public.clipboard_items
       WHERE user_id = $1
         ${includePinned ? '' : 'AND is_pinned = false'}
       RETURNING *`,
      [userId],
    );
    return res.rows.map((r) => this.mapRow(r));
  }

  async clearImagesForUser(userId: string, includePinned: boolean): Promise<ClipboardItem[]> {
    const res = await this.pool.query(
      `DELETE FROM public.clipboard_items
       WHERE user_id = $1
         AND content_type = 'image'
         ${includePinned ? '' : 'AND is_pinned = false'}
       RETURNING *`,
      [userId],
    );
    return res.rows.map((r) => this.mapRow(r));
  }

  async listActiveStoragePaths(userId: string): Promise<string[]> {
    const res = await this.pool.query(
      `SELECT storage_path, thumbnail_path
       FROM public.clipboard_items
       WHERE user_id = $1
         AND (storage_path IS NOT NULL OR thumbnail_path IS NOT NULL)`,
      [userId],
    );
    const paths: string[] = [];
    for (const row of res.rows) {
      if (row.storage_path) paths.push(String(row.storage_path));
      if (row.thumbnail_path) paths.push(String(row.thumbnail_path));
    }
    return paths;
  }

  async recalculateRetention(userId: string, retentionDays: number): Promise<void> {
    if (retentionDays === 0) {
      await this.pool.query(
        `UPDATE public.clipboard_items
         SET expires_at = NULL
         WHERE user_id = $1`,
        [userId],
      );
      return;
    }

    await this.pool.query(
      `UPDATE public.clipboard_items
       SET expires_at = created_at + ($2 * interval '1 day')
       WHERE user_id = $1 AND is_pinned = false`,
      [userId, retentionDays],
    );
  }

  async deleteExpired(limit = 500): Promise<ClipboardItem[]> {
    const res = await this.pool.query(
      `DELETE FROM public.clipboard_items
       WHERE id IN (
         SELECT id FROM public.clipboard_items
         WHERE expires_at IS NOT NULL
           AND expires_at <= now()
           AND is_pinned = false
         LIMIT $1
       )
       RETURNING *`,
      [limit],
    );
    return res.rows.map((r) => this.mapRow(r));
  }

  async getStorageUsageBytes(userId: string): Promise<number> {
    const res = await this.pool.query(
      `SELECT COALESCE(SUM(COALESCE(file_size, 0)), 0)::bigint AS total_bytes
       FROM public.clipboard_items
       WHERE user_id = $1`,
      [userId],
    );
    return Number(res.rows[0]?.total_bytes ?? 0);
  }

  // Image chunk upload session persistence
  async createUploadSession(params: {
    id: string;
    userId: string;
    deviceId: string;
    clipboardItemId: string;
    mimeType: string;
    totalSize: number;
    chunkSize: number;
    totalChunks: number;
    expiresAt: Date;
  }): Promise<ImageUploadSession> {
    const res = await this.pool.query(
      `INSERT INTO public.image_upload_sessions (
         id, user_id, device_id, clipboard_item_id, mime_type,
         total_size, chunk_size, total_chunks, expires_at
       )
       VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9)
       RETURNING *`,
      [
        params.id,
        params.userId,
        params.deviceId,
        params.clipboardItemId,
        params.mimeType,
        params.totalSize,
        params.chunkSize,
        params.totalChunks,
        params.expiresAt.toISOString(),
      ],
    );
    return this.mapUploadSession(res.rows[0]);
  }

  async findUploadSession(uploadId: string, userId: string): Promise<ImageUploadSession | null> {
    const res = await this.pool.query(
      `SELECT * FROM public.image_upload_sessions
       WHERE id = $1 AND user_id = $2`,
      [uploadId, userId],
    );
    if (res.rowCount === 0) return null;
    return this.mapUploadSession(res.rows[0]);
  }

  async recordUploadChunk(uploadId: string, userId: string, chunkIndex: number): Promise<ImageUploadSession | null> {
    const res = await this.pool.query(
      `UPDATE public.image_upload_sessions
       SET received_chunks = ARRAY(
         SELECT DISTINCT e FROM unnest(received_chunks || ARRAY[$3]::integer[]) AS e ORDER BY e
       )
       WHERE id = $1 AND user_id = $2 AND status = 'in_progress' AND expires_at > now()
       RETURNING *`,
      [uploadId, userId, chunkIndex],
    );
    if (res.rowCount === 0) return null;
    return this.mapUploadSession(res.rows[0]);
  }

  async markUploadCompleted(uploadId: string, userId: string): Promise<void> {
    await this.pool.query(
      `UPDATE public.image_upload_sessions SET status = 'completed' WHERE id = $1 AND user_id = $2`,
      [uploadId, userId],
    );
  }

  async expireStaleUploadSessions(): Promise<number> {
    const res = await this.pool.query(
      `UPDATE public.image_upload_sessions
       SET status = 'expired'
       WHERE status = 'in_progress' AND expires_at <= now()`,
    );
    return res.rowCount ?? 0;
  }

  private mapRow(row: Record<string, unknown>): ClipboardItem {
    return {
      id: String(row.id),
      userId: String(row.user_id),
      sourceDeviceId: row.source_device_id ? String(row.source_device_id) : null,
      sourceDeviceName: row.source_device_name ? String(row.source_device_name) : null,
      contentType: row.content_type as ContentType,
      encryptedContent: row.encrypted_content ? String(row.encrypted_content) : null,
      encryptionNonce: String(row.encryption_nonce),
      keyVersion: Number(row.key_version),
      contentHash: String(row.content_hash),
      storagePath: row.storage_path ? String(row.storage_path) : null,
      thumbnailPath: row.thumbnail_path ? String(row.thumbnail_path) : null,
      thumbnailNonce: row.thumbnail_nonce ? String(row.thumbnail_nonce) : null,
      mimeType: row.mime_type ? String(row.mime_type) : null,
      fileSize: row.file_size !== null && row.file_size !== undefined ? Number(row.file_size) : null,
      imageWidth: row.image_width !== null && row.image_width !== undefined ? Number(row.image_width) : null,
      imageHeight: row.image_height !== null && row.image_height !== undefined ? Number(row.image_height) : null,
      isPinned: Boolean(row.is_pinned),
      isFavorite: Boolean(row.is_favorite),
      createdAt: new Date(String(row.created_at)).toISOString(),
      updatedAt: new Date(String(row.updated_at)).toISOString(),
      expiresAt: row.expires_at ? new Date(String(row.expires_at)).toISOString() : null,
    };
  }

  private mapUploadSession(row: Record<string, unknown>): ImageUploadSession {
    return {
      id: String(row.id),
      userId: String(row.user_id),
      deviceId: String(row.device_id),
      clipboardItemId: String(row.clipboard_item_id),
      mimeType: String(row.mime_type),
      totalSize: Number(row.total_size),
      chunkSize: Number(row.chunk_size),
      totalChunks: Number(row.total_chunks),
      receivedChunks: Array.isArray(row.received_chunks)
        ? row.received_chunks.map((n) => Number(n))
        : [],
      status: row.status as ImageUploadSession['status'],
      expiresAt: new Date(String(row.expires_at)).toISOString(),
      createdAt: new Date(String(row.created_at)).toISOString(),
    };
  }
}
