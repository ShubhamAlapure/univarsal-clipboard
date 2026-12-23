-- Universal Sync: Row Level Security, Grants, Private Storage, and Realtime Authorization
-- Migration: 20261223000200_rls_and_storage.sql

-- ---------------------------------------------------------------------------
-- Least-privilege role grants (never expose private clipboard tables to anon)
-- ---------------------------------------------------------------------------

REVOKE ALL ON ALL TABLES IN SCHEMA public FROM anon, PUBLIC;
GRANT USAGE ON SCHEMA public TO authenticated, service_role;

GRANT SELECT, INSERT, UPDATE ON public.profiles TO authenticated;
GRANT SELECT, INSERT, UPDATE, DELETE ON public.devices TO authenticated;
GRANT SELECT, INSERT, UPDATE, DELETE ON public.device_pairing_tokens TO authenticated;
GRANT SELECT, INSERT, DELETE ON public.device_key_envelopes TO authenticated;
GRANT SELECT, INSERT, UPDATE, DELETE ON public.clipboard_items TO authenticated;
GRANT SELECT, INSERT, UPDATE ON public.user_settings TO authenticated;
GRANT SELECT, INSERT, UPDATE ON public.device_sync_state TO authenticated;
GRANT SELECT, INSERT, UPDATE, DELETE ON public.image_upload_sessions TO authenticated;

GRANT ALL ON ALL TABLES IN SCHEMA public TO service_role;

-- ---------------------------------------------------------------------------
-- Enable Row Level Security on every exposed table
-- ---------------------------------------------------------------------------

ALTER TABLE public.profiles ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.devices ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.device_pairing_tokens ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.device_key_envelopes ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.clipboard_items ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.user_settings ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.device_sync_state ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.image_upload_sessions ENABLE ROW LEVEL SECURITY;

-- ---------------------------------------------------------------------------
-- RLS Policies (using TO authenticated + cached (select auth.uid()))
-- ---------------------------------------------------------------------------

-- profiles
CREATE POLICY profiles_select_own ON public.profiles
  FOR SELECT TO authenticated
  USING ((select auth.uid()) = id);

CREATE POLICY profiles_insert_own ON public.profiles
  FOR INSERT TO authenticated
  WITH CHECK ((select auth.uid()) = id);

CREATE POLICY profiles_update_own ON public.profiles
  FOR UPDATE TO authenticated
  USING ((select auth.uid()) = id)
  WITH CHECK ((select auth.uid()) = id);

-- devices
CREATE POLICY devices_select_own ON public.devices
  FOR SELECT TO authenticated
  USING ((select auth.uid()) = user_id);

CREATE POLICY devices_insert_own ON public.devices
  FOR INSERT TO authenticated
  WITH CHECK ((select auth.uid()) = user_id);

CREATE POLICY devices_update_own ON public.devices
  FOR UPDATE TO authenticated
  USING ((select auth.uid()) = user_id)
  WITH CHECK ((select auth.uid()) = user_id);

CREATE POLICY devices_delete_own ON public.devices
  FOR DELETE TO authenticated
  USING ((select auth.uid()) = user_id);

-- device_pairing_tokens
CREATE POLICY pairing_tokens_select_own ON public.device_pairing_tokens
  FOR SELECT TO authenticated
  USING ((select auth.uid()) = user_id);

CREATE POLICY pairing_tokens_insert_own ON public.device_pairing_tokens
  FOR INSERT TO authenticated
  WITH CHECK ((select auth.uid()) = user_id);

CREATE POLICY pairing_tokens_update_own ON public.device_pairing_tokens
  FOR UPDATE TO authenticated
  USING ((select auth.uid()) = user_id)
  WITH CHECK ((select auth.uid()) = user_id);

CREATE POLICY pairing_tokens_delete_own ON public.device_pairing_tokens
  FOR DELETE TO authenticated
  USING ((select auth.uid()) = user_id);

-- device_key_envelopes
CREATE POLICY key_envelopes_select_own ON public.device_key_envelopes
  FOR SELECT TO authenticated
  USING ((select auth.uid()) = user_id);

CREATE POLICY key_envelopes_insert_own ON public.device_key_envelopes
  FOR INSERT TO authenticated
  WITH CHECK ((select auth.uid()) = user_id);

CREATE POLICY key_envelopes_delete_own ON public.device_key_envelopes
  FOR DELETE TO authenticated
  USING ((select auth.uid()) = user_id);

-- clipboard_items
CREATE POLICY clipboard_items_select_own ON public.clipboard_items
  FOR SELECT TO authenticated
  USING ((select auth.uid()) = user_id);

CREATE POLICY clipboard_items_insert_own ON public.clipboard_items
  FOR INSERT TO authenticated
  WITH CHECK ((select auth.uid()) = user_id);

CREATE POLICY clipboard_items_update_own ON public.clipboard_items
  FOR UPDATE TO authenticated
  USING ((select auth.uid()) = user_id)
  WITH CHECK ((select auth.uid()) = user_id);

CREATE POLICY clipboard_items_delete_own ON public.clipboard_items
  FOR DELETE TO authenticated
  USING ((select auth.uid()) = user_id);

-- user_settings
CREATE POLICY user_settings_select_own ON public.user_settings
  FOR SELECT TO authenticated
  USING ((select auth.uid()) = user_id);

CREATE POLICY user_settings_insert_own ON public.user_settings
  FOR INSERT TO authenticated
  WITH CHECK ((select auth.uid()) = user_id);

CREATE POLICY user_settings_update_own ON public.user_settings
  FOR UPDATE TO authenticated
  USING ((select auth.uid()) = user_id)
  WITH CHECK ((select auth.uid()) = user_id);

-- device_sync_state
CREATE POLICY device_sync_state_select_own ON public.device_sync_state
  FOR SELECT TO authenticated
  USING ((select auth.uid()) = user_id);

CREATE POLICY device_sync_state_insert_own ON public.device_sync_state
  FOR INSERT TO authenticated
  WITH CHECK ((select auth.uid()) = user_id);

CREATE POLICY device_sync_state_update_own ON public.device_sync_state
  FOR UPDATE TO authenticated
  USING ((select auth.uid()) = user_id)
  WITH CHECK ((select auth.uid()) = user_id);

-- image_upload_sessions
CREATE POLICY image_upload_sessions_select_own ON public.image_upload_sessions
  FOR SELECT TO authenticated
  USING ((select auth.uid()) = user_id);

CREATE POLICY image_upload_sessions_insert_own ON public.image_upload_sessions
  FOR INSERT TO authenticated
  WITH CHECK ((select auth.uid()) = user_id);

CREATE POLICY image_upload_sessions_update_own ON public.image_upload_sessions
  FOR UPDATE TO authenticated
  USING ((select auth.uid()) = user_id)
  WITH CHECK ((select auth.uid()) = user_id);

CREATE POLICY image_upload_sessions_delete_own ON public.image_upload_sessions
  FOR DELETE TO authenticated
  USING ((select auth.uid()) = user_id);

-- ---------------------------------------------------------------------------
-- Private Storage Bucket ('clipboard-images') & RLS on storage.objects
-- ---------------------------------------------------------------------------

INSERT INTO storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
VALUES (
  'clipboard-images',
  'clipboard-images',
  false,
  26214400,
  ARRAY['application/octet-stream']
)
ON CONFLICT (id) DO UPDATE SET
  public = EXCLUDED.public,
  file_size_limit = EXCLUDED.file_size_limit,
  allowed_mime_types = EXCLUDED.allowed_mime_types;

CREATE POLICY clipboard_images_select_own ON storage.objects
  FOR SELECT TO authenticated
  USING (
    bucket_id = 'clipboard-images'
    AND (storage.foldername(name))[1] = (select auth.uid())::text
  );

CREATE POLICY clipboard_images_insert_own ON storage.objects
  FOR INSERT TO authenticated
  WITH CHECK (
    bucket_id = 'clipboard-images'
    AND (storage.foldername(name))[1] = (select auth.uid())::text
  );

CREATE POLICY clipboard_images_update_own ON storage.objects
  FOR UPDATE TO authenticated
  USING (
    bucket_id = 'clipboard-images'
    AND (storage.foldername(name))[1] = (select auth.uid())::text
  )
  WITH CHECK (
    bucket_id = 'clipboard-images'
    AND (storage.foldername(name))[1] = (select auth.uid())::text
  );

CREATE POLICY clipboard_images_delete_own ON storage.objects
  FOR DELETE TO authenticated
  USING (
    bucket_id = 'clipboard-images'
    AND (storage.foldername(name))[1] = (select auth.uid())::text
  );

-- ---------------------------------------------------------------------------
-- Supabase Realtime Private Channel Authorization (realtime.messages)
-- Topic format: user:<user_uuid>:clipboard
-- ---------------------------------------------------------------------------

DO $$
BEGIN
  IF EXISTS (
    SELECT 1
    FROM information_schema.tables
    WHERE table_schema = 'realtime'
      AND table_name = 'messages'
  ) THEN
    IF NOT EXISTS (
      SELECT 1
      FROM pg_class c
      JOIN pg_namespace n ON n.oid = c.relnamespace
      WHERE n.nspname = 'realtime'
        AND c.relname = 'messages'
        AND c.relrowsecurity = true
    ) THEN
      ALTER TABLE realtime.messages ENABLE ROW LEVEL SECURITY;
    END IF;

    DROP POLICY IF EXISTS universal_sync_realtime_select ON realtime.messages;
    CREATE POLICY universal_sync_realtime_select ON realtime.messages
      FOR SELECT TO authenticated
      USING (
        (select realtime.topic()) = ('user:' || (select auth.uid())::text || ':clipboard')
        AND realtime.messages.extension IN ('broadcast', 'presence')
      );

    DROP POLICY IF EXISTS universal_sync_realtime_insert ON realtime.messages;
    CREATE POLICY universal_sync_realtime_insert ON realtime.messages
      FOR INSERT TO authenticated
      WITH CHECK (
        (select realtime.topic()) = ('user:' || (select auth.uid())::text || ':clipboard')
        AND realtime.messages.extension IN ('broadcast', 'presence')
      );
  END IF;
END
$$;
