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

function x25519KeyPair() {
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

function aesGcmEncrypt(key: Buffer, plaintext: Buffer, aad: Buffer) {
  const nonce = crypto.randomBytes(12);
  const cipher = crypto.createCipheriv('aes-256-gcm', key, nonce);
  cipher.setAAD(aad);
  const ct = Buffer.concat([cipher.update(plaintext), cipher.final()]);
  return {
    nonceBase64: nonce.toString('base64'),
    ciphertext: Buffer.concat([ct, cipher.getAuthTag()]),
  };
}

function aesGcmDecrypt(key: Buffer, combined: Buffer, nonceBase64: string, aad: Buffer) {
  const nonce = Buffer.from(nonceBase64, 'base64');
  const ct = combined.subarray(0, combined.length - 16);
  const tag = combined.subarray(combined.length - 16);
  const decipher = crypto.createDecipheriv('aes-256-gcm', key, nonce);
  decipher.setAAD(aad);
  decipher.setAuthTag(tag);
  return Buffer.concat([decipher.update(ct), decipher.final()]);
}

describe('Universal Sync Backend End-to-End Integration Suite', () => {
  let runtime: BackendRuntime;
  let port: number;
  let baseUrl: string;
  let jwtPrivateKey: CryptoKey;
  let jwtPublicPem: string;
  const tempStorageDir = path.resolve('./.tmp_test_storage');

  const userA = '11111111-2222-4333-8444-555555555555';
  const userB = '99999999-8888-4777-8666-555555555555';
  let tokenA: string;
  let tokenB: string;

  const androidKeys = x25519KeyPair();
  const macKeys = x25519KeyPair();
  let androidDeviceId: string;
  let macDeviceId: string;
  let vaultKey: Buffer;

  async function signUserJwt(userId: string, email: string) {
    return new SignJWT({ email, role: 'authenticated', is_anonymous: false })
      .setProtectedHeader({ alg: 'ES256' })
      .setSubject(userId)
      .setIssuer('universal-sync-local')
      .setIssuedAt()
      .setExpirationTime('1h')
      .sign(jwtPrivateKey);
  }

  beforeAll(async () => {
    const pool = await ensureCleanTestDatabase();
    await fs.rm(tempStorageDir, { recursive: true, force: true });

    const { privateKey, publicKey } = await generateKeyPair('ES256');
    jwtPrivateKey = privateKey;
    jwtPublicPem = await exportSPKI(publicKey);

    tokenA = await signUserJwt(userA, 'alice@universalsync.test');
    tokenB = await signUserJwt(userB, 'bob@universalsync.test');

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
        LOCAL_DEV_JWT_PUBLIC_KEY_PEM: jwtPublicPem,
        TRUST_PROXY: 1,
      },
    });
    port = await runtime.start(0);
    baseUrl = `http://127.0.0.1:${port}`;
  });

  afterAll(async () => {
    await runtime.stop();
    await fs.rm(tempStorageDir, { recursive: true, force: true });
  });

  it('rejects unauthenticated requests and returns /health', async () => {
    const health = await request(baseUrl).get('/health');
    expect(health.status).toBe(200);
    expect(health.body.status).toBe('ok');

    const unauth = await request(baseUrl).get('/api/v1/auth/me');
    expect(unauth.status).toBe(401);

    const proxied = await request(baseUrl)
      .get('/api/v1/auth/me')
      .set('Authorization', `Bearer ${tokenA}`)
      .set('X-Forwarded-For', '203.0.113.10');
    expect(proxied.status).toBe(200);
  });

  it('registers Android and macOS devices and completes single-use QR pairing with E2EE key wrap', async () => {
    const regAndroid = await request(baseUrl)
      .post('/api/v1/devices/register')
      .set('Authorization', `Bearer ${tokenA}`)
      .send({
        deviceName: 'Pixel 9 Pro',
        platform: 'android',
        devicePublicKey: androidKeys.pubBase64,
        appVersion: '1.0.0',
        deviceFingerprint: 'android-fp-001',
      });
    expect(regAndroid.status).toBe(201);
    androidDeviceId = regAndroid.body.device.id;

    const regMac = await request(baseUrl)
      .post('/api/v1/devices/register')
      .set('Authorization', `Bearer ${tokenA}`)
      .send({
        deviceName: 'MacBook Pro M3',
        platform: 'macos',
        devicePublicKey: macKeys.pubBase64,
        appVersion: '1.0.0',
        deviceFingerprint: 'macos-fp-001',
      });
    expect(regMac.status).toBe(201);
    macDeviceId = regMac.body.device.id;

    // Android generates vault key and starts pairing
    vaultKey = crypto.randomBytes(32);
    const createPair = await request(baseUrl)
      .post('/api/v1/pairing/create')
      .set('Authorization', `Bearer ${tokenA}`)
      .set('X-Device-Id', androidDeviceId)
      .send({ sourceDeviceId: androidDeviceId, keyVersion: 1 });
    expect(createPair.status).toBe(201);
    const { pairingId, pairingToken, qrPayload } = createPair.body;
    expect(qrPayload).toContain('universalsync://pair');

    // Mac consumes pairing token
    const consume = await request(baseUrl)
      .post('/api/v1/pairing/consume')
      .set('Authorization', `Bearer ${tokenA}`)
      .send({
        pairingToken,
        targetDeviceId: macDeviceId,
        targetPublicKey: macKeys.pubBase64,
      });
    expect(consume.status).toBe(200);
    expect(consume.body.pairing.status).toBe('consumed');

    // Replay of single-use pairing token MUST fail
    const replay = await request(baseUrl)
      .post('/api/v1/pairing/consume')
      .set('Authorization', `Bearer ${tokenA}`)
      .send({
        pairingToken,
        targetDeviceId: macDeviceId,
        targetPublicKey: macKeys.pubBase64,
      });
    expect(replay.status).toBe(409);

    // Android wraps vaultKey using X25519(androidPriv, macPub) and completes pairing
    const sharedA = crypto.diffieHellman({
      privateKey: androidKeys.privateKey,
      publicKey: importX25519Pub(macKeys.pubBase64),
    });
    const wrapKeyA = Buffer.from(
      crypto.hkdfSync(
        'sha256',
        sharedA,
        Buffer.from(pairingId, 'utf8'),
        Buffer.from('universalsync-key-wrap-v1', 'utf8'),
        32,
      ),
    );
    const wrapAad = Buffer.from(`${pairingId}|${androidDeviceId}|${macDeviceId}|1`, 'utf8');
    const wrapped = aesGcmEncrypt(wrapKeyA, vaultKey, wrapAad);

    const complete = await request(baseUrl)
      .post('/api/v1/pairing/complete')
      .set('Authorization', `Bearer ${tokenA}`)
      .set('X-Device-Id', androidDeviceId)
      .send({
        pairingId,
        wrappedVaultKey: wrapped.ciphertext.toString('base64'),
        wrapNonce: wrapped.nonceBase64,
        keyVersion: 1,
      });
    expect(complete.status).toBe(200);
    expect(complete.body.pairing.status).toBe('completed');

    // Mac fetches key envelope and recovers identical vaultKey using returned contextSalt
    const envRes = await request(baseUrl)
      .get(`/api/v1/devices/${macDeviceId}/key-envelopes`)
      .set('Authorization', `Bearer ${tokenA}`);
    expect(envRes.status).toBe(200);
    const env = envRes.body.envelopes[0];
    expect(env.contextSalt).toBe(pairingId);
    const sharedB = crypto.diffieHellman({
      privateKey: macKeys.privateKey,
      publicKey: importX25519Pub(env.senderPublicKey),
    });
    const wrapKeyB = Buffer.from(
      crypto.hkdfSync(
        'sha256',
        sharedB,
        Buffer.from(env.contextSalt, 'utf8'),
        Buffer.from('universalsync-key-wrap-v1', 'utf8'),
        32,
      ),
    );
    const recoveredVault = aesGcmDecrypt(
      wrapKeyB,
      Buffer.from(env.wrappedVaultKey, 'base64'),
      env.wrapNonce,
      wrapAad,
    );
    expect(recoveredVault.equals(vaultKey)).toBe(true);
  });

  it('synchronizes encrypted text via REST + WebSocket and prevents duplicate/sync loops', async () => {
    const macWs = new WebSocket(`ws://127.0.0.1:${port}/ws`, {
      headers: {
        Authorization: `Bearer ${tokenA}`,
        'X-Device-Id': macDeviceId,
      },
    });

    const receivedEvents: Array<Record<string, unknown>> = [];
    await new Promise<void>((resolve, reject) => {
      macWs.on('open', () => undefined);
      macWs.on('message', (data) => {
        const parsed = JSON.parse(data.toString('utf8')) as Record<string, unknown>;
        receivedEvents.push(parsed);
        if (parsed.event === 'connection.ready') resolve();
      });
      macWs.on('error', reject);
    });

    const itemId = crypto.randomUUID();
    const plaintext = Buffer.from('Copied on Android: https://universalsync.app', 'utf8');
    const itemKey = Buffer.from(
      crypto.hkdfSync('sha256', vaultKey, Buffer.from(itemId, 'utf8'), Buffer.from('universalsync-item-v1', 'utf8'), 32),
    );
    const aad = buildClipboardAad({
      id: itemId,
      userId: userA,
      sourceDeviceId: androidDeviceId,
      contentType: 'url',
      keyVersion: 1,
    });
    const enc = aesGcmEncrypt(itemKey, plaintext, aad);
    const dedupKey = Buffer.from(
      crypto.hkdfSync('sha256', vaultKey, Buffer.alloc(0), Buffer.from('universalsync-dedup-v1', 'utf8'), 32),
    );
    const contentHash = crypto
      .createHmac('sha256', dedupKey)
      .update(Buffer.from('url:', 'utf8'))
      .update(plaintext)
      .digest('hex');

    const postRes = await request(baseUrl)
      .post('/api/v1/clipboard')
      .set('Authorization', `Bearer ${tokenA}`)
      .set('X-Device-Id', androidDeviceId)
      .send({
        id: itemId,
        sourceDeviceId: androidDeviceId,
        contentType: 'url',
        encryptedContent: enc.ciphertext.toString('base64'),
        encryptionNonce: enc.nonceBase64,
        keyVersion: 1,
        contentHash,
      });
    expect(postRes.status).toBe(201);

    // Wait for WebSocket delivery on macOS
    await new Promise((r) => setTimeout(r, 150));
    const createdEvt = receivedEvents.find((e) => e.event === 'clipboard.created');
    expect(createdEvt).toBeDefined();

    // Mac decrypts payload from realtime event
    const itemPayload = (createdEvt!.payload as { item: Record<string, unknown> }).item;
    const dec = aesGcmDecrypt(
      itemKey,
      Buffer.from(String(itemPayload.encryptedContent), 'base64'),
      String(itemPayload.encryptionNonce),
      aad,
    );
    expect(dec.toString('utf8')).toBe('Copied on Android: https://universalsync.app');

    // Duplicate / sync loop prevention: re-sending same contentHash returns 200 deduplicated
    const dupRes = await request(baseUrl)
      .post('/api/v1/clipboard')
      .set('Authorization', `Bearer ${tokenA}`)
      .set('X-Device-Id', macDeviceId)
      .send({
        sourceDeviceId: macDeviceId,
        contentType: 'url',
        encryptedContent: enc.ciphertext.toString('base64'),
        encryptionNonce: enc.nonceBase64,
        keyVersion: 1,
        contentHash,
      });
    expect(dupRes.status).toBe(200);
    expect(dupRes.body.deduplicated).toBe(true);

    // User B cannot access User A's clipboard item
    const crossUser = await request(baseUrl)
      .get(`/api/v1/clipboard/${itemId}`)
      .set('Authorization', `Bearer ${tokenB}`)
      .set('X-Device-Id', macDeviceId);
    expect(crossUser.status).toBe(403);

    macWs.close();
  });

  it('supports single-shot and chunked encrypted image upload + authenticated private download', async () => {
    const itemId = crypto.randomUUID();
    const fakePng = Buffer.concat([
      Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]),
      crypto.randomBytes(150_000),
    ]);
    const itemKey = Buffer.from(
      crypto.hkdfSync('sha256', vaultKey, Buffer.from(itemId, 'utf8'), Buffer.from('universalsync-item-v1', 'utf8'), 32),
    );
    const aad = buildClipboardAad({
      id: itemId,
      userId: userA,
      sourceDeviceId: macDeviceId,
      contentType: 'image',
      keyVersion: 1,
    });
    const encFull = aesGcmEncrypt(itemKey, fakePng, aad);
    const fakeThumb = crypto.randomBytes(2048);
    const encThumb = aesGcmEncrypt(itemKey, fakeThumb, aad);
    const dedupKey = Buffer.from(
      crypto.hkdfSync('sha256', vaultKey, Buffer.alloc(0), Buffer.from('universalsync-dedup-v1', 'utf8'), 32),
    );
    const contentHash = crypto
      .createHmac('sha256', dedupKey)
      .update(Buffer.from('image:', 'utf8'))
      .update(fakePng)
      .digest('hex');

    // Chunked resumable upload (2 chunks of 80KB)
    const initRes = await request(baseUrl)
      .post('/api/v1/images/upload/init')
      .set('Authorization', `Bearer ${tokenA}`)
      .set('X-Device-Id', macDeviceId)
      .send({
        clipboardItemId: itemId,
        mimeType: 'image/png',
        totalSize: encFull.ciphertext.length,
        chunkSize: 80_000,
      });
    expect(initRes.status).toBe(201);
    const uploadId = initRes.body.session.id;

    const c0 = encFull.ciphertext.subarray(0, 80_000);
    const c1 = encFull.ciphertext.subarray(80_000);

    const put0 = await request(baseUrl)
      .put(`/api/v1/images/upload/${uploadId}/chunk/0`)
      .set('Authorization', `Bearer ${tokenA}`)
      .set('X-Device-Id', macDeviceId)
      .set('Content-Type', 'application/octet-stream')
      .send(c0);
    expect(put0.status).toBe(200);

    const put1 = await request(baseUrl)
      .put(`/api/v1/images/upload/${uploadId}/chunk/1`)
      .set('Authorization', `Bearer ${tokenA}`)
      .set('X-Device-Id', macDeviceId)
      .set('Content-Type', 'application/octet-stream')
      .send(c1);
    expect(put1.status).toBe(200);

    const comp = await request(baseUrl)
      .post(`/api/v1/images/upload/${uploadId}/complete`)
      .set('Authorization', `Bearer ${tokenA}`)
      .set('X-Device-Id', macDeviceId)
      .send({
        encryptionNonce: encFull.nonceBase64,
        keyVersion: 1,
        contentHash,
        imageWidth: 1200,
        imageHeight: 800,
        encryptedThumbnailBase64: encThumb.ciphertext.toString('base64'),
        thumbnailNonce: encThumb.nonceBase64,
      });
    expect(comp.status).toBe(201);
    expect(comp.body.item.storagePath).toContain(userA);

    // Download encrypted image on Android and decrypt
    const dl = await request(baseUrl)
      .get(`/api/v1/images/${itemId}`)
      .set('Authorization', `Bearer ${tokenA}`)
      .set('X-Device-Id', androidDeviceId);
    expect(dl.status).toBe(200);
    expect(dl.headers['x-encryption-nonce']).toBe(encFull.nonceBase64);
    const decryptedImg = aesGcmDecrypt(itemKey, dl.body as Buffer, dl.headers['x-encryption-nonce'], aad);
    expect(decryptedImg.equals(fakePng)).toBe(true);

    // Download encrypted thumbnail
    const dlThumb = await request(baseUrl)
      .get(`/api/v1/images/${itemId}?variant=thumbnail`)
      .set('Authorization', `Bearer ${tokenA}`)
      .set('X-Device-Id', androidDeviceId);
    expect(dlThumb.status).toBe(200);
    const decryptedThumb = aesGcmDecrypt(
      itemKey,
      dlThumb.body as Buffer,
      dlThumb.headers['x-encryption-nonce'],
      aad,
    );
    expect(decryptedThumb.equals(fakeThumb)).toBe(true);
  });

  it('enforces retention cleanup while preserving pinned items and revokes devices immediately', async () => {
    // Update retention to 1 day
    const settingsRes = await request(baseUrl)
      .patch('/api/v1/settings')
      .set('Authorization', `Bearer ${tokenA}`)
      .set('X-Device-Id', androidDeviceId)
      .send({ historyRetentionDays: 1, notificationsEnabled: true });
    expect(settingsRes.status).toBe(200);
    expect(settingsRes.body.settings.historyRetentionDays).toBe(1);

    // Force-expire non-pinned rows in DB and verify retention cleanup deletes only non-pinned
    const listBefore = await request(baseUrl)
      .get('/api/v1/clipboard')
      .set('Authorization', `Bearer ${tokenA}`)
      .set('X-Device-Id', androidDeviceId);
    const firstId = listBefore.body.items[0].id;
    await request(baseUrl)
      .patch(`/api/v1/clipboard/${firstId}`)
      .set('Authorization', `Bearer ${tokenA}`)
      .set('X-Device-Id', androidDeviceId)
      .send({ isPinned: true });

    await runtime.pool.query(
      `UPDATE public.clipboard_items SET expires_at = now() - interval '1 hour' WHERE user_id = $1 AND is_pinned = false`,
      [userA],
    );
    const cleanup = await runtime.retentionService.runCleanupOnce();
    expect(cleanup.deletedItems).toBeGreaterThanOrEqual(1);

    const listAfter = await request(baseUrl)
      .get('/api/v1/clipboard')
      .set('Authorization', `Bearer ${tokenA}`)
      .set('X-Device-Id', androidDeviceId);
    expect(listAfter.body.items.length).toBe(1);
    expect(listAfter.body.items[0].id).toBe(firstId);

    // Revoke Mac device and confirm immediate rejection
    const revokeRes = await request(baseUrl)
      .delete(`/api/v1/devices/${macDeviceId}`)
      .set('Authorization', `Bearer ${tokenA}`);
    expect(revokeRes.status).toBe(200);
    expect(revokeRes.body.revoked).toBe(true);

    const rejected = await request(baseUrl)
      .get('/api/v1/clipboard')
      .set('Authorization', `Bearer ${tokenA}`)
      .set('X-Device-Id', macDeviceId);
    expect(rejected.status).toBe(403);
    expect(rejected.body.error.code).toBe('DEVICE_REVOKED');
  });

  it('empties stored images/screenshots and orphaned blobs via DELETE /api/v1/images without deleting text items', async () => {
    const ws = new WebSocket(`ws://127.0.0.1:${port}/ws`, {
      headers: { Authorization: `Bearer ${tokenA}`, 'X-Device-Id': androidDeviceId },
    });
    const events: Array<Record<string, unknown>> = [];
    await new Promise<void>((resolve, reject) => {
      ws.on('message', (data) => {
        const parsed = JSON.parse(data.toString('utf8')) as Record<string, unknown>;
        events.push(parsed);
        if (parsed.event === 'connection.ready') resolve();
      });
      ws.on('error', reject);
    });

    // Ensure a text item exists so we can prove text history is preserved
    const textId = crypto.randomUUID();
    const textPlain = Buffer.from('Keep this text item safe', 'utf8');
    const textKey = Buffer.from(
      crypto.hkdfSync('sha256', vaultKey, Buffer.from(textId, 'utf8'), Buffer.from('universalsync-item-v1', 'utf8'), 32),
    );
    const textAad = buildClipboardAad({
      id: textId,
      userId: userA,
      sourceDeviceId: androidDeviceId,
      contentType: 'text',
      keyVersion: 1,
    });
    const textEnc = aesGcmEncrypt(textKey, textPlain, textAad);
    const dedupKey = Buffer.from(
      crypto.hkdfSync('sha256', vaultKey, Buffer.alloc(0), Buffer.from('universalsync-dedup-v1', 'utf8'), 32),
    );
    const textHash = crypto.createHmac('sha256', dedupKey).update('text:').update(textPlain).digest('hex');

    const textRes = await request(baseUrl)
      .post('/api/v1/clipboard')
      .set('Authorization', `Bearer ${tokenA}`)
      .set('X-Device-Id', androidDeviceId)
      .send({
        id: textId,
        sourceDeviceId: androidDeviceId,
        contentType: 'text',
        encryptedContent: textEnc.ciphertext.toString('base64'),
        encryptionNonce: textEnc.nonceBase64,
        keyVersion: 1,
        contentHash: textHash,
      });
    expect(textRes.status).toBe(201);

    // Upload an unpinned screenshot and a pinned screenshot
    async function uploadSampleImage(isPinned: boolean, seedByte: number) {
      const imgId = crypto.randomUUID();
      const rawImg = Buffer.concat([Buffer.from([0x89, 0x50, 0x4e, 0x47, seedByte]), crypto.randomBytes(256)]);
      const rawThumb = Buffer.concat([Buffer.from([seedByte]), crypto.randomBytes(64)]);
      const key = Buffer.from(
        crypto.hkdfSync('sha256', vaultKey, Buffer.from(imgId, 'utf8'), Buffer.from('universalsync-item-v1', 'utf8'), 32),
      );
      const aad = buildClipboardAad({
        id: imgId,
        userId: userA,
        sourceDeviceId: androidDeviceId,
        contentType: 'image',
        keyVersion: 1,
      });
      const enc = aesGcmEncrypt(key, rawImg, aad);
      const encThumb = aesGcmEncrypt(key, rawThumb, aad);
      const hash = crypto.createHmac('sha256', dedupKey).update('image:').update(rawImg).digest('hex');
      const res = await request(baseUrl)
        .post('/api/v1/images/upload')
        .set('Authorization', `Bearer ${tokenA}`)
        .set('X-Device-Id', androidDeviceId)
        .field('clipboardItemId', imgId)
        .field('encryptionNonce', enc.nonceBase64)
        .field('thumbnailNonce', encThumb.nonceBase64)
        .field('keyVersion', '1')
        .field('contentHash', hash)
        .field('mimeType', 'image/png')
        .field('isPinned', String(isPinned))
        .attach('image', enc.ciphertext, { filename: 'img.enc', contentType: 'application/octet-stream' })
        .attach('thumbnail', encThumb.ciphertext, { filename: 'thumb.enc', contentType: 'application/octet-stream' });
      expect(res.status).toBe(201);
      return imgId;
    }

    // Capture any pre-existing pinned images from prior test in the suite
    const preList = await request(baseUrl)
      .get('/api/v1/clipboard?type=image&pinned=true')
      .set('Authorization', `Bearer ${tokenA}`)
      .set('X-Device-Id', androidDeviceId);
    const priorPinnedCount = preList.body.items.length;
    const priorPinnedObjects = preList.body.items.reduce(
      (acc: number, it: { storagePath?: string | null; thumbnailPath?: string | null }) =>
        acc + (it.storagePath ? 1 : 0) + (it.thumbnailPath ? 1 : 0),
      0,
    );

    const unpinnedImgId = await uploadSampleImage(false, 0x11);
    const pinnedImgId = await uploadSampleImage(true, 0x22);

    // Plant an orphaned blob in userA's storage folder and a blob in userB's folder
    const userAObjectsDir = path.join(tempStorageDir, 'objects', userA);
    const userBObjectsDir = path.join(tempStorageDir, 'objects', userB);
    await fs.mkdir(userAObjectsDir, { recursive: true });
    await fs.mkdir(userBObjectsDir, { recursive: true });
    await fs.writeFile(path.join(userAObjectsDir, 'orphaned-screenshot.enc'), Buffer.from('orphan'));
    await fs.writeFile(path.join(userBObjectsDir, 'userb-image.enc'), Buffer.from('userb'));

    // 1. Empty unpinned screenshots -> deletes unpinned screenshot + orphan, keeps pinned screenshot + text + userB
    const clearUnpinned = await request(baseUrl)
      .delete('/api/v1/images?includePinned=false')
      .set('Authorization', `Bearer ${tokenA}`)
      .set('X-Device-Id', androidDeviceId);
    expect(clearUnpinned.status).toBe(200);
    expect(clearUnpinned.body.deletedCount).toBe(1);
    expect(clearUnpinned.body.deletedStorageObjects).toBe(3); // unpinned img + thumb + orphan

    await expect(fs.stat(path.join(userAObjectsDir, `${unpinnedImgId}.enc`))).rejects.toThrow();
    await expect(fs.stat(path.join(userAObjectsDir, 'orphaned-screenshot.enc'))).rejects.toThrow();
    await expect(fs.stat(path.join(userAObjectsDir, `${pinnedImgId}.enc`))).resolves.toBeDefined();
    await expect(fs.stat(path.join(userBObjectsDir, 'userb-image.enc'))).resolves.toBeDefined();

    // 2. Empty all screenshots including pinned -> removes remaining pinned images & leaves text intact
    const clearAll = await request(baseUrl)
      .delete('/api/v1/images?includePinned=true')
      .set('Authorization', `Bearer ${tokenA}`)
      .set('X-Device-Id', androidDeviceId);
    expect(clearAll.status).toBe(200);
    expect(clearAll.body.deletedCount).toBe(1 + priorPinnedCount);
    expect(clearAll.body.deletedStorageObjects).toBe(2 + priorPinnedObjects); // pinned img + thumb + prior pinned blobs

    const remainingFiles = await fs.readdir(userAObjectsDir);
    expect(remainingFiles).toEqual([]);
    await expect(fs.stat(path.join(userBObjectsDir, 'userb-image.enc'))).resolves.toBeDefined();

    const listAfter = await request(baseUrl)
      .get('/api/v1/clipboard')
      .set('Authorization', `Bearer ${tokenA}`)
      .set('X-Device-Id', androidDeviceId);
    expect(listAfter.status).toBe(200);
    expect(listAfter.body.items.some((i: { id: string }) => i.id === textId)).toBe(true);
    expect(listAfter.body.items.some((i: { contentType: string }) => i.contentType === 'image')).toBe(false);

    await new Promise((r) => setTimeout(r, 100));
    expect(events.some((e) => e.event === 'images.cleared')).toBe(true);

    ws.close();
  });
});
