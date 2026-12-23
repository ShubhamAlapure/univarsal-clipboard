import crypto from 'node:crypto';
import { describe, expect, it } from 'vitest';
import { buildClipboardAad } from '../src/encryption/envelope.js';

function generateX25519KeyPair() {
  const { publicKey, privateKey } = crypto.generateKeyPairSync('x25519');
  const pubSpki = publicKey.export({ format: 'der', type: 'spki' });
  const rawPub = pubSpki.subarray(pubSpki.length - 32);
  return { publicKey, privateKey, rawPubBase64: rawPub.toString('base64') };
}

function importX25519RawPublic(rawPubBase64: string) {
  const raw = Buffer.from(rawPubBase64, 'base64');
  // X25519 SPKI DER header: 30 2a 30 05 06 03 2b 65 6e 03 21 00
  const prefix = Buffer.from('302a300506032b656e032100', 'hex');
  return crypto.createPublicKey({
    key: Buffer.concat([prefix, raw]),
    format: 'der',
    type: 'spki',
  });
}

function deriveWrapKey(
  myPrivate: crypto.KeyObject,
  peerPublicBase64: string,
  pairingId: string,
): Buffer {
  const peerKey = importX25519RawPublic(peerPublicBase64);
  const sharedSecret = crypto.diffieHellman({
    privateKey: myPrivate,
    publicKey: peerKey,
  });
  return Buffer.from(
    crypto.hkdfSync(
      'sha256',
      sharedSecret,
      Buffer.from(pairingId, 'utf8'),
      Buffer.from('universalsync-key-wrap-v1', 'utf8'),
      32,
    ),
  );
}

function deriveItemKey(vaultKey: Buffer, itemId: string): Buffer {
  return Buffer.from(
    crypto.hkdfSync(
      'sha256',
      vaultKey,
      Buffer.from(itemId, 'utf8'),
      Buffer.from('universalsync-item-v1', 'utf8'),
      32,
    ),
  );
}

function computeDedupHash(vaultKey: Buffer, contentType: string, plaintext: Buffer): string {
  const dedupKey = Buffer.from(
    crypto.hkdfSync(
      'sha256',
      vaultKey,
      Buffer.alloc(0),
      Buffer.from('universalsync-dedup-v1', 'utf8'),
      32,
    ),
  );
  return crypto
    .createHmac('sha256', dedupKey)
    .update(Buffer.from(`${contentType}:`, 'utf8'))
    .update(plaintext)
    .digest('hex');
}

function encryptAesGcm(key: Buffer, plaintext: Buffer, aad: Buffer) {
  const nonce = crypto.randomBytes(12);
  const cipher = crypto.createCipheriv('aes-256-gcm', key, nonce);
  cipher.setAAD(aad);
  const ct = Buffer.concat([cipher.update(plaintext), cipher.final()]);
  const tag = cipher.getAuthTag();
  return {
    nonceBase64: nonce.toString('base64'),
    ciphertextBase64: Buffer.concat([ct, tag]).toString('base64'),
  };
}

function decryptAesGcm(key: Buffer, ciphertextBase64: string, nonceBase64: string, aad: Buffer): Buffer {
  const combined = Buffer.from(ciphertextBase64, 'base64');
  const nonce = Buffer.from(nonceBase64, 'base64');
  const ct = combined.subarray(0, combined.length - 16);
  const tag = combined.subarray(combined.length - 16);
  const decipher = crypto.createDecipheriv('aes-256-gcm', key, nonce);
  decipher.setAAD(aad);
  decipher.setAuthTag(tag);
  return Buffer.concat([decipher.update(ct), decipher.final()]);
}

describe('Universal Sync E2EE Cryptographic Protocol', () => {
  it('completes X25519 + HKDF-SHA256 + AES-256-GCM vault key exchange and clipboard encryption', () => {
    const androidKeys = generateX25519KeyPair();
    const macKeys = generateX25519KeyPair();
    const vaultKey = crypto.randomBytes(32);
    const pairingId = '01950000-0000-7000-8000-000000000001';
    const userId = '11111111-1111-4111-8111-111111111111';
    const androidDeviceId = '22222222-2222-4222-8222-222222222222';
    const macDeviceId = '33333333-3333-4333-8333-333333333333';

    // Android wraps vaultKey for macOS
    const wrapKeyA = deriveWrapKey(androidKeys.privateKey, macKeys.rawPubBase64, pairingId);
    const wrapAad = Buffer.from(`${pairingId}|${androidDeviceId}|${macDeviceId}|1`, 'utf8');
    const wrapped = encryptAesGcm(wrapKeyA, vaultKey, wrapAad);

    // macOS derives identical wrap key and unwraps vaultKey
    const wrapKeyB = deriveWrapKey(macKeys.privateKey, androidKeys.rawPubBase64, pairingId);
    expect(wrapKeyB.equals(wrapKeyA)).toBe(true);
    const unwrappedVaultKey = decryptAesGcm(wrapKeyB, wrapped.ciphertextBase64, wrapped.nonceBase64, wrapAad);
    expect(unwrappedVaultKey.equals(vaultKey)).toBe(true);

    // Android encrypts clipboard item with per-item HKDF subkey and bound AAD
    const itemId = '44444444-4444-4444-8444-444444444444';
    const aad = buildClipboardAad({
      id: itemId,
      userId,
      sourceDeviceId: androidDeviceId,
      contentType: 'text',
      keyVersion: 1,
    });
    const itemKeyA = deriveItemKey(vaultKey, itemId);
    const plaintext = Buffer.from('Universal Sync E2EE Payload 🚀', 'utf8');
    const encrypted = encryptAesGcm(itemKeyA, plaintext, aad);

    // macOS decrypts clipboard item
    const itemKeyB = deriveItemKey(unwrappedVaultKey, itemId);
    const decrypted = decryptAesGcm(itemKeyB, encrypted.ciphertextBase64, encrypted.nonceBase64, aad);
    expect(decrypted.toString('utf8')).toBe('Universal Sync E2EE Payload 🚀');

    // Deterministic keyed dedup hash matches across devices without leaking plaintext
    expect(computeDedupHash(vaultKey, 'text', plaintext)).toBe(
      computeDedupHash(unwrappedVaultKey, 'text', plaintext),
    );
  });

  it('rejects tampered ciphertext or mismatched AAD metadata', () => {
    const vaultKey = crypto.randomBytes(32);
    const itemId = '55555555-5555-4555-8555-555555555555';
    const itemKey = deriveItemKey(vaultKey, itemId);
    const aad = buildClipboardAad({
      id: itemId,
      userId: '11111111-1111-4111-8111-111111111111',
      sourceDeviceId: '22222222-2222-4222-8222-222222222222',
      contentType: 'text',
      keyVersion: 1,
    });

    const enc = encryptAesGcm(itemKey, Buffer.from('secret snippet', 'utf8'), aad);

    // Wrong AAD (e.g. swapped sourceDeviceId) must fail authentication
    const tamperedAad = buildClipboardAad({
      id: itemId,
      userId: '11111111-1111-4111-8111-111111111111',
      sourceDeviceId: '99999999-9999-4999-8999-999999999999',
      contentType: 'text',
      keyVersion: 1,
    });
    expect(() => decryptAesGcm(itemKey, enc.ciphertextBase64, enc.nonceBase64, tamperedAad)).toThrow();

    // Flip 1 bit in ciphertext
    const bytes = Buffer.from(enc.ciphertextBase64, 'base64');
    bytes[0] ^= 0x01;
    expect(() => decryptAesGcm(itemKey, bytes.toString('base64'), enc.nonceBase64, aad)).toThrow();
  });

  it('matches canonical cross-platform Node/Swift/Kotlin E2EE vector', () => {
    const vaultKey = Buffer.from('000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f', 'hex');
    const itemId = '44444444-4444-4444-8444-444444444444';
    const userId = '11111111-1111-4111-8111-111111111111';
    const devId = '22222222-2222-4222-8222-222222222222';
    const itemKey = deriveItemKey(vaultKey, itemId);
    expect(itemKey.toString('hex')).toBe('dfc00411003dd3dacfd4cd4eb3f0a5aab31e5b3fe475a5ead72667a1e5ed9b9f');
    const aad = buildClipboardAad({ id: itemId, userId, sourceDeviceId: devId, contentType: 'text', keyVersion: 1 });
    const plain = decryptAesGcm(
      itemKey,
      'XLIwlj34185r4YbRC2mcz/8UVeL+f0ppXBF5P2aQBnt63pxxTwqzb5/uLKrO6d9kmuJjkRk=',
      'AQIDBAUGBwgJCgsM',
      aad,
    );
    expect(plain.toString('utf8')).toBe('Universal Sync Cross-Platform Vector!');
    expect(computeDedupHash(vaultKey, 'text', plain)).toBe(
      '0d64a7780f44ba89e8edaa861a14cf6cf578bd41cb37888420da3ca335d368bd',
    );
  });
});
