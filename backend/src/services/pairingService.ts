import { AppConfig } from '../config/env.js';
import {
  assertValidBase64WithLength,
  generateOpaqueToken,
  generateShortPairingCode,
  normalizeShortPairingCode,
  sha256Hex,
} from '../encryption/envelope.js';
import { DeviceRepository } from '../repositories/deviceRepository.js';
import { PairingRepository } from '../repositories/pairingRepository.js';
import { BadRequestError, ConflictError, ForbiddenError, NotFoundError } from '../utils/errors.js';
import { RealtimeHub } from '../websocket/realtimeServer.js';

export class PairingService {
  constructor(
    private readonly pairingRepo: PairingRepository,
    private readonly deviceRepo: DeviceRepository,
    private readonly realtimeHub: RealtimeHub,
    private readonly config: AppConfig,
  ) {}

  async createPairing(params: { userId: string; sourceDeviceId: string; keyVersion: number }) {
    const sourceDevice = await this.deviceRepo.findByIdForUser(params.sourceDeviceId, params.userId);
    if (!sourceDevice || !sourceDevice.isActive) {
      throw new ForbiddenError('Source device is not active', 'DEVICE_REVOKED');
    }

    const rawToken = generateOpaqueToken(32);
    const shortCode = generateShortPairingCode();
    const tokenHash = sha256Hex(rawToken);
    const shortCodeHash = sha256Hex(shortCode);
    const expiresAt = new Date(Date.now() + this.config.PAIRING_TOKEN_TTL_SECONDS * 1000);

    const record = await this.pairingRepo.createToken({
      userId: params.userId,
      sourceDeviceId: sourceDevice.id,
      tokenHash,
      shortCodeHash,
      sourcePublicKey: sourceDevice.devicePublicKey,
      keyVersion: params.keyVersion,
      expiresAt,
    });

    const qrPayload = new URL('universalsync://pair');
    qrPayload.searchParams.set('pid', record.id);
    qrPayload.searchParams.set('token', rawToken);
    qrPayload.searchParams.set('pub', sourceDevice.devicePublicKey);
    qrPayload.searchParams.set('did', sourceDevice.id);

    return {
      pairingId: record.id,
      pairingToken: rawToken,
      shortCode,
      qrPayload: qrPayload.toString(),
      sourceDeviceId: sourceDevice.id,
      sourcePublicKey: sourceDevice.devicePublicKey,
      expiresAt: record.expiresAt,
    };
  }

  async consumePairing(params: {
    userId: string;
    pairingToken?: string;
    shortCode?: string;
    targetDeviceId: string;
    targetPublicKey: string;
  }) {
    assertValidBase64WithLength(params.targetPublicKey, 'targetPublicKey', { exactBytes: 32 });

    const targetDevice = await this.deviceRepo.findByIdForUser(params.targetDeviceId, params.userId);
    if (!targetDevice || !targetDevice.isActive) {
      throw new ForbiddenError('Target device is not active or does not belong to account', 'DEVICE_NOT_ACTIVE');
    }

    const tokenHash = params.pairingToken ? sha256Hex(params.pairingToken.trim()) : undefined;
    const shortCodeHash = params.shortCode
      ? sha256Hex(normalizeShortPairingCode(params.shortCode))
      : undefined;

    const record = await this.pairingRepo.consumeTokenAtomically({
      userId: params.userId,
      tokenHash,
      shortCodeHash,
      targetDeviceId: targetDevice.id,
      targetPublicKey: params.targetPublicKey,
    });

    if (!record) {
      throw new ConflictError(
        'Pairing token is invalid, expired, already used, or belongs to the same device',
        'PAIRING_TOKEN_UNAVAILABLE',
      );
    }

    await this.realtimeHub.broadcast({
      event: 'pairing.consumed',
      userId: params.userId,
      sourceDeviceId: targetDevice.id,
      timestamp: new Date().toISOString(),
      payload: {
        pairingId: record.id,
        sourceDeviceId: record.sourceDeviceId,
        targetDeviceId: record.targetDeviceId,
        targetPublicKey: record.targetPublicKey,
      },
    });

    return record;
  }

  async completePairing(params: {
    userId: string;
    pairingId: string;
    wrappedVaultKey: string;
    wrapNonce: string;
    keyVersion: number;
  }) {
    assertValidBase64WithLength(params.wrapNonce, 'wrapNonce', { exactBytes: 12 });
    assertValidBase64WithLength(params.wrappedVaultKey, 'wrappedVaultKey', { exactBytes: 48 });

    const completed = await this.pairingRepo.completePairing(params);
    if (!completed) {
      throw new BadRequestError(
        'Pairing session cannot be completed (not consumed or expired)',
        'PAIRING_NOT_CONSUMED',
      );
    }

    await this.realtimeHub.broadcast({
      event: 'pairing.completed',
      userId: params.userId,
      sourceDeviceId: completed.sourceDeviceId,
      timestamp: new Date().toISOString(),
      payload: {
        pairingId: completed.id,
        targetDeviceId: completed.targetDeviceId,
        sourceDeviceId: completed.sourceDeviceId,
        sourcePublicKey: completed.sourcePublicKey,
        wrappedVaultKey: completed.wrappedVaultKey,
        wrapNonce: completed.wrapNonce,
        keyVersion: completed.keyVersion,
      },
    });

    return completed;
  }

  async getStatus(userId: string, pairingId?: string) {
    if (pairingId) {
      const record = await this.pairingRepo.findByIdForUser(pairingId, userId);
      if (!record) {
        throw new NotFoundError('Pairing session not found', 'PAIRING_NOT_FOUND');
      }
      return record;
    }
    return this.pairingRepo.listRecentForUser(userId);
  }
}
