import { z } from 'zod';

const uuidSchema = z.string().uuid();
const base64String = z.string().min(4).max(2_000_000);
const nonceString = z.string().min(16).max(32);
const hex64String = z.string().regex(/^[a-fA-F0-9]{64}$/, 'Must be 64-char hex digest');

export const registerDeviceSchema = z.object({
  deviceName: z.string().trim().min(1).max(120),
  platform: z.enum(['android', 'macos', 'ios', 'windows', 'linux', 'web']),
  devicePublicKey: z.string().trim().min(40).max(128),
  appVersion: z.string().trim().min(1).max(40).default('1.0.0'),
  deviceFingerprint: z.string().trim().min(8).max(128).optional(),
});

export const updateDeviceSchema = z.object({
  deviceName: z.string().trim().min(1).max(120).optional(),
  appVersion: z.string().trim().min(1).max(40).optional(),
  devicePublicKey: z.string().trim().min(40).max(128).optional(),
  keyVersion: z.number().int().min(1).optional(),
  connectionStatus: z.enum(['online', 'syncing', 'paused', 'offline']).optional(),
});

export const createPairingSchema = z.object({
  sourceDeviceId: uuidSchema,
  keyVersion: z.number().int().min(1).default(1),
});

export const consumePairingSchema = z
  .object({
    pairingToken: z.string().trim().min(16).max(256).optional(),
    shortCode: z.string().trim().min(8).max(32).optional(),
    targetDeviceId: uuidSchema,
    targetPublicKey: z.string().trim().min(40).max(128),
  })
  .refine((data) => Boolean(data.pairingToken || data.shortCode), {
    message: 'Either pairingToken or shortCode is required',
  });

export const completePairingSchema = z.object({
  pairingId: uuidSchema,
  wrappedVaultKey: z.string().trim().min(24).max(256),
  wrapNonce: nonceString,
  keyVersion: z.number().int().min(1),
});

export const rotateKeyEnvelopesSchema = z.object({
  keyVersion: z.number().int().min(2),
  senderDeviceId: uuidSchema,
  envelopes: z
    .array(
      z.object({
        targetDeviceId: uuidSchema,
        wrappedVaultKey: z.string().trim().min(24).max(256),
        wrapNonce: nonceString,
      }),
    )
    .min(1)
    .max(50),
});

export const createClipboardItemSchema = z.object({
  id: uuidSchema.optional(),
  sourceDeviceId: uuidSchema,
  contentType: z.enum(['text', 'url', 'code', 'image']),
  encryptedContent: base64String.optional(),
  encryptionNonce: nonceString,
  keyVersion: z.number().int().min(1).default(1),
  contentHash: hex64String,
  mimeType: z.string().trim().min(3).max(100).optional(),
  fileSize: z.number().int().min(0).max(26_214_400).optional(),
  isPinned: z.boolean().optional().default(false),
  isFavorite: z.boolean().optional().default(false),
});

export const updateClipboardItemSchema = z
  .object({
    isPinned: z.boolean().optional(),
    isFavorite: z.boolean().optional(),
  })
  .refine((d) => d.isPinned !== undefined || d.isFavorite !== undefined, {
    message: 'At least one field (isPinned or isFavorite) must be provided',
  });

export const bulkDeleteClipboardSchema = z.object({
  ids: z.array(uuidSchema).min(1).max(100),
});

export const listClipboardQuerySchema = z.object({
  type: z.enum(['text', 'url', 'code', 'image']).optional(),
  deviceId: uuidSchema.optional(),
  pinned: z.enum(['true', 'false']).optional(),
  favorite: z.enum(['true', 'false']).optional(),
  since: z.string().datetime().optional(),
  limit: z.coerce.number().int().min(1).max(100).default(50),
  offset: z.coerce.number().int().min(0).default(0),
});

export const ackSyncSchema = z.object({
  lastReceivedEventId: uuidSchema.optional(),
  connectionStatus: z.enum(['online', 'syncing', 'paused', 'offline']).default('online'),
});

export const initImageChunkUploadSchema = z.object({
  clipboardItemId: uuidSchema.optional(),
  mimeType: z.enum(['image/png', 'image/jpeg', 'image/heic', 'image/webp']),
  totalSize: z.number().int().min(1).max(26_214_400),
  chunkSize: z.number().int().min(65536).max(5_242_880).default(1_048_576),
});

export const completeImageChunkUploadSchema = z.object({
  encryptionNonce: nonceString,
  keyVersion: z.number().int().min(1).default(1),
  contentHash: hex64String,
  imageWidth: z.number().int().positive().max(30000).optional(),
  imageHeight: z.number().int().positive().max(30000).optional(),
  encryptedThumbnailBase64: z.string().max(1_000_000).optional(),
  thumbnailNonce: nonceString.optional(),
  isPinned: z.boolean().optional().default(false),
});

export const updateSettingsSchema = z.object({
  autoSyncEnabled: z.boolean().optional(),
  textSyncEnabled: z.boolean().optional(),
  imageSyncEnabled: z.boolean().optional(),
  wifiOnlyImages: z.boolean().optional(),
  historyRetentionDays: z.union([z.literal(0), z.literal(1), z.literal(7), z.literal(30)]).optional(),
  notificationsEnabled: z.boolean().optional(),
  theme: z.enum(['system', 'light', 'dark']).optional(),
  sensitiveContentFilter: z.boolean().optional(),
});
