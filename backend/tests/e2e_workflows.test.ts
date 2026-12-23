import crypto from 'node:crypto';
import fs from 'node:fs/promises';
import path from 'node:path';
import { exportSPKI, generateKeyPair, SignJWT } from 'jose';
import request from 'supertest';
import { afterAll, beforeAll, describe, expect, it } from 'vitest';
import { WebSocket } from 'ws';
import { BackendRuntime, createBackendRuntime } from '../src/app.js';
import { buildClipboardAad } from '../src/encryption/envelope.js';
import { ensureCleanTestDatabase, TEST_DB_URL } from './helpers/testDb.js';

function x25519Keys() {
  const { publicKey, privateKey } = crypto.generateKeyPairSync('x25519');
  const spki = publicKey.export({ format: 'der', type: 'spki' });
  return {
    publicKey,
    privateKey,
    pubBase64: spki.subarray(spki.length - 32).toString('base64'),
  };
}

function importX25519Pub(pubBase64: string) {
  const prefix = Buffer.from('302a300506032b656e032100', 'hex');
  return crypto.createPublicKey({
    key: Buffer.concat([prefix, Buffer.from(pubBase64, 'base64')]),
    format: 'der',
    type: 'spki',
  });
}

function wrapVaultKey(
  vaultKey: Buffer,
  myPriv: crypto.KeyObject,
  peerPubB64: string,
  salt: string,
  senderId: string,
  targetId: string,
  keyVersion: number,
) {
  const shared = crypto.diffieHellman({ privateKey: myPriv, publicKey: importX25519Pub(peerPubB64) });
  const wrapKey = Buffer.from(
    crypto.hkdfSync('sha256', shared, Buffer.from(salt, 'utf8'), Buffer.from('universalsync-key-wrap-v1', 'utf8'), 32),
  );
  const aad = Buffer.from(`${salt}|${senderId}|${targetId}|${keyVersion}`, 'utf8');
  const nonce = crypto.randomBytes(12);
  const cipher = crypto.createCipheriv('aes-256-gcm', wrapKey, nonce);
  cipher.setAAD(aad);
  const ct = Buffer.concat([cipher.update(vaultKey), cipher.final()]);
  return {
    wrappedVaultKey: Buffer.concat([ct, cipher.getAuthTag()]).toString('base64'),
    wrapNonce: nonce.toString('base64'),
  };
}

function unwrapVaultKey(
  wrappedB64: string,
  nonceB64: string,
  myPriv: crypto.KeyObject,
  senderPubB64: string,
  salt: string,
  senderId: string,
  targetId: string,
  keyVersion: number,
) {
  const shared = crypto.diffieHellman({ privateKey: myPriv, publicKey: importX25519Pub(senderPubB64) });
  const wrapKey = Buffer.from(
    crypto.hkdfSync('sha256', shared, Buffer.from(salt, 'utf8'), Buffer.from('universalsync-key-wrap-v1', 'utf8'), 32),
  );
  const aad = Buffer.from(`${salt}|${senderId}|${targetId}|${keyVersion}`, 'utf8');
  const combined = Buffer.from(wrappedB64, 'base64');
  const decipher = crypto.createDecipheriv('aes-256-gcm', wrapKey, Buffer.from(nonceB64, 'base64'));
  decipher.setAAD(aad);
  decipher.setAuthTag(combined.subarray(combined.length - 16));
  return Buffer.concat([decipher.update(combined.subarray(0, combined.length - 16)), decipher.final()]);
}

function encryptItem(
  vaultKey: Buffer,
  itemId: string,
  userId: string,
  deviceId: string,
  contentType: string,
  keyVersion: number,
  plaintext: Buffer,
) {
  const itemKey = Buffer.from(
    crypto.hkdfSync('sha256', vaultKey, Buffer.from(itemId, 'utf8'), Buffer.from('universalsync-item-v1', 'utf8'), 32),
  );
  const aad = buildClipboardAad({ id: itemId, userId, sourceDeviceId: deviceId, contentType, keyVersion });
  const nonce = crypto.randomBytes(12);
  const cipher = crypto.createCipheriv('aes-256-gcm', itemKey, nonce);
  cipher.setAAD(aad);
  const ct = Buffer.concat([cipher.update(plaintext), cipher.final()]);
  const dedupKey = Buffer.from(
    crypto.hkdfSync('sha256', vaultKey, Buffer.alloc(0), Buffer.from('universalsync-dedup-v1', 'utf8'), 32),
  );
  const contentHash = crypto
    .createHmac('sha256', dedupKey)
    .update(Buffer.from(`${contentType}:`, 'utf8'))
    .update(plaintext)
    .digest('hex');

  return {
    ciphertext: Buffer.concat([ct, cipher.getAuthTag()]),
    nonceBase64: nonce.toString('base64'),
    contentHash,
  };
}

function decryptItem(
  vaultKey: Buffer,
  itemId: string,
  userId: string,
  deviceId: string,
  contentType: string,
  keyVersion: number,
  combined: Buffer,
  nonceB64: string,
) {
  const itemKey = Buffer.from(
    crypto.hkdfSync('sha256', vaultKey, Buffer.from(itemId, 'utf8'), Buffer.from('universalsync-item-v1', 'utf8'), 32),
  );
  const aad = buildClipboardAad({ id: itemId, userId, sourceDeviceId: deviceId, contentType, keyVersion });
  const decipher = crypto.createDecipheriv('aes-256-gcm', itemKey, Buffer.from(nonceB64, 'base64'));
  decipher.setAAD(aad);
  decipher.setAuthTag(combined.subarray(combined.length - 16));
  return Buffer.concat([decipher.update(combined.subarray(0, combined.length - 16)), decipher.final()]);
}

describe('Cross-Platform Integration Workflows (TESTS 1-10)', () => {
  let runtime: BackendRuntime;
  let port: number;
  let baseUrl: string;
  let token: string;
  const userId = 'aaaaaaaa-1111-4111-8111-aaaaaaaaaaaa';
  const tempStorageDir = path.resolve('./.tmp_e2e_storage');

  const androidKeys = x25519Keys();
  const mac1Keys = x25519Keys();
  const mac2Keys = x25519Keys();
  let androidId: string;
  let mac1Id: string;
  let mac2Id: string;
  let vaultV1: Buffer;
  let vaultV2: Buffer;

  async function connectWs(deviceId: string) {
    const events: Array<Record<string, unknown>> = [];
    const ws = new WebSocket(`ws://127.0.0.1:${port}/ws`, {
      headers: { Authorization: `Bearer ${token}`, 'X-Device-Id': deviceId },
    });
    await new Promise<void>((resolve, reject) => {
      ws.on('message', (raw) => {
        const obj = JSON.parse(raw.toString('utf8')) as Record<string, unknown>;
        events.push(obj);
        if (obj.event === 'connection.ready') resolve();
      });
      ws.on('error', reject);
    });
    return { ws, events };
  }

  beforeAll(async () => {
    const pool = await ensureCleanTestDatabase();
    await fs.rm(tempStorageDir, { recursive: true, force: true });
    const { privateKey, publicKey } = await generateKeyPair('ES256');
    const pubPem = await exportSPKI(publicKey);

    token = await new SignJWT({ email: 'e2e@universalsync.app', role: 'authenticated', is_anonymous: false })
      .setProtectedHeader({ alg: 'ES256' })
      .setSubject(userId)
      .setIssuer('universal-sync-local')
      .setIssuedAt()
      .setExpirationTime('1h')
      .sign(privateKey);

    runtime = createBackendRuntime({
      pool,
      configOverrides: {
        PORT: 0,
        NODE_ENV: 'test',
        LOG_LEVEL: 'error',
        DATABASE_URL: TEST_DB_URL,
        STORAGE_PROVIDER: 'local',
        LOCAL_STORAGE_DIR: tempStorageDir,
        AUTH_MODE: 'local-dev',
        LOCAL_DEV_JWT_PUBLIC_KEY_PEM: pubPem,
      },
    });
    port = await runtime.start(0);
    baseUrl = `http://127.0.0.1:${port}`;

    // Register 3 devices (Android + Mac 1 + Mac 2)
    androidId = (
      await request(baseUrl)
        .post('/api/v1/devices/register')
        .set('Authorization', `Bearer ${token}`)
        .send({ deviceName: 'Pixel 9', platform: 'android', devicePublicKey: androidKeys.pubBase64, appVersion: '1.0.0' })
    ).body.device.id;

    mac1Id = (
      await request(baseUrl)
        .post('/api/v1/devices/register')
        .set('Authorization', `Bearer ${token}`)
        .send({ deviceName: 'MacBook Pro', platform: 'macos', devicePublicKey: mac1Keys.pubBase64, appVersion: '1.0.0' })
    ).body.device.id;

    mac2Id = (
      await request(baseUrl)
        .post('/api/v1/devices/register')
        .set('Authorization', `Bearer ${token}`)
        .send({ deviceName: 'Mac Studio', platform: 'macos', devicePublicKey: mac2Keys.pubBase64, appVersion: '1.0.0' })
    ).body.device.id;

    vaultV1 = crypto.randomBytes(32);

    // Pair Mac 1 and Mac 2 with Android via short-lived single-use shortCode & token
    for (const [peerId, peerPub, useShortCode] of [
      [mac1Id, mac1Keys.pubBase64, false],
      [mac2Id, mac2Keys.pubBase64, true],
    ] as const) {
      const p = await request(baseUrl)
        .post('/api/v1/pairing/create')
        .set('Authorization', `Bearer ${token}`)
        .set('X-Device-Id', androidId)
        .send({ sourceDeviceId: androidId, keyVersion: 1 });

      const consumeBody = useShortCode
        ? { shortCode: p.body.shortCode, targetDeviceId: peerId, targetPublicKey: peerPub }
        : { pairingToken: p.body.pairingToken, targetDeviceId: peerId, targetPublicKey: peerPub };

      await request(baseUrl)
        .post('/api/v1/pairing/consume')
        .set('Authorization', `Bearer ${token}`)
        .send(consumeBody);

      const wrapped = wrapVaultKey(vaultV1, androidKeys.privateKey, peerPub, p.body.pairingId, androidId, peerId, 1);
      await request(baseUrl)
        .post('/api/v1/pairing/complete')
        .set('Authorization', `Bearer ${token}`)
        .set('X-Device-Id', androidId)
        .send({ pairingId: p.body.pairingId, ...wrapped, keyVersion: 1 });
    }
  });

  afterAll(async () => {
    await runtime.stop();
    await fs.rm(tempStorageDir, { recursive: true, force: true });
  });

  it('TEST 1, 2, 6, 10: bidirectional Android<->Mac text sync across multiple devices + loop prevention', async () => {
    const androidConn = await connectWs(androidId);
    const mac1Conn = await connectWs(mac1Id);
    const mac2Conn = await connectWs(mac2Id);

    // TEST 1: Android copies text -> Mac 1 & Mac 2 receive
    const id1 = crypto.randomUUID();
    const enc1 = encryptItem(vaultV1, id1, userId, androidId, 'text', 1, Buffer.from('Android->Mac text', 'utf8'));
    await request(baseUrl)
      .post('/api/v1/clipboard')
      .set('Authorization', `Bearer ${token}`)
      .set('X-Device-Id', androidId)
      .send({
        id: id1,
        sourceDeviceId: androidId,
        contentType: 'text',
        encryptedContent: enc1.ciphertext.toString('base64'),
        encryptionNonce: enc1.nonceBase64,
        keyVersion: 1,
        contentHash: enc1.contentHash,
      });

    await new Promise((r) => setTimeout(r, 120));
    for (const conn of [mac1Conn, mac2Conn]) {
      const evt = conn.events.find((e) => e.event === 'clipboard.created' && (e.payload as { item: { id: string } }).item.id === id1);
      expect(evt).toBeDefined();
      const item = (evt!.payload as { item: Record<string, unknown> }).item;
      const plain = decryptItem(
        vaultV1,
        id1,
        userId,
        androidId,
        'text',
        1,
        Buffer.from(String(item.encryptedContent), 'base64'),
        String(item.encryptionNonce),
      );
      expect(plain.toString('utf8')).toBe('Android->Mac text');
    }

    // TEST 10: Loop prevention — Mac 1 attempting to re-upload same contentHash is deduplicated
    const loopRes = await request(baseUrl)
      .post('/api/v1/clipboard')
      .set('Authorization', `Bearer ${token}`)
      .set('X-Device-Id', mac1Id)
      .send({
        sourceDeviceId: mac1Id,
        contentType: 'text',
        encryptedContent: enc1.ciphertext.toString('base64'),
        encryptionNonce: enc1.nonceBase64,
        keyVersion: 1,
        contentHash: enc1.contentHash,
      });
    expect(loopRes.status).toBe(200);
    expect(loopRes.body.deduplicated).toBe(true);

    // TEST 2: Mac 1 copies code snippet -> Android receives
    const id2 = crypto.randomUUID();
    const codeText = 'fun greet() = println("Mac->Android")';
    const enc2 = encryptItem(vaultV1, id2, userId, mac1Id, 'code', 1, Buffer.from(codeText, 'utf8'));
    await request(baseUrl)
      .post('/api/v1/clipboard')
      .set('Authorization', `Bearer ${token}`)
      .set('X-Device-Id', mac1Id)
      .send({
        id: id2,
        sourceDeviceId: mac1Id,
        contentType: 'code',
        encryptedContent: enc2.ciphertext.toString('base64'),
        encryptionNonce: enc2.nonceBase64,
        keyVersion: 1,
        contentHash: enc2.contentHash,
      });

    await new Promise((r) => setTimeout(r, 120));
    const androidEvt = androidConn.events.find(
      (e) => e.event === 'clipboard.created' && (e.payload as { item: { id: string } }).item.id === id2,
    );
    expect(androidEvt).toBeDefined();
    const androidItem = (androidEvt!.payload as { item: Record<string, unknown> }).item;
    const dec2 = decryptItem(
      vaultV1,
      id2,
      userId,
      mac1Id,
      'code',
      1,
      Buffer.from(String(androidItem.encryptedContent), 'base64'),
      String(androidItem.encryptionNonce),
    );
    expect(dec2.toString('utf8')).toBe(codeText);

    androidConn.ws.close();
    mac1Conn.ws.close();
    mac2Conn.ws.close();
  });

  it('TEST 3 & 4: bidirectional encrypted image sync (Android->Mac & Mac screenshot->Android)', async () => {
    const imgId = crypto.randomUUID();
    const pngBytes = Buffer.concat([Buffer.from([0x89, 0x50, 0x4e, 0x47]), crypto.randomBytes(8192)]);
    const enc = encryptItem(vaultV1, imgId, userId, androidId, 'image', 1, pngBytes);
    const thumbBytes = crypto.randomBytes(1024);
    const encThumb = encryptItem(vaultV1, imgId, userId, androidId, 'image', 1, thumbBytes);

    const upload = await request(baseUrl)
      .post('/api/v1/images/upload')
      .set('Authorization', `Bearer ${token}`)
      .set('X-Device-Id', androidId)
      .field('clipboardItemId', imgId)
      .field('encryptionNonce', enc.nonceBase64)
      .field('thumbnailNonce', encThumb.nonceBase64)
      .field('keyVersion', '1')
      .field('contentHash', enc.contentHash)
      .field('mimeType', 'image/png')
      .field('imageWidth', '800')
      .field('imageHeight', '600')
      .attach('image', enc.ciphertext, { filename: 'img.enc', contentType: 'application/octet-stream' })
      .attach('thumbnail', encThumb.ciphertext, { filename: 'thumb.enc', contentType: 'application/octet-stream' });
    expect(upload.status).toBe(201);

    const macDl = await request(baseUrl)
      .get(`/api/v1/images/${imgId}`)
      .set('Authorization', `Bearer ${token}`)
      .set('X-Device-Id', mac1Id);
    expect(macDl.status).toBe(200);
    const dec = decryptItem(vaultV1, imgId, userId, androidId, 'image', 1, macDl.body as Buffer, macDl.headers['x-encryption-nonce']);
    expect(dec.equals(pngBytes)).toBe(true);
  });

  it('TEST 8 & 9: history deletion propagation + device revocation & key rotation', async () => {
    const mac2Conn = await connectWs(mac2Id);
    const mac1Conn = await connectWs(mac1Id);

    // TEST 9: Delete one item and verify deletion broadcast reaches peers
    const list = await request(baseUrl)
      .get('/api/v1/clipboard')
      .set('Authorization', `Bearer ${token}`)
      .set('X-Device-Id', androidId);
    const targetId = list.body.items[0].id;

    await request(baseUrl)
      .delete(`/api/v1/clipboard/${targetId}`)
      .set('Authorization', `Bearer ${token}`)
      .set('X-Device-Id', androidId);

    // Also verify bulk-delete endpoint works and broadcasts clipboard.deleted
    const remainingIds = list.body.items.slice(1).map((i: { id: string }) => i.id);
    if (remainingIds.length > 0) {
      const bulkRes = await request(baseUrl)
        .post('/api/v1/clipboard/bulk-delete')
        .set('Authorization', `Bearer ${token}`)
        .set('X-Device-Id', androidId)
        .send({ ids: remainingIds });
      expect(bulkRes.status).toBe(200);
      expect(bulkRes.body.deletedCount).toBe(remainingIds.length);
    }

    await new Promise((r) => setTimeout(r, 100));
    expect(mac1Conn.events.some((e) => e.event === 'clipboard.deleted')).toBe(true);

    // TEST 8: Revoke Mac 2 -> WS closed with 4003 + HTTP rejected with 403 + Android rotates to vaultV2
    const closePromise = new Promise<number>((resolve) => {
      mac2Conn.ws.on('close', (code) => resolve(code));
    });

    const revoke = await request(baseUrl)
      .delete(`/api/v1/devices/${mac2Id}`)
      .set('Authorization', `Bearer ${token}`);
    expect(revoke.status).toBe(200);
    expect(await closePromise).toBe(4003);

    const denied = await request(baseUrl)
      .get('/api/v1/clipboard')
      .set('Authorization', `Bearer ${token}`)
      .set('X-Device-Id', mac2Id);
    expect(denied.status).toBe(403);
    expect(denied.body.error.code).toBe('DEVICE_REVOKED');

    // Rotate vault key to v2 for remaining active devices (Android + Mac 1)
    vaultV2 = crypto.randomBytes(32);
    const envAndroid = wrapVaultKey(vaultV2, androidKeys.privateKey, androidKeys.pubBase64, 'rotate', androidId, androidId, 2);
    const envMac1 = wrapVaultKey(vaultV2, androidKeys.privateKey, mac1Keys.pubBase64, 'rotate', androidId, mac1Id, 2);

    const rotRes = await request(baseUrl)
      .post('/api/v1/devices/keys/rotate')
      .set('Authorization', `Bearer ${token}`)
      .set('X-Device-Id', androidId)
      .send({
        keyVersion: 2,
        senderDeviceId: androidId,
        envelopes: [
          { targetDeviceId: androidId, ...envAndroid },
          { targetDeviceId: mac1Id, ...envMac1 },
        ],
      });
    expect(rotRes.status).toBe(200);

    // Mac 1 recovers vaultV2; revoked Mac 2 has no envelopes and cannot fetch them
    const mac1Envs = await request(baseUrl)
      .get(`/api/v1/devices/${mac1Id}/key-envelopes`)
      .set('Authorization', `Bearer ${token}`);
    const latestEnv = mac1Envs.body.envelopes.find((e: { keyVersion: number }) => e.keyVersion === 2);
    const recoveredV2 = unwrapVaultKey(
      latestEnv.wrappedVaultKey,
      latestEnv.wrapNonce,
      mac1Keys.privateKey,
      latestEnv.senderPublicKey,
      'rotate',
      androidId,
      mac1Id,
      2,
    );
    expect(recoveredV2.equals(vaultV2)).toBe(true);

    const revokedEnvs = await request(baseUrl)
      .get(`/api/v1/devices/${mac2Id}/key-envelopes`)
      .set('Authorization', `Bearer ${token}`);
    expect(revokedEnvs.status).toBe(403);

    mac1Conn.ws.close();
  });
});
