import crypto from 'node:crypto';
import { BadRequestError } from '../utils/errors.js';

export function sha256Hex(input: string | Buffer): string {
  return crypto.createHash('sha256').update(input).digest('hex');
}

export function generateOpaqueToken(byteLength = 32): string {
  return crypto.randomBytes(byteLength).toString('base64url');
}

export function generateShortPairingCode(): string {
  const alphabet = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789';
  const bytes = crypto.randomBytes(8);
  let raw = '';
  for (let i = 0; i < 8; i++) {
    raw += alphabet[bytes[i] % alphabet.length];
  }
  return `USYNC-${raw.slice(0, 4)}-${raw.slice(4, 8)}`;
}

export function normalizeShortPairingCode(code: string): string {
  return code.trim().toUpperCase();
}

export function assertValidBase64WithLength(
  value: string,
  fieldName: string,
  opts: { exactBytes?: number; minBytes?: number; maxBytes?: number } = {},
): Buffer {
  let buf: Buffer;
  try {
    buf = Buffer.from(value, 'base64');
  } catch {
    throw new BadRequestError(`Invalid base64 encoding for ${fieldName}`, 'INVALID_CRYPTO_FIELD');
  }
  if (buf.length === 0 || buf.toString('base64') !== value.trim()) {
    // Allow non-padded standard base64 too by comparing decoded roundtrip lengths
    const reencoded = buf.toString('base64').replace(/=+$/, '');
    if (reencoded !== value.trim().replace(/=+$/, '')) {
      throw new BadRequestError(`Malformed base64 encoding for ${fieldName}`, 'INVALID_CRYPTO_FIELD');
    }
  }
  if (opts.exactBytes !== undefined && buf.length !== opts.exactBytes) {
    throw new BadRequestError(
      `${fieldName} must decode to exactly ${opts.exactBytes} bytes`,
      'INVALID_CRYPTO_LENGTH',
    );
  }
  if (opts.minBytes !== undefined && buf.length < opts.minBytes) {
    throw new BadRequestError(
      `${fieldName} must decode to at least ${opts.minBytes} bytes`,
      'INVALID_CRYPTO_LENGTH',
    );
  }
  if (opts.maxBytes !== undefined && buf.length > opts.maxBytes) {
    throw new BadRequestError(
      `${fieldName} exceeds maximum length of ${opts.maxBytes} bytes`,
      'INVALID_CRYPTO_LENGTH',
    );
  }
  return buf;
}

export function buildClipboardAad(params: {
  id: string;
  userId: string;
  sourceDeviceId: string;
  contentType: string;
  keyVersion: number;
}): Buffer {
  return Buffer.from(
    `${params.id}|${params.userId}|${params.sourceDeviceId}|${params.contentType}|${params.keyVersion}`,
    'utf8',
  );
}
