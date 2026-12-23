import { DeviceRepository } from '../repositories/deviceRepository.js';
import { assertValidBase64WithLength } from '../encryption/envelope.js';
import { ConnectionStatus, Platform } from '../types/domain.js';
import { BadRequestError, ForbiddenError, NotFoundError } from '../utils/errors.js';
import { RealtimeHub } from '../websocket/realtimeServer.js';

export class DeviceService {
  constructor(
    private readonly deviceRepo: DeviceRepository,
    private readonly realtimeHub: RealtimeHub,
  ) {}

  async registerDevice(params: {
    userId: string;
    deviceName: string;
    platform: Platform;
    devicePublicKey: string;
    appVersion: string;
    deviceFingerprint?: string;
  }) {
    assertValidBase64WithLength(params.devicePublicKey, 'devicePublicKey', { exactBytes: 32 });

    const device = await this.deviceRepo.register(params);
    await this.realtimeHub.broadcast({
      event: 'device.registered',
      userId: params.userId,
      sourceDeviceId: device.id,
      timestamp: new Date().toISOString(),
      payload: {
        deviceId: device.id,
        deviceName: device.deviceName,
        platform: device.platform,
      },
    });
    return device;
  }

  async listDevices(userId: string, includeRevoked = false) {
    return this.deviceRepo.listForUser(userId, includeRevoked);
  }

  async updateDevice(params: {
    userId: string;
    deviceId: string;
    deviceName?: string;
    appVersion?: string;
    devicePublicKey?: string;
    keyVersion?: number;
    connectionStatus?: ConnectionStatus;
  }) {
    if (params.devicePublicKey) {
      assertValidBase64WithLength(params.devicePublicKey, 'devicePublicKey', { exactBytes: 32 });
    }
    const updated = await this.deviceRepo.updateDevice(params);
    if (!updated) {
      throw new NotFoundError('Active device not found', 'DEVICE_NOT_FOUND');
    }
    await this.realtimeHub.broadcast({
      event: 'device.updated',
      userId: params.userId,
      sourceDeviceId: updated.id,
      timestamp: new Date().toISOString(),
      payload: {
        deviceId: updated.id,
        deviceName: updated.deviceName,
        keyVersion: updated.keyVersion,
      },
    });
    return updated;
  }

  async revokeDevice(userId: string, deviceId: string) {
    const revoked = await this.deviceRepo.revokeDevice(deviceId, userId);
    if (!revoked) {
      throw new NotFoundError('Device not found', 'DEVICE_NOT_FOUND');
    }

    this.realtimeHub.disconnectDevice(deviceId, 'DEVICE_REVOKED');
    await this.realtimeHub.broadcast({
      event: 'device.revoked',
      userId,
      sourceDeviceId: deviceId,
      timestamp: new Date().toISOString(),
      payload: {
        deviceId,
        revokedAt: revoked.revokedAt,
      },
    });

    return revoked;
  }

  async getKeyEnvelopes(userId: string, deviceId: string) {
    const device = await this.deviceRepo.findByIdForUser(deviceId, userId);
    if (!device || !device.isActive) {
      throw new ForbiddenError('Active device required', 'DEVICE_REVOKED');
    }
    return this.deviceRepo.getKeyEnvelopesForDevice(deviceId, userId);
  }

  async rotateKeyEnvelopes(params: {
    userId: string;
    senderDeviceId: string;
    keyVersion: number;
    envelopes: Array<{ targetDeviceId: string; wrappedVaultKey: string; wrapNonce: string }>;
  }) {
    const sender = await this.deviceRepo.findByIdForUser(params.senderDeviceId, params.userId);
    if (!sender || !sender.isActive) {
      throw new ForbiddenError('Sender device is not active', 'DEVICE_REVOKED');
    }

    const activeDevices = await this.deviceRepo.listForUser(params.userId, false);
    const activeSet = new Set(activeDevices.map((d) => d.id));

    for (const env of params.envelopes) {
      if (!activeSet.has(env.targetDeviceId)) {
        throw new BadRequestError(
          `Target device ${env.targetDeviceId} is inactive or does not belong to user`,
          'INVALID_TARGET_DEVICE',
        );
      }
      assertValidBase64WithLength(env.wrapNonce, 'wrapNonce', { exactBytes: 12 });
      assertValidBase64WithLength(env.wrappedVaultKey, 'wrappedVaultKey', { exactBytes: 48 });
    }

    const saved = await this.deviceRepo.storeKeyEnvelopes({
      userId: params.userId,
      senderDeviceId: sender.id,
      senderPublicKey: sender.devicePublicKey,
      keyVersion: params.keyVersion,
      envelopes: params.envelopes,
    });

    await this.realtimeHub.broadcast({
      event: 'keys.rotated',
      userId: params.userId,
      sourceDeviceId: sender.id,
      timestamp: new Date().toISOString(),
      payload: {
        keyVersion: params.keyVersion,
        senderDeviceId: sender.id,
      },
    });

    return saved;
  }
}
