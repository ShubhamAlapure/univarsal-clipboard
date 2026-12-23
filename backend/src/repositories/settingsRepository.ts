import { DatabasePool } from '../config/database.js';
import { ThemePreference, UserSettings } from '../types/domain.js';

export class SettingsRepository {
  constructor(private readonly pool: DatabasePool) {}

  async getOrCreate(userId: string): Promise<UserSettings> {
    const existing = await this.pool.query(
      `SELECT * FROM public.user_settings WHERE user_id = $1`,
      [userId],
    );
    if ((existing.rowCount ?? 0) > 0) {
      return this.mapRow(existing.rows[0]);
    }

    const inserted = await this.pool.query(
      `INSERT INTO public.user_settings (user_id)
       VALUES ($1)
       ON CONFLICT (user_id) DO UPDATE SET user_id = EXCLUDED.user_id
       RETURNING *`,
      [userId],
    );
    return this.mapRow(inserted.rows[0]);
  }

  async update(
    userId: string,
    patch: Partial<{
      autoSyncEnabled: boolean;
      textSyncEnabled: boolean;
      imageSyncEnabled: boolean;
      wifiOnlyImages: boolean;
      historyRetentionDays: 0 | 1 | 7 | 30;
      notificationsEnabled: boolean;
      theme: ThemePreference;
      sensitiveContentFilter: boolean;
    }>,
  ): Promise<UserSettings> {
    await this.getOrCreate(userId);
    const res = await this.pool.query(
      `UPDATE public.user_settings
       SET auto_sync_enabled = COALESCE($2, auto_sync_enabled),
           text_sync_enabled = COALESCE($3, text_sync_enabled),
           image_sync_enabled = COALESCE($4, image_sync_enabled),
           wifi_only_images = COALESCE($5, wifi_only_images),
           history_retention_days = COALESCE($6, history_retention_days),
           notifications_enabled = COALESCE($7, notifications_enabled),
           theme = COALESCE($8, theme),
           sensitive_content_filter = COALESCE($9, sensitive_content_filter)
       WHERE user_id = $1
       RETURNING *`,
      [
        userId,
        patch.autoSyncEnabled ?? null,
        patch.textSyncEnabled ?? null,
        patch.imageSyncEnabled ?? null,
        patch.wifiOnlyImages ?? null,
        patch.historyRetentionDays ?? null,
        patch.notificationsEnabled ?? null,
        patch.theme ?? null,
        patch.sensitiveContentFilter ?? null,
      ],
    );
    return this.mapRow(res.rows[0]);
  }

  private mapRow(row: Record<string, unknown>): UserSettings {
    return {
      id: String(row.id),
      userId: String(row.user_id),
      autoSyncEnabled: Boolean(row.auto_sync_enabled),
      textSyncEnabled: Boolean(row.text_sync_enabled),
      imageSyncEnabled: Boolean(row.image_sync_enabled),
      wifiOnlyImages: Boolean(row.wifi_only_images),
      historyRetentionDays: Number(row.history_retention_days) as 0 | 1 | 7 | 30,
      notificationsEnabled: Boolean(row.notifications_enabled),
      theme: row.theme as ThemePreference,
      sensitiveContentFilter: Boolean(row.sensitive_content_filter),
      createdAt: new Date(String(row.created_at)).toISOString(),
      updatedAt: new Date(String(row.updated_at)).toISOString(),
    };
  }
}
