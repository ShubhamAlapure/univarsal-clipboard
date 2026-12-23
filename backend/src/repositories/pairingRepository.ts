import { DatabasePool } from '../config/database.js';
import { PairingStatus, PairingTokenRecord } from '../types/domain.js';

export class PairingRepository {
  constructor(private readonly pool: DatabasePool) {}

  async createToken(params: {
    userId: string;
    sourceDeviceId: string;
    tokenHash: string;
    shortCodeHash: string;
    sourcePublicKey: string;
    keyVersion: number;
    expiresAt: Date;
  }): Promise<PairingTokenRecord> {
    const res = await this.pool.query(
      `INSERT INTO public.device_pairing_tokens (
         user_id, source_device_id, token_hash, short_code_hash,
         source_public_key, key_version, status, expires_at
       )
       VALUES ($1, $2, $3, $4, $5, $6, 'pending', $7)
       RETURNING *`,
      [
        params.userId,
        params.sourceDeviceId,
        params.tokenHash,
        params.shortCodeHash,
        params.sourcePublicKey,
        params.keyVersion,
        params.expiresAt.toISOString(),
      ],
    );
    return this.mapRow(res.rows[0]);
  }

  async consumeTokenAtomically(params: {
    userId: string;
    tokenHash?: string;
    shortCodeHash?: string;
    targetDeviceId: string;
    targetPublicKey: string;
  }): Promise<PairingTokenRecord | null> {
    const condition = params.tokenHash ? 'token_hash = $2' : 'short_code_hash = $2';
    const hashValue = params.tokenHash ?? params.shortCodeHash!;

    const res = await this.pool.query(
      `UPDATE public.device_pairing_tokens
       SET target_device_id = $3,
           target_public_key = $4,
           status = 'consumed',
           consumed_at = now()
       WHERE user_id = $1
         AND ${condition}
         AND status = 'pending'
         AND expires_at > now()
         AND source_device_id <> $3
       RETURNING *`,
      [params.userId, hashValue, params.targetDeviceId, params.targetPublicKey],
    );

    if (res.rowCount === 0) return null;
    return this.mapRow(res.rows[0]);
  }

  async completePairing(params: {
    pairingId: string;
    userId: string;
    wrappedVaultKey: string;
    wrapNonce: string;
    keyVersion: number;
  }): Promise<PairingTokenRecord | null> {
    const client = await this.pool.connect();
    try {
      await client.query('BEGIN');

      const res = await client.query(
        `UPDATE public.device_pairing_tokens
         SET wrapped_vault_key = $3,
             wrap_nonce = $4,
             key_version = $5,
             status = 'completed',
             completed_at = now()
         WHERE id = $1
           AND user_id = $2
           AND status = 'consumed'
           AND expires_at > now()
         RETURNING *`,
        [params.pairingId, params.userId, params.wrappedVaultKey, params.wrapNonce, params.keyVersion],
      );

      if (res.rowCount === 0) {
        await client.query('ROLLBACK');
        return null;
      }

      const record = this.mapRow(res.rows[0]);

      if (record.targetDeviceId) {
        await client.query(
          `INSERT INTO public.device_key_envelopes (
             user_id, target_device_id, sender_device_id, sender_public_key,
             wrapped_vault_key, wrap_nonce, context_salt, key_version
           )
           VALUES ($1, $2, $3, $4, $5, $6, $7, $8)
           ON CONFLICT (target_device_id, key_version) DO UPDATE
             SET sender_device_id = EXCLUDED.sender_device_id,
                 sender_public_key = EXCLUDED.sender_public_key,
                 wrapped_vault_key = EXCLUDED.wrapped_vault_key,
                 wrap_nonce = EXCLUDED.wrap_nonce,
                 context_salt = EXCLUDED.context_salt`,
          [
            record.userId,
            record.targetDeviceId,
            record.sourceDeviceId,
            record.sourcePublicKey,
            params.wrappedVaultKey,
            params.wrapNonce,
            record.id,
            params.keyVersion,
          ],
        );

        await client.query(
          `UPDATE public.devices SET key_version = $2 WHERE id = $1 AND user_id = $3`,
          [record.targetDeviceId, params.keyVersion, record.userId],
        );
      }

      await client.query('COMMIT');
      return record;
    } catch (error) {
      await client.query('ROLLBACK');
      throw error;
    } finally {
      client.release();
    }
  }

  async findByIdForUser(pairingId: string, userId: string): Promise<PairingTokenRecord | null> {
    const res = await this.pool.query(
      `SELECT * FROM public.device_pairing_tokens WHERE id = $1 AND user_id = $2`,
      [pairingId, userId],
    );
    if (res.rowCount === 0) return null;
    const record = this.mapRow(res.rows[0]);
    if (record.status === 'pending' && new Date(record.expiresAt).getTime() <= Date.now()) {
      await this.pool.query(
        `UPDATE public.device_pairing_tokens SET status = 'expired' WHERE id = $1 AND status = 'pending'`,
        [pairingId],
      );
      record.status = 'expired';
    }
    return record;
  }

  async listRecentForUser(userId: string): Promise<PairingTokenRecord[]> {
    const res = await this.pool.query(
      `SELECT * FROM public.device_pairing_tokens
       WHERE user_id = $1
       ORDER BY created_at DESC
       LIMIT 20`,
      [userId],
    );
    return res.rows.map((r) => this.mapRow(r));
  }

  async expireStaleTokens(): Promise<number> {
    const res = await this.pool.query(
      `UPDATE public.device_pairing_tokens
       SET status = 'expired'
       WHERE status = 'pending' AND expires_at <= now()`,
    );
    return res.rowCount ?? 0;
  }

  private mapRow(row: Record<string, unknown>): PairingTokenRecord {
    return {
      id: String(row.id),
      userId: String(row.user_id),
      sourceDeviceId: String(row.source_device_id),
      targetDeviceId: row.target_device_id ? String(row.target_device_id) : null,
      sourcePublicKey: String(row.source_public_key),
      targetPublicKey: row.target_public_key ? String(row.target_public_key) : null,
      wrappedVaultKey: row.wrapped_vault_key ? String(row.wrapped_vault_key) : null,
      wrapNonce: row.wrap_nonce ? String(row.wrap_nonce) : null,
      keyVersion: Number(row.key_version),
      status: row.status as PairingStatus,
      expiresAt: new Date(String(row.expires_at)).toISOString(),
      consumedAt: row.consumed_at ? new Date(String(row.consumed_at)).toISOString() : null,
      completedAt: row.completed_at ? new Date(String(row.completed_at)).toISOString() : null,
      createdAt: new Date(String(row.created_at)).toISOString(),
    };
  }
}
