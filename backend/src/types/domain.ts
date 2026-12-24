export type Platform = 'android' | 'macos' | 'ios' | 'windows' | 'linux' | 'web';
export type ContentType = 'text' | 'url' | 'code' | 'image';
export type ThemePreference = 'system' | 'light' | 'dark';
export type ConnectionStatus = 'online' | 'syncing' | 'paused' | 'offline' | 'revoked';
export type PairingStatus = 'pending' | 'consumed' | 'completed' | 'expired' | 'revoked';

export interface AuthContext {
  userId: string;
  email: string;
  role: string;
  sessionId?: string;
}

export interface Profile {
  id: string;
  email: string;
  displayName: string | null;
  avatarUrl: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface Device {
  id: string;
  userId: string;
  deviceName: string;
  platform: Platform;
  devicePublicKey: string;
  appVersion: string;
  deviceFingerprint: string | null;
  keyVersion: number;
  lastSeenAt: string;
  isActive: boolean;
  revokedAt: string | null;
  createdAt: string;
  syncState?: DeviceSyncState | null;
}

export interface DeviceSyncState {
  id: string;
  deviceId: string;
  userId: string;
  lastReceivedEventId: string | null;
  lastSyncAt: string | null;
  connectionStatus: ConnectionStatus;
  updatedAt: string;
}

export interface PairingTokenRecord {
  id: string;
  userId: string;
  sourceDeviceId: string;
  targetDeviceId: string | null;
  sourcePublicKey: string;
  targetPublicKey: string | null;
  wrappedVaultKey: string | null;
  wrapNonce: string | null;
  keyVersion: number;
  status: PairingStatus;
  expiresAt: string;
  consumedAt: string | null;
  completedAt: string | null;
  createdAt: string;
}

export interface DeviceKeyEnvelope {
  id: string;
  userId: string;
  targetDeviceId: string;
  senderDeviceId: string;
  senderPublicKey: string;
  wrappedVaultKey: string;
  wrapNonce: string;
  contextSalt: string;
  keyVersion: number;
  createdAt: string;
}

export interface ClipboardItem {
  id: string;
  userId: string;
  sourceDeviceId: string | null;
  sourceDeviceName: string | null;
  contentType: ContentType;
  encryptedContent: string | null;
  encryptionNonce: string;
  keyVersion: number;
  contentHash: string;
  storagePath: string | null;
  thumbnailPath: string | null;
  thumbnailNonce: string | null;
  mimeType: string | null;
  fileSize: number | null;
  imageWidth: number | null;
  imageHeight: number | null;
  isPinned: boolean;
  isFavorite: boolean;
  createdAt: string;
  updatedAt: string;
  expiresAt: string | null;
}

export interface UserSettings {
  id: string;
  userId: string;
  autoSyncEnabled: boolean;
  textSyncEnabled: boolean;
  imageSyncEnabled: boolean;
  wifiOnlyImages: boolean;
  historyRetentionDays: 0 | 1 | 7 | 30;
  notificationsEnabled: boolean;
  theme: ThemePreference;
  sensitiveContentFilter: boolean;
  createdAt: string;
  updatedAt: string;
}

export interface ImageUploadSession {
  id: string;
  userId: string;
  deviceId: string;
  clipboardItemId: string;
  mimeType: string;
  totalSize: number;
  chunkSize: number;
  totalChunks: number;
  receivedChunks: number[];
  status: 'in_progress' | 'completed' | 'aborted' | 'expired';
  expiresAt: string;
  createdAt: string;
}

export interface RealtimeBroadcastEvent {
  event:
    | 'clipboard.created'
    | 'clipboard.updated'
    | 'clipboard.deleted'
    | 'clipboard.cleared'
    | 'images.cleared'
    | 'device.registered'
    | 'device.updated'
    | 'device.revoked'
    | 'pairing.consumed'
    | 'pairing.completed'
    | 'settings.updated'
    | 'keys.rotated';
  userId: string;
  sourceDeviceId?: string | null;
  timestamp: string;
  payload: Record<string, unknown>;
}
