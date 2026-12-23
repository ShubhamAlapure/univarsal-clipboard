import fs from 'node:fs';
import { fileURLToPath } from 'node:url';
import pg from 'pg';
import { AppConfig } from './env.js';

const { Pool } = pg;

export type DatabasePool = pg.Pool;

const DEFAULT_SUPABASE_CA_PATH = fileURLToPath(
  new URL('../../certs/prod-ca-2021.crt', import.meta.url),
);

function resolveSslConfig(config: AppConfig): pg.PoolConfig['ssl'] {
  const isLocal =
    config.DATABASE_URL.includes('127.0.0.1') || config.DATABASE_URL.includes('localhost');
  if (isLocal) {
    return false;
  }

  const isSupabaseHost =
    config.DATABASE_URL.includes('supabase.co') || config.DATABASE_URL.includes('supabase.com');
  const usesSsl =
    isSupabaseHost ||
    config.DATABASE_URL.includes('sslmode=require') ||
    config.NODE_ENV === 'production';

  if (!usesSsl) {
    return false;
  }

  const candidateCaPath = config.DATABASE_SSL_CA_PATH || (isSupabaseHost ? DEFAULT_SUPABASE_CA_PATH : '');
  if (candidateCaPath && fs.existsSync(candidateCaPath)) {
    return {
      rejectUnauthorized: true,
      ca: fs.readFileSync(candidateCaPath, 'utf8'),
    };
  }

  return { rejectUnauthorized: true };
}

export function createDatabasePool(config: AppConfig): pg.Pool {
  return new Pool({
    connectionString: config.DATABASE_URL,
    max: 20,
    idleTimeoutMillis: 30_000,
    connectionTimeoutMillis: 10_000,
    ssl: resolveSslConfig(config),
  });
}
