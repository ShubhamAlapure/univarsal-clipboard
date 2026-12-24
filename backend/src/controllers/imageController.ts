import { NextFunction, Request, Response } from 'express';
import { z } from 'zod';
import { ImageService } from '../services/imageService.js';
import { BadRequestError } from '../utils/errors.js';
import {
  completeImageChunkUploadSchema,
  initImageChunkUploadSchema,
} from '../validation/schemas.js';

const uuidParam = z.object({ id: z.string().uuid() });
const chunkParamsSchema = z.object({
  uploadId: z.string().uuid(),
  index: z.coerce.number().int().min(0),
});
const uploadMetadataSchema = z.object({
  clipboardItemId: z.string().uuid().optional(),
  encryptionNonce: z.string().min(16).max(32),
  thumbnailNonce: z.string().min(16).max(32).optional(),
  keyVersion: z.coerce.number().int().min(1).default(1),
  contentHash: z.string().regex(/^[a-fA-F0-9]{64}$/),
  mimeType: z.enum(['image/png', 'image/jpeg', 'image/heic', 'image/webp']),
  imageWidth: z.coerce.number().int().positive().max(30000).optional(),
  imageHeight: z.coerce.number().int().positive().max(30000).optional(),
  isPinned: z
    .union([z.boolean(), z.enum(['true', 'false'])])
    .optional()
    .transform((v) => v === true || v === 'true'),
});

export class ImageController {
  constructor(private readonly imageService: ImageService) {}

  upload = async (req: Request, res: Response, next: NextFunction): Promise<void> => {
    try {
      const files = req.files as Record<string, Express.Multer.File[]> | undefined;
      const imageFile = files?.image?.[0];
      const thumbFile = files?.thumbnail?.[0];
      if (!imageFile) {
        throw new BadRequestError('Encrypted image file field "image" is required', 'MISSING_IMAGE_FILE');
      }

      const meta = uploadMetadataSchema.parse(req.body);
      const result = await this.imageService.uploadEncryptedImage({
        userId: req.auth!.userId,
        device: req.device!,
        clipboardItemId: meta.clipboardItemId,
        encryptedImageBuffer: imageFile.buffer,
        encryptedThumbnailBuffer: thumbFile?.buffer,
        encryptionNonce: meta.encryptionNonce,
        thumbnailNonce: meta.thumbnailNonce,
        keyVersion: meta.keyVersion,
        contentHash: meta.contentHash,
        mimeType: meta.mimeType,
        imageWidth: meta.imageWidth,
        imageHeight: meta.imageHeight,
        isPinned: meta.isPinned,
      });

      res.status(result.deduplicated ? 200 : 201).json(result);
    } catch (err) {
      next(err);
    }
  };

  initChunkUpload = async (req: Request, res: Response, next: NextFunction): Promise<void> => {
    try {
      const body = initImageChunkUploadSchema.parse(req.body);
      const session = await this.imageService.initChunkedUpload({
        userId: req.auth!.userId,
        device: req.device!,
        ...body,
      });
      res.status(201).json({ session });
    } catch (err) {
      next(err);
    }
  };

  uploadChunk = async (req: Request, res: Response, next: NextFunction): Promise<void> => {
    try {
      const { uploadId, index } = chunkParamsSchema.parse(req.params);
      const chunkBuffer = Buffer.isBuffer(req.body)
        ? req.body
        : req.file?.buffer;
      if (!chunkBuffer || chunkBuffer.length === 0) {
        throw new BadRequestError('Chunk binary body is required', 'MISSING_CHUNK_DATA');
      }
      const session = await this.imageService.uploadChunk({
        userId: req.auth!.userId,
        uploadId,
        chunkIndex: index,
        chunkData: chunkBuffer,
      });
      res.status(200).json({ session });
    } catch (err) {
      next(err);
    }
  };

  completeChunkUpload = async (req: Request, res: Response, next: NextFunction): Promise<void> => {
    try {
      const { uploadId } = z.object({ uploadId: z.string().uuid() }).parse(req.params);
      const body = completeImageChunkUploadSchema.parse(req.body);
      const result = await this.imageService.completeChunkedUpload({
        userId: req.auth!.userId,
        device: req.device!,
        uploadId,
        ...body,
      });
      res.status(result.deduplicated ? 200 : 201).json(result);
    } catch (err) {
      next(err);
    }
  };

  download = async (req: Request, res: Response, next: NextFunction): Promise<void> => {
    try {
      const { id } = uuidParam.parse(req.params);
      const variant = req.query.variant === 'thumbnail' ? 'thumbnail' : 'full';
      const result = await this.imageService.downloadEncryptedImage({
        userId: req.auth!.userId,
        itemId: id,
        variant,
      });

      res.setHeader('Content-Type', 'application/octet-stream');
      res.setHeader('Cache-Control', 'no-store, private');
      res.setHeader('X-Clipboard-Item-Id', result.item.id);
      res.setHeader('X-Encryption-Nonce', result.nonce);
      res.setHeader('X-Key-Version', String(result.item.keyVersion));
      res.setHeader('X-Content-Hash', result.item.contentHash);
      res.setHeader('X-Mime-Type', result.item.mimeType ?? 'image/png');
      res.setHeader('X-Variant', result.variant);
      if (result.item.sourceDeviceId) {
        res.setHeader('X-Source-Device-Id', result.item.sourceDeviceId);
      }
      res.status(200).send(result.data);
    } catch (err) {
      next(err);
    }
  };

  delete = async (req: Request, res: Response, next: NextFunction): Promise<void> => {
    try {
      const { id } = uuidParam.parse(req.params);
      const deviceId = typeof req.headers['x-device-id'] === 'string' ? req.headers['x-device-id'] : undefined;
      const result = await this.imageService.deleteImage(req.auth!.userId, id, deviceId);
      res.status(200).json({ deleted: true, ...result });
    } catch (err) {
      next(err);
    }
  };

  clearAll = async (req: Request, res: Response, next: NextFunction): Promise<void> => {
    try {
      const includePinned = req.query.includePinned === 'true';
      const deviceId = typeof req.headers['x-device-id'] === 'string' ? req.headers['x-device-id'] : undefined;
      const result = await this.imageService.clearAllImages(req.auth!.userId, includePinned, deviceId);
      res.status(200).json(result);
    } catch (err) {
      next(err);
    }
  };
}
