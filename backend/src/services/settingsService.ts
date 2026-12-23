import { ClipboardRepository } from '../repositories/clipboardRepository.js';
import { SettingsRepository } from '../repositories/settingsRepository.js';
import { ThemePreference } from '../types/domain.js';
import { RealtimeHub } from '../websocket/realtimeServer.js';

export class SettingsService {
  constructor(
    private readonly settingsRepo: SettingsRepository,
    private readonly clipboardRepo: ClipboardRepository,
    private readonly realtimeHub: RealtimeHub,
  ) {}

  async getSettings(userId: string) {
    return this.settingsRepo.getOrCreate(userId);
  }

  async updateSettings(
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
    sourceDeviceId?: string,
  ) {
    const updated = await this.settingsRepo.update(userId, patch);

    if (patch.historyRetentionDays !== undefined) {
      await this.clipboardRepo.recalculateRetention(userId, patch.historyRetentionDays);
    }

    await this.realtimeHub.broadcast({
      event: 'settings.updated',
      userId,
      sourceDeviceId: sourceDeviceId ?? null,
      timestamp: new Date().toISOString(),
      payload: { settings: updated },
    });

    return updated;
  }
}
