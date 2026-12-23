import dotenv from 'dotenv';
import { z } from 'zod';

dotenv.config();

const envSchema = z.object({
  PORT: z.coerce.number().int().min(0).max(65535).default(3001),
  NODE_ENV: z.enum(['development', 'test', 'production']).default('development'),
  LOG_LEVEL: z.enum(['debug', 'info', 'warn', 'error']).default('info'),

  SUPABASE_URL: z.string().url().optional().or(z.literal('')),
  SUPABASE_PUBLISHABLE_KEY: z.string().optional().default(''),
  SUPABASE_ANON_KEY: z.string().optional().default(''),
  SUPABASE_SERVICE_ROLE_KEY: z.string().optional().default(''),
  SUPABASE_JWT_SECRET: z.string().optional().default(''),

  DATABASE_URL: z
    .string()
    .min(1)
    .default('postgresql://postgres:postgres@127.0.0.1:5432/universal_sync'),
  DATABASE_SSL_CA_PATH: z.string().optional().default(''),

  STORAGE_PROVIDER: z.enum(['supabase', 'local']).default('local'),
  LOCAL_STORAGE_DIR: z.string().default('./local_storage'),
  SUPABASE_STORAGE_BUCKET: z.string().default('clipboard-images'),

  MAX_IMAGE_SIZE_BYTES: z.coerce.number().int().positive().max(104857600).default(26214400),
  CLIPBOARD_MAX_TEXT_BYTES: z.coerce.number().int().positive().max(10485760).default(1048576),
  DEFAULT_RETENTION_DAYS: z.coerce.number().int().refine((v) => [0, 1, 7, 30].includes(v)).default(7),
  PAIRING_TOKEN_TTL_SECONDS: z.coerce.number().int().min(60).max(900).default(300),

  AUTH_MODE: z.enum(['supabase', 'local-dev']).default('supabase'),
  LOCAL_DEV_JWT_PUBLIC_KEY_PEM: z.string().optional().default(''),
  ALLOWED_ORIGINS: z.string().default('http://localhost:3001'),
  TRUST_PROXY: z.coerce.number().int().min(0).max(10).optional(),
});

export type AppConfig = z.infer<typeof envSchema>;

export function loadConfig(overrides: Partial<Record<keyof AppConfig, string | number>> = {}): AppConfig {
  const merged = {
    ...process.env,
    ...overrides,
  };
  const parsed = envSchema.safeParse(merged);
  if (!parsed.success) {
    const details = parsed.error.issues.map((i) => `${i.path.join('.')}: ${i.message}`).join('; ');
    throw new Error(`Invalid environment configuration: ${details}`);
  }
  return parsed.data;
}
