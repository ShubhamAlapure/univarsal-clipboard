import http from 'node:http';
import cors from 'cors';
import express, { Express } from 'express';
import helmet from 'helmet';
import { KeyLike } from 'jose';
import { createDatabasePool, DatabasePool } from './config/database.js';
import { AppConfig, loadConfig } from './config/env.js';
import { createSupabaseClients } from './config/supabase.js';
import { AuthController } from './controllers/authController.js';
import { ClipboardController } from './controllers/clipboardController.js';
import { DeviceController } from './controllers/deviceController.js';
import { HealthController } from './controllers/healthController.js';
import { ImageController } from './controllers/imageController.js';
import { PairingController } from './controllers/pairingController.js';
import { SettingsController } from './controllers/settingsController.js';
import {
  createActiveDeviceMiddleware,
  createAuthMiddleware,
  SupabaseTokenVerifier,
  TokenVerifier,
} from './middleware/auth.js';
import { createErrorHandler } from './middleware/errorHandler.js';
import { apiRateLimiter } from './middleware/rateLimit.js';
import { ClipboardRepository } from './repositories/clipboardRepository.js';
import { DeviceRepository } from './repositories/deviceRepository.js';
import { PairingRepository } from './repositories/pairingRepository.js';
import { ProfileRepository } from './repositories/profileRepository.js';
import { SettingsRepository } from './repositories/settingsRepository.js';
import { createBlobStorage } from './repositories/storageRepository.js';
import { createApiRouter } from './routes/index.js';
import { AuthService } from './services/authService.js';
import { ClipboardService } from './services/clipboardService.js';
import { DeviceService } from './services/deviceService.js';
import { ImageService } from './services/imageService.js';
import { PairingService } from './services/pairingService.js';
import { RetentionService } from './services/retentionService.js';
import { SettingsService } from './services/settingsService.js';
import { Logger } from './utils/logger.js';
import { RealtimeHub } from './websocket/realtimeServer.js';

export interface BackendRuntime {
  app: Express;
  server: http.Server;
  pool: DatabasePool;
  realtimeHub: RealtimeHub;
  retentionService: RetentionService;
  config: AppConfig;
  start: (port?: number) => Promise<number>;
  stop: () => Promise<void>;
}

export interface CreateBackendOptions {
  configOverrides?: Partial<Record<keyof AppConfig, string | number>>;
  tokenVerifier?: TokenVerifier;
  localJwtPublicKey?: KeyLike;
  pool?: DatabasePool;
}

export function createBackendRuntime(options: CreateBackendOptions = {}): BackendRuntime {
  const config = loadConfig(options.configOverrides);
  const logger = new Logger(config.LOG_LEVEL);
  const pool = options.pool ?? createDatabasePool(config);
  const { admin: supabaseAdmin } = createSupabaseClients(config);

  const profileRepo = new ProfileRepository(pool);
  const deviceRepo = new DeviceRepository(pool);
  const pairingRepo = new PairingRepository(pool);
  const clipboardRepo = new ClipboardRepository(pool);
  const settingsRepo = new SettingsRepository(pool);
  const storage = createBlobStorage(config, supabaseAdmin);

  const tokenVerifier =
    options.tokenVerifier ??
    new SupabaseTokenVerifier(config, supabaseAdmin, options.localJwtPublicKey);

  const realtimeHub = new RealtimeHub(tokenVerifier, deviceRepo, supabaseAdmin, config, logger);

  const authService = new AuthService(
    profileRepo,
    deviceRepo,
    settingsRepo,
    clipboardRepo,
    storage,
    supabaseAdmin,
  );
  const deviceService = new DeviceService(deviceRepo, realtimeHub);
  const pairingService = new PairingService(pairingRepo, deviceRepo, realtimeHub, config);
  const clipboardService = new ClipboardService(
    clipboardRepo,
    settingsRepo,
    deviceRepo,
    storage,
    realtimeHub,
    config,
  );
  const imageService = new ImageService(
    clipboardRepo,
    settingsRepo,
    deviceRepo,
    storage,
    realtimeHub,
    config,
  );
  const settingsService = new SettingsService(settingsRepo, clipboardRepo, realtimeHub);
  const retentionService = new RetentionService(clipboardRepo, pairingRepo, storage, logger);

  const app = express();
  app.disable('x-powered-by');
  const trustProxyHops =
    config.TRUST_PROXY !== undefined ? config.TRUST_PROXY : config.NODE_ENV === 'production' ? 1 : 0;
  if (trustProxyHops > 0) {
    app.set('trust proxy', trustProxyHops);
  }
  app.use(helmet());

  const allowedOrigins = config.ALLOWED_ORIGINS.split(',')
    .map((o) => o.trim())
    .filter(Boolean);
  app.use(
    cors({
      origin: (origin, cb) => {
        if (!origin || allowedOrigins.includes('*') || allowedOrigins.includes(origin)) {
          cb(null, true);
          return;
        }
        cb(new Error('Origin not allowed by CORS'));
      },
      credentials: true,
    }),
  );

  app.use(express.json({ limit: '2mb' }));
  app.use('/api/v1', apiRateLimiter);

  const requireAuth = createAuthMiddleware(tokenVerifier, profileRepo, config);
  const requireActiveDevice = createActiveDeviceMiddleware(deviceRepo);

  app.use(
    createApiRouter({
      config,
      requireAuth,
      requireActiveDevice,
      healthController: new HealthController(pool),
      authController: new AuthController(authService),
      deviceController: new DeviceController(deviceService),
      pairingController: new PairingController(pairingService),
      clipboardController: new ClipboardController(clipboardService),
      imageController: new ImageController(imageService),
      settingsController: new SettingsController(settingsService),
    }),
  );

  app.use((_req, res) => {
    res.status(404).json({
      error: {
        code: 'ROUTE_NOT_FOUND',
        message: 'Endpoint not found',
      },
    });
  });

  app.use(createErrorHandler(logger));

  const server = http.createServer(app);
  realtimeHub.attachToServer(server);

  return {
    app,
    server,
    pool,
    realtimeHub,
    retentionService,
    config,
    start: async (port = config.PORT) => {
      await new Promise<void>((resolve) => {
        server.listen(port, '0.0.0.0', () => resolve());
      });
      retentionService.startScheduler();
      const addr = server.address();
      return typeof addr === 'object' && addr ? addr.port : port;
    },
    stop: async () => {
      retentionService.stopScheduler();
      await realtimeHub.close();
      await new Promise<void>((resolve) => server.close(() => resolve()));
      await pool.end();
    },
  };
}
