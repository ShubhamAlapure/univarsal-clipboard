-- Universal Sync: Core PostgreSQL Schema
-- Migration: 20261223000100_init_schema.sql

CREATE SCHEMA IF NOT EXISTS private;

-- Ensure pgcrypto is available if needed, while built-in gen_random_uuid() works in PG 13+
CREATE EXTENSION IF NOT EXISTS pgcrypto;

-- ---------------------------------------------------------------------------
-- Helper trigger functions (private schema, non-exposed)
-- ---------------------------------------------------------------------------

CREATE OR REPLACE FUNCTION private.set_updated_at()
RETURNS trigger
LANGUAGE plpgsql
SECURITY INVOKER
SET search_path = ''
AS $$
BEGIN
  NEW.updated_at = now();
  RETURN NEW;
END;
$$;

-- ---------------------------------------------------------------------------
-- 1. profiles
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS public.profiles (
  id uuid PRIMARY KEY REFERENCES auth.users(id) ON DELETE CASCADE,
  email text NOT NULL,
  display_name text,
  avatar_url text,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT profiles_email_non_empty CHECK (char_length(trim(email)) > 0)
);

CREATE INDEX IF NOT EXISTS profiles_email_idx ON public.profiles (lower(email));

CREATE TRIGGER profiles_set_updated_at
  BEFORE UPDATE ON public.profiles
  FOR EACH ROW
  EXECUTE FUNCTION private.set_updated_at();

-- ---------------------------------------------------------------------------
-- 2. devices
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS public.devices (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id uuid NOT NULL REFERENCES public.profiles(id) ON DELETE CASCADE,
  device_name text NOT NULL,
  platform text NOT NULL,
  device_public_key text NOT NULL,
  app_version text NOT NULL DEFAULT '1.0.0',
  device_fingerprint text,
  key_version integer NOT NULL DEFAULT 1,
  last_seen_at timestamptz NOT NULL DEFAULT now(),
  is_active boolean NOT NULL DEFAULT true,
  revoked_at timestamptz,
  created_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT devices_name_length CHECK (char_length(trim(device_name)) BETWEEN 1 AND 120),
  CONSTRAINT devices_platform_check CHECK (platform IN ('android', 'macos', 'ios', 'windows', 'linux', 'web')),
  CONSTRAINT devices_public_key_non_empty CHECK (char_length(trim(device_public_key)) >= 32),
  CONSTRAINT devices_key_version_positive CHECK (key_version >= 1),
  CONSTRAINT devices_id_user_unique UNIQUE (id, user_id)
);

CREATE INDEX IF NOT EXISTS devices_user_id_idx ON public.devices (user_id);
CREATE INDEX IF NOT EXISTS devices_user_active_idx ON public.devices (user_id, is_active);
CREATE UNIQUE INDEX IF NOT EXISTS devices_active_fingerprint_uidx
  ON public.devices (user_id, device_fingerprint)
  WHERE device_fingerprint IS NOT NULL AND is_active = true;

-- ---------------------------------------------------------------------------
-- 3. device_pairing_tokens
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS public.device_pairing_tokens (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id uuid NOT NULL REFERENCES public.profiles(id) ON DELETE CASCADE,
  source_device_id uuid NOT NULL REFERENCES public.devices(id) ON DELETE CASCADE,
  target_device_id uuid REFERENCES public.devices(id) ON DELETE SET NULL,
  token_hash text NOT NULL UNIQUE,
  short_code_hash text UNIQUE,
  source_public_key text NOT NULL,
  target_public_key text,
  wrapped_vault_key text,
  wrap_nonce text,
  key_version integer NOT NULL DEFAULT 1,
  status text NOT NULL DEFAULT 'pending',
  expires_at timestamptz NOT NULL,
  consumed_at timestamptz,
  completed_at timestamptz,
  created_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT pairing_status_check CHECK (status IN ('pending', 'consumed', 'completed', 'expired', 'revoked')),
  CONSTRAINT pairing_key_version_positive CHECK (key_version >= 1)
);

CREATE INDEX IF NOT EXISTS device_pairing_tokens_user_id_idx ON public.device_pairing_tokens (user_id);
CREATE INDEX IF NOT EXISTS device_pairing_tokens_source_device_id_idx ON public.device_pairing_tokens (source_device_id);
CREATE INDEX IF NOT EXISTS device_pairing_tokens_target_device_id_idx ON public.device_pairing_tokens (target_device_id) WHERE target_device_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS device_pairing_tokens_expires_at_idx ON public.device_pairing_tokens (expires_at);

-- ---------------------------------------------------------------------------
-- 4. device_key_envelopes (supports key rotation & device revocation)
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS public.device_key_envelopes (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id uuid NOT NULL REFERENCES public.profiles(id) ON DELETE CASCADE,
  target_device_id uuid NOT NULL REFERENCES public.devices(id) ON DELETE CASCADE,
  sender_device_id uuid NOT NULL REFERENCES public.devices(id) ON DELETE CASCADE,
  sender_public_key text NOT NULL,
  wrapped_vault_key text NOT NULL,
  wrap_nonce text NOT NULL,
  key_version integer NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT device_key_envelopes_target_version_uidx UNIQUE (target_device_id, key_version),
  CONSTRAINT device_key_envelopes_key_version_positive CHECK (key_version >= 1)
);

CREATE INDEX IF NOT EXISTS device_key_envelopes_user_id_idx ON public.device_key_envelopes (user_id);
CREATE INDEX IF NOT EXISTS device_key_envelopes_target_device_idx ON public.device_key_envelopes (target_device_id);
CREATE INDEX IF NOT EXISTS device_key_envelopes_sender_device_idx ON public.device_key_envelopes (sender_device_id);

-- ---------------------------------------------------------------------------
-- 5. clipboard_items
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS public.clipboard_items (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id uuid NOT NULL REFERENCES public.profiles(id) ON DELETE CASCADE,
  source_device_id uuid REFERENCES public.devices(id) ON DELETE SET NULL,
  source_device_name text,
  content_type text NOT NULL,
  encrypted_content text,
  encryption_nonce text NOT NULL,
  key_version integer NOT NULL DEFAULT 1,
  content_hash text NOT NULL,
  storage_path text,
  thumbnail_path text,
  thumbnail_nonce text,
  mime_type text,
  file_size bigint,
  image_width integer,
  image_height integer,
  is_pinned boolean NOT NULL DEFAULT false,
  is_favorite boolean NOT NULL DEFAULT false,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  expires_at timestamptz,
  CONSTRAINT clipboard_items_content_type_check CHECK (content_type IN ('text', 'url', 'code', 'image')),
  CONSTRAINT clipboard_items_file_size_check CHECK (file_size IS NULL OR file_size >= 0),
  CONSTRAINT clipboard_items_dimensions_check CHECK (
    (image_width IS NULL OR image_width > 0) AND
    (image_height IS NULL OR image_height > 0)
  ),
  CONSTRAINT clipboard_items_payload_check CHECK (
    (content_type IN ('text', 'url', 'code') AND encrypted_content IS NOT NULL) OR
    (content_type = 'image' AND storage_path IS NOT NULL)
  ),
  CONSTRAINT clipboard_items_key_version_positive CHECK (key_version >= 1)
);

CREATE INDEX IF NOT EXISTS clipboard_items_user_id_idx ON public.clipboard_items (user_id);
CREATE INDEX IF NOT EXISTS clipboard_items_source_device_id_idx ON public.clipboard_items (source_device_id);
CREATE INDEX IF NOT EXISTS clipboard_items_created_at_idx ON public.clipboard_items (user_id, created_at DESC);
CREATE INDEX IF NOT EXISTS clipboard_items_content_hash_idx ON public.clipboard_items (user_id, content_hash);
CREATE INDEX IF NOT EXISTS clipboard_items_content_type_idx ON public.clipboard_items (user_id, content_type, created_at DESC);
CREATE INDEX IF NOT EXISTS clipboard_items_expires_at_idx
  ON public.clipboard_items (expires_at)
  WHERE expires_at IS NOT NULL AND is_pinned = false;

CREATE TRIGGER clipboard_items_set_updated_at
  BEFORE UPDATE ON public.clipboard_items
  FOR EACH ROW
  EXECUTE FUNCTION private.set_updated_at();

-- ---------------------------------------------------------------------------
-- 6. user_settings
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS public.user_settings (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id uuid NOT NULL UNIQUE REFERENCES public.profiles(id) ON DELETE CASCADE,
  auto_sync_enabled boolean NOT NULL DEFAULT true,
  text_sync_enabled boolean NOT NULL DEFAULT true,
  image_sync_enabled boolean NOT NULL DEFAULT true,
  wifi_only_images boolean NOT NULL DEFAULT false,
  history_retention_days integer NOT NULL DEFAULT 7,
  notifications_enabled boolean NOT NULL DEFAULT true,
  theme text NOT NULL DEFAULT 'system',
  sensitive_content_filter boolean NOT NULL DEFAULT true,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT user_settings_retention_check CHECK (history_retention_days IN (0, 1, 7, 30)),
  CONSTRAINT user_settings_theme_check CHECK (theme IN ('system', 'light', 'dark'))
);

CREATE TRIGGER user_settings_set_updated_at
  BEFORE UPDATE ON public.user_settings
  FOR EACH ROW
  EXECUTE FUNCTION private.set_updated_at();

-- ---------------------------------------------------------------------------
-- 7. device_sync_state
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS public.device_sync_state (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  device_id uuid NOT NULL UNIQUE,
  user_id uuid NOT NULL REFERENCES public.profiles(id) ON DELETE CASCADE,
  last_received_event_id uuid REFERENCES public.clipboard_items(id) ON DELETE SET NULL,
  last_sync_at timestamptz,
  connection_status text NOT NULL DEFAULT 'offline',
  updated_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT device_sync_state_device_owner_fk
    FOREIGN KEY (device_id, user_id) REFERENCES public.devices(id, user_id) ON DELETE CASCADE,
  CONSTRAINT device_sync_state_status_check
    CHECK (connection_status IN ('online', 'syncing', 'paused', 'offline', 'revoked'))
);

CREATE INDEX IF NOT EXISTS device_sync_state_user_id_idx ON public.device_sync_state (user_id);
CREATE INDEX IF NOT EXISTS device_sync_state_last_event_idx ON public.device_sync_state (last_received_event_id) WHERE last_received_event_id IS NOT NULL;

CREATE TRIGGER device_sync_state_set_updated_at
  BEFORE UPDATE ON public.device_sync_state
  FOR EACH ROW
  EXECUTE FUNCTION private.set_updated_at();

-- ---------------------------------------------------------------------------
-- 8. image_upload_sessions (resumable / chunked encrypted uploads)
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS public.image_upload_sessions (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id uuid NOT NULL REFERENCES public.profiles(id) ON DELETE CASCADE,
  device_id uuid NOT NULL REFERENCES public.devices(id) ON DELETE CASCADE,
  clipboard_item_id uuid NOT NULL,
  mime_type text NOT NULL,
  total_size bigint NOT NULL,
  chunk_size integer NOT NULL,
  total_chunks integer NOT NULL,
  received_chunks integer[] NOT NULL DEFAULT '{}',
  status text NOT NULL DEFAULT 'in_progress',
  expires_at timestamptz NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT image_upload_sessions_size_check CHECK (total_size > 0 AND total_size <= 26214400),
  CONSTRAINT image_upload_sessions_chunk_check CHECK (chunk_size > 0 AND total_chunks > 0),
  CONSTRAINT image_upload_sessions_status_check CHECK (status IN ('in_progress', 'completed', 'aborted', 'expired'))
);

CREATE INDEX IF NOT EXISTS image_upload_sessions_user_id_idx ON public.image_upload_sessions (user_id);
CREATE INDEX IF NOT EXISTS image_upload_sessions_device_id_idx ON public.image_upload_sessions (device_id);
CREATE INDEX IF NOT EXISTS image_upload_sessions_expires_at_idx ON public.image_upload_sessions (expires_at);

-- ---------------------------------------------------------------------------
-- Auto-create profile and default settings when an auth.users row is created
-- ---------------------------------------------------------------------------

CREATE OR REPLACE FUNCTION private.handle_new_user()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $$
BEGIN
  INSERT INTO public.profiles (id, email, display_name, avatar_url)
  VALUES (
    NEW.id,
    COALESCE(NEW.email, ''),
    COALESCE(NEW.raw_user_meta_data ->> 'display_name', split_part(COALESCE(NEW.email, 'user'), '@', 1)),
    NEW.raw_user_meta_data ->> 'avatar_url'
  )
  ON CONFLICT (id) DO NOTHING;

  INSERT INTO public.user_settings (user_id)
  VALUES (NEW.id)
  ON CONFLICT (user_id) DO NOTHING;

  RETURN NEW;
END;
$$;

REVOKE EXECUTE ON FUNCTION private.handle_new_user() FROM PUBLIC, anon, authenticated;

DROP TRIGGER IF EXISTS on_auth_user_created ON auth.users;
CREATE TRIGGER on_auth_user_created
  AFTER INSERT ON auth.users
  FOR EACH ROW
  EXECUTE FUNCTION private.handle_new_user();
