import { createClient, SupabaseClient } from '@supabase/supabase-js';
import { AppConfig } from './env.js';

export interface SupabaseClients {
  admin: SupabaseClient | null;
}

export function createSupabaseClients(config: AppConfig): SupabaseClients {
  if (!config.SUPABASE_URL || !config.SUPABASE_SERVICE_ROLE_KEY) {
    return { admin: null };
  }

  const admin = createClient(config.SUPABASE_URL, config.SUPABASE_SERVICE_ROLE_KEY, {
    auth: {
      autoRefreshToken: false,
      persistSession: false,
    },
  });

  return { admin };
}
