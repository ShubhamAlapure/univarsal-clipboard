import { v4 as uuidv4 } from 'uuid';
import { AppConfig } from '../config/env.js';
import { assertValidBase64WithLength } from '../encryption/envelope.js';
import { ClipboardRepository } from '../repositories/clipboardRepository.js';
import { DeviceRepository } from '../repositories/deviceRepository.js';
import { SettingsRepository } from '../repositories/settingsRepository.js';
import { EncryptedBlobStorage } from '../repositories/storageRepository.js';
import { Device } from '../types/domain.js';
import { BadRequestError, NotFoundError, PayloadTooLargeError } from '../utils/errors.js';
import { RealtimeHub } from '../websocket/realtimeServer.js';

const ALLOWED_IMAGE_MIMES = new Set(['image/png', 'image/jpeg', 'image/heic', 'image/webp']);

export class ImageService {
  constructor(
    private readonly clipboardRepo: ClipboardRepository,
    private readonly settingsRepo: SettingsRepository,
    private readonly deviceRepo: DeviceRepository,
    private readonly storage: EncryptedBlobStorage,
    private readonly realtimeHub: RealtimeHub,
    private readonly config: AppConfig,
  ) {}

  async uploadEncryptedImage(params: {
    userId: string;
    device: Device;
    clipboardItemId?: string;
    encryptedImageBuffer: Buffer;
    encryptedThumbnailBuffer?: Buffer;
    encryptionNonce: string;
    thumbnailNonce?: string;
    keyVersion: number;
    contentHash: string;
    mimeType: string;
    imageWidth?: number;
    imageHeight?: number;
    isPinned?: boolean;
  }) {
    if (!ALLOWED_IMAGE_MIMES.has(params.mimeType)) {
      throw new BadRequestError(`Unsupported image mime type: ${params.mimeType}`, 'UNSUPPORTED_IMAGE_TYPE');
    }
    if (params.encryptedImageBuffer.length < 17) {
      throw new BadRequestError('Encrypted image payload is empty or invalid', 'INVALID_ENCRYPTED_IMAGE');
    }
    if (params.encryptedImageBuffer.length > this.config.MAX_IMAGE_SIZE_BYTES + 16) {
      throw new PayloadTooLargeError('Image exceeds maximum allowed size', 'IMAGE_TOO_LARGE');
    }

    assertValidBase64WithLength(params.encryptionNonce, 'encryptionNonce', { exactBytes: 12 });
    if (params.encryptedThumbnailBuffer && !params.thumbnailNonce) {
      throw new BadRequestError('thumbnailNonce is required when thumbnail is supplied', 'MISSING_THUMBNAIL_NONCE');
    }
    if (params.thumbnailNonce) {
      assertValidBase64WithLength(params.thumbnailNonce, 'thumbnailNonce', { exactBytes: 12 });
    }

    const recentDup = await this.clipboardRepo.findRecentDuplicate({
      userId: params.userId,
      contentHash: params.contentHash,
      windowSeconds: 30,
    });
    if (recentDup) {
      return { item: recentDup, deduplicated: true };
    }

    const itemId = params.clipboardItemId ?? uuidv4();
    const storagePath = `${params.userId}/${itemId}.enc`;
    const thumbnailPath = params.encryptedThumbnailBuffer ? `${params.userId}/${itemId}.thumb.enc` : null;

    await this.storage.putObject(storagePath, params.encryptedImageBuffer);
    if (thumbnailPath && params.encryptedThumbnailBuffer) {
      await this.storage.putObject(thumbnailPath, params.encryptedThumbnailBuffer);
    }

    const settings = await this.settingsRepo.getOrCreate(params.userId);
    const isPinned = Boolean(params.isPinned);
    const expiresAt =
      isPinned || settings.historyRetentionDays === 0
        ? null
        : new Date(Date.now() + settings.historyRetentionDays * 86_400_000);

    const item = await this.clipboardRepo.create({
      id: itemId,
      userId: params.userId,
      sourceDeviceId: params.device.id,
      sourceDeviceName: params.device.deviceName,
      contentType: 'image',
      encryptedContent: null,
      encryptionNonce: params.encryptionNonce,
      keyVersion: params.keyVersion,
      contentHash: params.contentHash,
      storagePath,
      thumbnailPath,
      thumbnailNonce: params.thumbnailNonce ?? null,
      mimeType: params.mimeType,
      fileSize: Math.max(0, params.encryptedImageBuffer.length - 16),
      imageWidth: params.imageWidth ?? null,
      imageHeight: params.imageHeight ?? null,
      isPinned,
      isFavorite: false,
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

  async initChunkedUpload(params: {
    userId: string;
    device: Device;
    clipboardItemId?: string;
    mimeType: string;
    totalSize: number;
    chunkSize: number;
  }) {
    if (!ALLOWED_IMAGE_MIMES.has(params.mimeType)) {
      throw new BadRequestError(`Unsupported image mime type: ${params.mimeType}`, 'UNSUPPORTED_IMAGE_TYPE');
    }
    if (params.totalSize > this.config.MAX_IMAGE_SIZE_BYTES + 16) {
      throw new PayloadTooLargeError('Image exceeds maximum allowed size', 'IMAGE_TOO_LARGE');
    }
    const totalChunks = Math.ceil(params.totalSize / params.chunkSize);
    const expiresAt = new Date(Date.now() + 30 * 60_000);

    return this.clipboardRepo.createUploadSession({
      id: uuidv4(),
      userId: params.userId,
      deviceId: params.device.id,
      clipboardItemId: params.clipboardItemId ?? uuidv4(),
      mimeType: params.mimeType,
      totalSize: params.totalSize,
      chunkSize: params.chunkSize,
      totalChunks,
      expiresAt,
    });
  }

  async uploadChunk(params: {
    userId: string;
    uploadId: string;
    chunkIndex: number;
    chunkData: Buffer;
  }) {
    const session = await this.clipboardRepo.findUploadSession(params.uploadId, params.userId);
    if (!session || session.status !== 'in_progress') {
      throw new NotFoundError('Upload session not found or no longer active', 'UPLOAD_SESSION_NOT_FOUND');
    }
    if (params.chunkIndex < 0 || params.chunkIndex >= session.totalChunks) {
      throw new BadRequestError('Chunk index out of bounds', 'INVALID_CHUNK_INDEX');
    }
    if (params.chunkData.length === 0 || params.chunkData.length > session.chunkSize) {
      throw new BadRequestError('Invalid chunk byte length', 'INVALID_CHUNK_SIZE');
    }

    await this.storage.putTempChunk(session.id, params.chunkIndex, params.chunkData);
    const updated = await this.clipboardRepo.recordUploadChunk(session.id, params.userId, params.chunkIndex);
    if (!updated) {
      throw new NotFoundError('Upload session expired', 'UPLOAD_SESSION_EXPIRED');
    }
    return updated;
  }

  async completeChunkedUpload(params: {
    userId: string;
    device: Device;
    uploadId: string;
    encryptionNonce: string;
    keyVersion: number;
    contentHash: string;
    imageWidth?: number;
    imageHeight?: number;
    encryptedThumbnailBase64?: string;
    thumbnailNonce?: string;
    isPinned?: boolean;
  }) {
    const session = await this.clipboardRepo.findUploadSession(params.uploadId, params.userId);
    if (!session || session.status !== 'in_progress') {
      throw new NotFoundError('Upload session not found or inactive', 'UPLOAD_SESSION_NOT_FOUND');
    }
    if (session.receivedChunks.length !== session.totalChunks) {
      throw new BadRequestError(
        `Missing chunks: received ${session.receivedChunks.length}/${session.totalChunks}`,
        'INCOMPLETE_UPLOAD',
      );
    }

    const assembled = await this.storage.assembleTempChunks(session.id, session.totalChunks);
    if (assembled.length !== session.totalSize) {
      throw new BadRequestError('Assembled size mismatch', 'UPLOAD_SIZE_MISMATCH');
    }

    let thumbBuf: Buffer | undefined;
    if (params.encryptedThumbnailBase64) {
      thumbBuf = assertValidBase64WithLength(params.encryptedThumbnailBase64, 'encryptedThumbnailBase64', {
        minBytes: 17,
      });
    }

    const result = await this.uploadEncryptedImage({
      userId: params.userId,
      device: params.device,
      clipboardItemId: session.clipboardItemId,
      encryptedImageBuffer: assembled,
      encryptedThumbnailBuffer: thumbBuf,
      encryptionNonce: params.encryptionNonce,
      thumbnailNonce: params.thumbnailNonce,
      keyVersion: params.keyVersion,
      contentHash: params.contentHash,
      mimeType: session.mimeType,
      imageWidth: params.imageWidth,
      imageHeight: params.imageHeight,
      isPinned: params.isPinned,
    });

    await this.clipboardRepo.markUploadCompleted(session.id, params.userId);
    await this.storage.cleanupTempChunks(session.id);

    return result;
  }

  async downloadEncryptedImage(params: {
    userId: string;
    itemId: string;
    variant: 'full' | 'thumbnail';
  }) {
    const item = await this.clipboardRepo.findByIdForUser(params.itemId, params.userId);
    if (!item || item.contentType !== 'image') {
      throw new NotFoundError('Encrypted image not found', 'IMAGE_NOT_FOUND');
    }

    const objectPath = params.variant === 'thumbnail' ? item.thumbnailPath ?? item.storagePath : item.storagePath;
    const nonce = params.variant === 'thumbnail' && item.thumbnailPath ? item.thumbnailNonce! : item.encryptionNonce;

    if (!objectPath) {
      throw new NotFoundError('Image storage reference missing', 'IMAGE_STORAGE_MISSING');
    }

    const data = await this.storage.getObject(objectPath);
    return {
      item,
      nonce,
      variant: params.variant === 'thumbnail' && item.thumbnailPath ? 'thumbnail' : 'full',
      data,
    };
  }

  async deleteImage(userId: string, itemId: string, deviceId?: string) {
    const item = await this.clipboardRepo.findByIdForUser(itemId, userId);
    if (!item || item.contentType !== 'image') {
      throw new NotFoundError('Image item not found', 'IMAGE_NOT_FOUND');
    }

    await this.clipboardRepo.deleteById(itemId, userId);
    const paths = [item.storagePath, item.thumbnailPath].filter((p): p is string => Boolean(p));
    if (paths.length > 0) {
      await this.storage.deleteObjects(paths);
    }

    await this.realtimeHub.broadcast({
      event: 'clipboard.deleted',
      userId,
      sourceDeviceId: deviceId ?? null,
      timestamp: new Date().toISOString(),
      payload: { itemId },
    });

    return { deletedId: itemId };
  }

  async clearAllImages(userId: string, includePinned: boolean, deviceId?: string) {
    const deleted = await this.clipboardRepo.clearImagesForUser(userId, includePinned);
    const activePaths = new Set(await this.clipboardRepo.listActiveStoragePaths(userId));
    const listedPaths = await this.storage.listObjects(userId);

    const pathsToDelete = new Set<string>();
    for (const item of deleted) {
      if (item.storagePath) pathsToDelete.add(item.storagePath);
      if (item.thumbnailPath) pathsToDelete.add(item.thumbnailPath);
    }
    for (const p of listedPaths) {
      if (!activePaths.has(p)) {
        pathsToDelete.add(p);
      }
    }

    if (pathsToDelete.size > 0) {
      await this.storage.deleteObjects([...pathsToDelete]);
    }

    const storageUsageBytes = await this.clipboardRepo.getStorageUsageBytes(userId);

    await this.realtimeHub.broadcast({
      event: 'images.cleared',
      userId,
      sourceDeviceId: deviceId ?? null,
      timestamp: new Date().toISOString(),
      payload: {
        includePinned,
        deletedCount: deleted.length,
        deletedStorageObjects: pathsToDelete.size,
        storageUsageBytes,
      },
    });

    return {
      deletedCount: deleted.length,
      deletedStorageObjects: pathsToDelete.size,
      storageUsageBytes,
    };
  }
}
