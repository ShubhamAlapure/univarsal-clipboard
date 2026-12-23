import { ClipboardRepository } from '../repositories/clipboardRepository.js';
import { PairingRepository } from '../repositories/pairingRepository.js';
import { EncryptedBlobStorage } from '../repositories/storageRepository.js';
import { Logger } from '../utils/logger.js';

export class RetentionService {
  private timer: NodeJS.Timeout | null = null;

  constructor(
    private readonly clipboardRepo: ClipboardRepository,
    private readonly pairingRepo: PairingRepository,
    private readonly storage: EncryptedBlobStorage,
    private readonly logger: Logger,
  ) {}

  async runCleanupOnce(): Promise<{
    deletedItems: number;
    deletedStorageObjects: number;
    expiredPairingTokens: number;
    expiredUploadSessions: number;
  }> {
    const expiredItems = await this.clipboardRepo.deleteExpired(500);
    const paths = expiredItems
      .flatMap((i) => [i.storagePath, i.thumbnailPath])
      .filter((p): p is string => Boolean(p));

    if (paths.length > 0) {
      await this.storage.deleteObjects(paths);
    }

    const expiredPairingTokens = await this.pairingRepo.expireStaleTokens();
    const expiredUploadSessions = await this.clipboardRepo.expireStaleUploadSessions();

    return {
      deletedItems: expiredItems.length,
      deletedStorageObjects: paths.length,
      expiredPairingTokens,
      expiredUploadSessions,
    };
  }

  startScheduler(intervalMs = 5 * 60_000): void {
    if (this.timer) return;
    this.timer = setInterval(() => {
      void this.runCleanupOnce().catch((err) => {
        this.logger.error('Retention cleanup failed', {
          error: err instanceof Error ? err.message : String(err),
        });
      });
    }, intervalMs);
    this.timer.unref();
  }

  stopScheduler(): void {
    if (this.timer) {
      clearInterval(this.timer);
      this.timer = null;
    }
  }
}
