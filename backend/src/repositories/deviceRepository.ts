import { DatabasePool } from '../config/database.js';
import {
  ConnectionStatus,
  Device,
  DeviceKeyEnvelope,
  DeviceSyncState,
  Platform,
} from '../types/domain.js';

export class DeviceRepository {
  constructor(private readonly pool: DatabasePool) {}

  async register(params: {
    userId: string;
    deviceName: string;
    platform: Platform;
    devicePublicKey: string;
    appVersion: string;
    deviceFingerprint?: string;
  }): Promise<Device> {
    const client = await this.pool.connect();
    try {
      await client.query('BEGIN');

      if (params.deviceFingerprint) {
        const existing = await client.query(
          `SELECT id FROM public.devices
           WHERE user_id = $1 AND device_fingerprint = $2 AND is_active = true
           LIMIT 1`,
          [params.userId, params.deviceFingerprint],
        );

        if ((existing.rowCount ?? 0) > 0) {
          const existingId = String(existing.rows[0].id);
          const updated = await client.query(
            `UPDATE public.devices
             SET device_name = $2,
                 platform = $3,
                 device_public_key = $4,
                 app_version = $5,
                 last_seen_at = now()
             WHERE id = $1
             RETURNING *`,
            [
              existingId,
              params.deviceName,
              params.platform,
              params.devicePublicKey,
              params.appVersion,
            ],
          );

          await client.query(
            `INSERT INTO public.device_sync_state (device_id, user_id, connection_status, last_sync_at)
             VALUES ($1, $2, 'online', now())
             ON CONFLICT (device_id) DO UPDATE
               SET connection_status = 'online', last_sync_at = now()`,
            [existingId, params.userId],
          );

          await client.query('COMMIT');
          return this.mapDevice(updated.rows[0]);
        }
      }

      const inserted = await client.query(
        `INSERT INTO public.devices (
           user_id, device_name, platform, device_public_key, app_version, device_fingerprint
         )
         VALUES ($1, $2, $3, $4, $5, $6)
         RETURNING *`,
        [
          params.userId,
          params.deviceName,
          params.platform,
          params.devicePublicKey,
          params.appVersion,
          params.deviceFingerprint ?? null,
        ],
      );

      const device = this.mapDevice(inserted.rows[0]);

      await client.query(
        `INSERT INTO public.device_sync_state (device_id, user_id, connection_status, last_sync_at)
         VALUES ($1, $2, 'online', now())`,
        [device.id, params.userId],
      );

      await client.query('COMMIT');
      return device;
    } catch (error) {
      await client.query('ROLLBACK');
      throw error;
    } finally {
      client.release();
    }
  }

  async findByIdForUser(deviceId: string, userId: string): Promise<Device | null> {
    const res = await this.pool.query(
      `SELECT d.*, s.id AS sync_id, s.last_received_event_id, s.last_sync_at, s.connection_status, s.updated_at AS sync_updated_at
       FROM public.devices d
       LEFT JOIN public.device_sync_state s ON s.device_id = d.id
       WHERE d.id = $1 AND d.user_id = $2`,
      [deviceId, userId],
    );
    if (res.rowCount === 0) return null;
    return this.mapDeviceWithSyncState(res.rows[0]);
  }

  async listForUser(userId: string, includeRevoked = false): Promise<Device[]> {
    const res = await this.pool.query(
      `SELECT d.*, s.id AS sync_id, s.last_received_event_id, s.last_sync_at, s.connection_status, s.updated_at AS sync_updated_at
       FROM public.devices d
       LEFT JOIN public.device_sync_state s ON s.device_id = d.id
       WHERE d.user_id = $1
         ${includeRevoked ? '' : 'AND d.is_active = true'}
       ORDER BY d.created_at ASC`,
      [userId],
    );
    return res.rows.map((r) => this.mapDeviceWithSyncState(r));
  }

  async updateDevice(params: {
    deviceId: string;
    userId: string;
    deviceName?: string;
    appVersion?: string;
    devicePublicKey?: string;
    keyVersion?: number;
    connectionStatus?: ConnectionStatus;
  }): Promise<Device | null> {
    const client = await this.pool.connect();
    try {
      await client.query('BEGIN');

      const res = await client.query(
        `UPDATE public.devices
         SET device_name = COALESCE($3, device_name),
             app_version = COALESCE($4, app_version),
             device_public_key = COALESCE($5, device_public_key),
             key_version = COALESCE($6, key_version),
             last_seen_at = now()
         WHERE id = $1 AND user_id = $2 AND is_active = true
         RETURNING *`,
        [
          params.deviceId,
          params.userId,
          params.deviceName ?? null,
          params.appVersion ?? null,
          params.devicePublicKey ?? null,
          params.keyVersion ?? null,
        ],
      );

      if (res.rowCount === 0) {
        await client.query('ROLLBACK');
        return null;
      }

      if (params.connectionStatus) {
        await client.query(
          `UPDATE public.device_sync_state
           SET connection_status = $3,
               last_sync_at = now()
           WHERE device_id = $1 AND user_id = $2`,
          [params.deviceId, params.userId, params.connectionStatus],
        );
      }

      await client.query('COMMIT');
      return this.findByIdForUser(params.deviceId, params.userId);
    } catch (error) {
      await client.query('ROLLBACK');
      throw error;
    } finally {
      client.release();
    }
  }

  async touchLastSeen(deviceId: string, userId: string): Promise<void> {
    await this.pool.query(
      `UPDATE public.devices SET last_seen_at = now() WHERE id = $1 AND user_id = $2 AND is_active = true`,
      [deviceId, userId],
    );
  }

  async revokeDevice(deviceId: string, userId: string): Promise<Device | null> {
    const client = await this.pool.connect();
    try {
      await client.query('BEGIN');
      const res = await client.query(
        `UPDATE public.devices
         SET is_active = false,
             revoked_at = now()
         WHERE id = $1 AND user_id = $2
         RETURNING *`,
        [deviceId, userId],
      );
      if (res.rowCount === 0) {
        await client.query('ROLLBACK');
        return null;
      }

      await client.query(
        `UPDATE public.device_sync_state
         SET connection_status = 'revoked'
         WHERE device_id = $1 AND user_id = $2`,
        [deviceId, userId],
      );

      await client.query(
        `DELETE FROM public.device_key_envelopes
         WHERE target_device_id = $1 AND user_id = $2`,
        [deviceId, userId],
      );

      await client.query('COMMIT');
      return this.mapDevice(res.rows[0]);
    } catch (error) {
      await client.query('ROLLBACK');
      throw error;
    } finally {
      client.release();
    }
  }

  async updateSyncState(params: {
    deviceId: string;
    userId: string;
    lastReceivedEventId?: string;
    connectionStatus: ConnectionStatus;
  }): Promise<DeviceSyncState | null> {
    const res = await this.pool.query(
      `INSERT INTO public.device_sync_state (device_id, user_id, last_received_event_id, last_sync_at, connection_status)
       VALUES ($1, $2, $3, now(), $4)
       ON CONFLICT (device_id) DO UPDATE
         SET last_received_event_id = COALESCE(EXCLUDED.last_received_event_id, public.device_sync_state.last_received_event_id),
             last_sync_at = now(),
             connection_status = EXCLUDED.connection_status
       RETURNING *`,
      [params.deviceId, params.userId, params.lastReceivedEventId ?? null, params.connectionStatus],
    );
    if (res.rowCount === 0) return null;
    const row = res.rows[0];
    return {
      id: String(row.id),
      deviceId: String(row.device_id),
      userId: String(row.user_id),
      lastReceivedEventId: row.last_received_event_id ? String(row.last_received_event_id) : null,
      lastSyncAt: row.last_sync_at ? new Date(String(row.last_sync_at)).toISOString() : null,
      connectionStatus: row.connection_status as ConnectionStatus,
      updatedAt: new Date(String(row.updated_at)).toISOString(),
    };
  }

  async storeKeyEnvelopes(params: {
    userId: string;
    senderDeviceId: string;
    senderPublicKey: string;
    keyVersion: number;
    envelopes: Array<{ targetDeviceId: string; wrappedVaultKey: string; wrapNonce: string }>;
  }): Promise<DeviceKeyEnvelope[]> {
    const client = await this.pool.connect();
    try {
      await client.query('BEGIN');
      const saved: DeviceKeyEnvelope[] = [];

      for (const env of params.envelopes) {
        const res = await client.query(
          `INSERT INTO public.device_key_envelopes (
             user_id, target_device_id, sender_device_id, sender_public_key,
             wrapped_vault_key, wrap_nonce, context_salt, key_version
           )
           VALUES ($1, $2, $3, $4, $5, $6, 'rotate', $7)
           ON CONFLICT (target_device_id, key_version) DO UPDATE
             SET sender_device_id = EXCLUDED.sender_device_id,
                 sender_public_key = EXCLUDED.sender_public_key,
                 wrapped_vault_key = EXCLUDED.wrapped_vault_key,
                 wrap_nonce = EXCLUDED.wrap_nonce,
                 context_salt = 'rotate'
           RETURNING *`,
          [
            params.userId,
            env.targetDeviceId,
            params.senderDeviceId,
            params.senderPublicKey,
            env.wrappedVaultKey,
            env.wrapNonce,
            params.keyVersion,
          ],
        );
        saved.push(this.mapKeyEnvelope(res.rows[0]));
      }

      await client.query(
        `UPDATE public.devices SET key_version = $2 WHERE user_id = $1 AND is_active = true`,
        [params.userId, params.keyVersion],
      );

      await client.query('COMMIT');
      return saved;
    } catch (error) {
      await client.query('ROLLBACK');
      throw error;
    } finally {
      client.release();
    }
  }

  async getKeyEnvelopesForDevice(deviceId: string, userId: string): Promise<DeviceKeyEnvelope[]> {
    const res = await this.pool.query(
      `SELECT * FROM public.device_key_envelopes
       WHERE target_device_id = $1 AND user_id = $2
       ORDER BY key_version DESC`,
      [deviceId, userId],
    );
    return res.rows.map((r) => this.mapKeyEnvelope(r));
  }

  private mapDevice(row: Record<string, unknown>): Device {
    return {
      id: String(row.id),
      userId: String(row.user_id),
      deviceName: String(row.device_name),
      platform: row.platform as Platform,
      devicePublicKey: String(row.device_public_key),
      appVersion: String(row.app_version),
      deviceFingerprint: row.device_fingerprint ? String(row.device_fingerprint) : null,
      keyVersion: Number(row.key_version),
      lastSeenAt: new Date(String(row.last_seen_at)).toISOString(),
      isActive: Boolean(row.is_active),
      revokedAt: row.revoked_at ? new Date(String(row.revoked_at)).toISOString() : null,
      createdAt: new Date(String(row.created_at)).toISOString(),
    };
  }

  private mapDeviceWithSyncState(row: Record<string, unknown>): Device {
    const base = this.mapDevice(row);
    base.syncState = row.sync_id
      ? {
          id: String(row.sync_id),
          deviceId: base.id,
          userId: base.userId,
          lastReceivedEventId: row.last_received_event_id ? String(row.last_received_event_id) : null,
          lastSyncAt: row.last_sync_at ? new Date(String(row.last_sync_at)).toISOString() : null,
          connectionStatus: (row.connection_status as ConnectionStatus) ?? 'offline',
          updatedAt: new Date(String(row.sync_updated_at)).toISOString(),
        }
      : null;
    return base;
  }

  private mapKeyEnvelope(row: Record<string, unknown>): DeviceKeyEnvelope {
    return {
      id: String(row.id),
      userId: String(row.user_id),
      targetDeviceId: String(row.target_device_id),
      senderDeviceId: String(row.sender_device_id),
      senderPublicKey: String(row.sender_public_key),
      wrappedVaultKey: String(row.wrapped_vault_key),
      wrapNonce: String(row.wrap_nonce),
      contextSalt: row.context_salt ? String(row.context_salt) : 'rotate',
      keyVersion: Number(row.key_version),
      createdAt: new Date(String(row.created_at)).toISOString(),
    };
  }
}
