-- Add explicit context_salt to device_key_envelopes so pairing and key-rotation
-- key unwrapping is deterministic across restarts and offline reconnects.

ALTER TABLE public.device_key_envelopes
  ADD COLUMN IF NOT EXISTS context_salt text NOT NULL DEFAULT 'rotate';
