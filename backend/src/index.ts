import { createBackendRuntime } from './app.js';
import { Logger } from './utils/logger.js';

async function main() {
  const runtime = createBackendRuntime();
  const logger = new Logger(runtime.config.LOG_LEVEL);
  const boundPort = await runtime.start(runtime.config.PORT);

  logger.info('Universal Sync backend started', {
    port: boundPort,
    authMode: runtime.config.AUTH_MODE,
    storageProvider: runtime.config.STORAGE_PROVIDER,
  });

  const shutdown = async (signal: string) => {
    logger.info('Shutting down gracefully', { signal });
    await runtime.stop();
    process.exit(0);
  };

  process.on('SIGINT', () => void shutdown('SIGINT'));
  process.on('SIGTERM', () => void shutdown('SIGTERM'));
}

main().catch((err) => {
  console.error('Fatal startup error:', err);
  process.exit(1);
});
