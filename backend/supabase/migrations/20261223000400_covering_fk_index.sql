-- Add covering index on device_sync_state(device_id, user_id) for composite FK device_sync_state_device_owner_fk.

CREATE INDEX IF NOT EXISTS device_sync_state_device_owner_idx
  ON public.device_sync_state (device_id, user_id);
