import { SupabaseClient } from '@supabase/supabase-js';
import { ProfileRepository } from '../repositories/profileRepository.js';
import { DeviceRepository } from '../repositories/deviceRepository.js';
import { SettingsRepository } from '../repositories/settingsRepository.js';
import { ClipboardRepository } from '../repositories/clipboardRepository.js';
import { EncryptedBlobStorage } from '../repositories/storageRepository.js';
import { NotFoundError } from '../utils/errors.js';

export class AuthService {
  constructor(
    private readonly profileRepo: ProfileRepository,
    private readonly deviceRepo: DeviceRepository,
    private readonly settingsRepo: SettingsRepository,
    private readonly clipboardRepo: ClipboardRepository,
    private readonly storage: EncryptedBlobStorage,
    private readonly supabaseAdmin: SupabaseClient | null,
  ) {}

  async getMe(userId: string) {
    const profile = await this.profileRepo.findById(userId);
    if (!profile) {
      throw new NotFoundError('User profile not found', 'PROFILE_NOT_FOUND');
    }
    const [settings, devices, storageUsageBytes] = await Promise.all([
      this.settingsRepo.getOrCreate(userId),
      this.deviceRepo.listForUser(userId, false),
      this.clipboardRepo.getStorageUsageBytes(userId),
    ]);

    return {
      profile,
      settings,
      devices,
      storageUsageBytes,
    };
  }

  async deleteAccount(userId: string): Promise<void> {
    const items = await this.clipboardRepo.clearForUser(userId, true);
    const paths = items.flatMap((item) => [item.storagePath, item.thumbnailPath].filter((p): p is string => Boolean(p)));
    if (paths.length > 0) {
      await this.storage.deleteObjects(paths);
    }

    await this.profileRepo.deleteUserCascade(userId);

    if (this.supabaseAdmin) {
      await this.supabaseAdmin.auth.admin.deleteUser(userId);
    }
  }
}
