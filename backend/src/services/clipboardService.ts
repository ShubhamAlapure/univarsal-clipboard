import { v4 as uuidv4 } from 'uuid';
import { AppConfig } from '../config/env.js';
import { assertValidBase64WithLength } from '../encryption/envelope.js';
import { ClipboardRepository } from '../repositories/clipboardRepository.js';
import { DeviceRepository } from '../repositories/deviceRepository.js';
import { SettingsRepository } from '../repositories/settingsRepository.js';
import { EncryptedBlobStorage } from '../repositories/storageRepository.js';
import { ContentType, Device } from '../types/domain.js';
import { BadRequestError, NotFoundError, PayloadTooLargeError } from '../utils/errors.js';
import { RealtimeHub } from '../websocket/realtimeServer.js';

export class ClipboardService {
  constructor(
    private readonly clipboardRepo: ClipboardRepository,
    private readonly settingsRepo: SettingsRepository,
    private readonly deviceRepo: DeviceRepository,
    private readonly storage: EncryptedBlobStorage,
    private readonly realtimeHub: RealtimeHub,
    private readonly config: AppConfig,
  ) {}

  async createTextItem(params: {
    userId: string;
    device: Device;
    id?: string;
    contentType: ContentType;
    encryptedContent?: string;
    encryptionNonce: string;
    keyVersion: number;
    contentHash: string;
    mimeType?: string;
    fileSize?: number;
    isPinned: boolean;
    isFavorite: boolean;
  }) {
    if (params.contentType === 'image') {
      throw new BadRequestError('Use /api/v1/images/upload for image items', 'USE_IMAGE_UPLOAD');
    }
    if (!params.encryptedContent) {
      throw new BadRequestError('encryptedContent is required for text clipboard items', 'MISSING_CONTENT');
    }

    assertValidBase64WithLength(params.encryptionNonce, 'encryptionNonce', { exactBytes: 12 });
    const cipherBuf = assertValidBase64WithLength(params.encryptedContent, 'encryptedContent', {
      minBytes: 16, // minimum 16-byte GCM auth tag
    });

    if (cipherBuf.length > this.config.CLIPBOARD_MAX_TEXT_BYTES + 16) {
      throw new PayloadTooLargeError('Clipboard text item exceeds size limit', 'CLIPBOARD_TEXT_TOO_LARGE');
    }

    // Prevent duplicate / sync-loop re-ingestion using keyed content_hash & explicit event ID
    if (params.id) {
      const existingById = await this.clipboardRepo.findByIdForUser(params.id, params.userId);
      if (existingById) {
        return { item: existingById, deduplicated: true };
      }
    }

    const recentDup = await this.clipboardRepo.findRecentDuplicate({
      userId: params.userId,
      contentHash: params.contentHash,
      windowSeconds: 30,
    });
    if (recentDup) {
      return { item: recentDup, deduplicated: true };
    }

    const settings = await this.settingsRepo.getOrCreate(params.userId);
    const expiresAt = this.computeExpiresAt(params.isPinned, settings.historyRetentionDays);

    const item = await this.clipboardRepo.create({
      id: params.id ?? uuidv4(),
      userId: params.userId,
      sourceDeviceId: params.device.id,
      sourceDeviceName: params.device.deviceName,
      contentType: params.contentType,
      encryptedContent: params.encryptedContent,
      encryptionNonce: params.encryptionNonce,
      keyVersion: params.keyVersion,
      contentHash: params.contentHash,
      storagePath: null,
      thumbnailPath: null,
      thumbnailNonce: null,
      mimeType: params.mimeType ?? 'text/plain',
      fileSize: params.fileSize ?? Math.max(0, cipherBuf.length - 16),
      imageWidth: null,
      imageHeight: null,
      isPinned: params.isPinned,
      isFavorite: params.isFavorite,
      expiresAt,
    });

    await this.deviceRepo.updateSyncState({
      deviceId: params.device.id,
      userId: params.userId,
      lastReceivedEventId: item.id,
      connectionStatus: 'online',
    });

    await this.realtimeHub.broadcast({
      event: 'clipboard.created',
      userId: params.userId,
      sourceDeviceId: params.device.id,
      timestamp: new Date().toISOString(),
      payload: { item },
    });

    return { item, deduplicated: false };
  }

  async listItems(params: {
    userId: string;
    contentType?: ContentType;
    deviceId?: string;
    pinned?: boolean;
    favorite?: boolean;
    since?: string;
    limit: number;
    offset: number;
  }) {
    return this.clipboardRepo.list(params);
  }

  async getItem(userId: string, itemId: string) {
    const item = await this.clipboardRepo.findByIdForUser(itemId, userId);
    if (!item) {
      throw new NotFoundError('Clipboard item not found', 'CLIPBOARD_ITEM_NOT_FOUND');
    }
    return item;
  }

  async updateItem(params: {
    userId: string;
    deviceId?: string;
    itemId: string;
    isPinned?: boolean;
    isFavorite?: boolean;
  }) {
    const existing = await this.clipboardRepo.findByIdForUser(params.itemId, params.userId);
    if (!existing) {
      throw new NotFoundError('Clipboard item not found', 'CLIPBOARD_ITEM_NOT_FOUND');
    }

    let recomputedExpiresAt: Date | null | undefined;
    if (params.isPinned === false) {
      const settings = await this.settingsRepo.getOrCreate(params.userId);
      if (settings.historyRetentionDays > 0) {
        recomputedExpiresAt = new Date(
          new Date(existing.createdAt).getTime() + settings.historyRetentionDays * 86_400_000,
        );
      } else {
        recomputedExpiresAt = null;
      }
    }

    const updated = await this.clipboardRepo.updateFlags({
      id: params.itemId,
      userId: params.userId,
      isPinned: params.isPinned,
      isFavorite: params.isFavorite,
      recomputedExpiresAt,
    });
    if (!updated) {
      throw new NotFoundError('Clipboard item not found', 'CLIPBOARD_ITEM_NOT_FOUND');
    }

    await this.realtimeHub.broadcast({
      event: 'clipboard.updated',
      userId: params.userId,
      sourceDeviceId: params.deviceId ?? null,
      timestamp: new Date().toISOString(),
      payload: { item: updated },
    });

    return updated;
  }

  async deleteItem(userId: string, itemId: string, deviceId?: string) {
    const deleted = await this.clipboardRepo.deleteById(itemId, userId);
    if (!deleted) {
      throw new NotFoundError('Clipboard item not found', 'CLIPBOARD_ITEM_NOT_FOUND');
    }

    const objectPaths = [deleted.storagePath, deleted.thumbnailPath].filter((p): p is string => Boolean(p));
    if (objectPaths.length > 0) {
      await this.storage.deleteObjects(objectPaths);
    }

    await this.realtimeHub.broadcast({
      event: 'clipboard.deleted',
      userId,
      sourceDeviceId: deviceId ?? null,
      timestamp: new Date().toISOString(),
      payload: { itemId },
    });

    return deleted;
  }

  async bulkDeleteItems(userId: string, ids: string[], deviceId?: string) {
    const deleted = await this.clipboardRepo.deleteManyByIds(ids, userId);
    const objectPaths = deleted
      .flatMap((d) => [d.storagePath, d.thumbnailPath])
      .filter((p): p is string => Boolean(p));

    if (objectPaths.length > 0) {
      await this.storage.deleteObjects(objectPaths);
    }

    for (const item of deleted) {
      await this.realtimeHub.broadcast({
        event: 'clipboard.deleted',
        userId,
        sourceDeviceId: deviceId ?? null,
        timestamp: new Date().toISOString(),
        payload: { itemId: item.id },
      });
    }

    return { deletedIds: deleted.map((d) => d.id), deletedCount: deleted.length };
  }

  async clearHistory(userId: string, includePinned: boolean, deviceId?: string) {
    const deleted = await this.clipboardRepo.clearForUser(userId, includePinned);
    const objectPaths = deleted
      .flatMap((d) => [d.storagePath, d.thumbnailPath])
      .filter((p): p is string => Boolean(p));

    if (objectPaths.length > 0) {
      await this.storage.deleteObjects(objectPaths);
    }

    await this.realtimeHub.broadcast({
      event: 'clipboard.cleared',
      userId,
      sourceDeviceId: deviceId ?? null,
      timestamp: new Date().toISOString(),
      payload: {
        includePinned,
        deletedCount: deleted.length,
      },
    });

    return { deletedCount: deleted.length };
  }

  async acknowledgeSync(params: {
    userId: string;
    deviceId: string;
    lastReceivedEventId?: string;
    connectionStatus: 'online' | 'syncing' | 'paused' | 'offline';
  }) {
    const state = await this.deviceRepo.updateSyncState({
      deviceId: params.deviceId,
      userId: params.userId,
      lastReceivedEventId: params.lastReceivedEventId,
      connectionStatus: params.connectionStatus,
    });
    if (!state) {
      throw new NotFoundError('Device sync state not found', 'SYNC_STATE_NOT_FOUND');
    }
    return state;
  }

  private computeExpiresAt(isPinned: boolean, retentionDays: number): Date | null {
    if (isPinned || retentionDays === 0) {
      return null;
    }
    return new Date(Date.now() + retentionDays * 86_400_000);
  }
}
