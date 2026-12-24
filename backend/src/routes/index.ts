import express, { Router } from 'express';
import multer from 'multer';
import { AppConfig } from '../config/env.js';
import { AuthController } from '../controllers/authController.js';
import { ClipboardController } from '../controllers/clipboardController.js';
import { DeviceController } from '../controllers/deviceController.js';
import { HealthController } from '../controllers/healthController.js';
import { ImageController } from '../controllers/imageController.js';
import { PairingController } from '../controllers/pairingController.js';
import { SettingsController } from '../controllers/settingsController.js';
import { pairingRateLimiter, uploadRateLimiter } from '../middleware/rateLimit.js';

export interface RouteDependencies {
  config: AppConfig;
  requireAuth: express.RequestHandler;
  requireActiveDevice: express.RequestHandler;
  healthController: HealthController;
  authController: AuthController;
  deviceController: DeviceController;
  pairingController: PairingController;
  clipboardController: ClipboardController;
  imageController: ImageController;
  settingsController: SettingsController;
}

export function createApiRouter(deps: RouteDependencies): Router {
  const router = Router();
  const upload = multer({
    storage: multer.memoryStorage(),
    limits: {
      fileSize: deps.config.MAX_IMAGE_SIZE_BYTES + 1024,
      files: 2,
    },
  });

  // Public health check
  router.get('/health', deps.healthController.check);

  // Versioned API v1
  const v1 = Router();
  v1.use(deps.requireAuth);

  // Auth
  v1.get('/auth/me', deps.authController.me);
  v1.delete('/auth/account', deps.authController.deleteAccount);

  // Devices
  v1.post('/devices/register', deps.deviceController.register);
  v1.get('/devices', deps.deviceController.list);
  v1.patch('/devices/:id', deps.deviceController.update);
  v1.delete('/devices/:id', deps.deviceController.revoke);
  v1.get('/devices/:id/key-envelopes', deps.deviceController.getKeyEnvelopes);
  v1.post('/devices/keys/rotate', deps.requireActiveDevice, deps.deviceController.rotateKeys);

  // Pairing
  v1.post('/pairing/create', pairingRateLimiter, deps.requireActiveDevice, deps.pairingController.create);
  v1.post('/pairing/consume', pairingRateLimiter, deps.pairingController.consume);
  v1.post('/pairing/complete', pairingRateLimiter, deps.requireActiveDevice, deps.pairingController.complete);
  v1.get('/pairing/status', deps.pairingController.status);

  // Clipboard
  v1.post('/clipboard', deps.requireActiveDevice, deps.clipboardController.create);
  v1.get('/clipboard', deps.requireActiveDevice, deps.clipboardController.list);
  v1.get('/clipboard/:id', deps.requireActiveDevice, deps.clipboardController.getOne);
  v1.patch('/clipboard/:id', deps.requireActiveDevice, deps.clipboardController.update);
  v1.delete('/clipboard/:id', deps.requireActiveDevice, deps.clipboardController.deleteOne);
  v1.post('/clipboard/bulk-delete', deps.requireActiveDevice, deps.clipboardController.bulkDelete);
  v1.delete('/clipboard', deps.requireActiveDevice, deps.clipboardController.clearAll);
  v1.post('/clipboard/sync/ack', deps.requireActiveDevice, deps.clipboardController.ackSync);

  // Images (encrypted private blobs)
  v1.post(
    '/images/upload',
    uploadRateLimiter,
    deps.requireActiveDevice,
    upload.fields([
      { name: 'image', maxCount: 1 },
      { name: 'thumbnail', maxCount: 1 },
    ]),
    deps.imageController.upload,
  );
  v1.post('/images/upload/init', uploadRateLimiter, deps.requireActiveDevice, deps.imageController.initChunkUpload);
  v1.put(
    '/images/upload/:uploadId/chunk/:index',
    uploadRateLimiter,
    deps.requireActiveDevice,
    express.raw({ type: ['application/octet-stream', '*/*'], limit: '6mb' }),
    deps.imageController.uploadChunk,
  );
  v1.post(
    '/images/upload/:uploadId/complete',
    uploadRateLimiter,
    deps.requireActiveDevice,
    deps.imageController.completeChunkUpload,
  );
  v1.get('/images/:id', deps.requireActiveDevice, deps.imageController.download);
  v1.delete('/images', deps.requireActiveDevice, deps.imageController.clearAll);
  v1.delete('/images/:id', deps.requireActiveDevice, deps.imageController.delete);

  // Settings
  v1.get('/settings', deps.settingsController.get);
  v1.patch('/settings', deps.settingsController.update);

  router.use('/api/v1', v1);
  return router;
}
