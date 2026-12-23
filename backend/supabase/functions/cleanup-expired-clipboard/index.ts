// Supabase Edge Function: cleanup-expired-clipboard
// Deletes expired non-pinned clipboard items, expired pairing tokens,
// expired upload sessions, and cleans up orphaned private storage objects.

import { createClient } from 'https://esm.sh/@supabase/supabase-js@2.49.4';

Deno.serve(async (req: Request) => {
  if (req.method !== 'POST') {
    return new Response(JSON.stringify({ error: 'Method not allowed' }), {
      status: 405,
      headers: { 'Content-Type': 'application/json' },
    });
  }

  const supabaseUrl = Deno.env.get('SUPABASE_URL')!;
  const serviceKey = Deno.env.get('SUPABASE_SERVICE_ROLE_KEY')!;
  const cronSecret = Deno.env.get('CLEANUP_CRON_SECRET');
  const providedSecret = req.headers.get('x-cron-secret');
  const authHeader = req.headers.get('authorization');

  const authorizedByCronSecret = Boolean(cronSecret && providedSecret === cronSecret);
  const authorizedByServiceRole = authHeader === `Bearer ${serviceKey}`;

  if (!authorizedByCronSecret && !authorizedByServiceRole) {
    return new Response(JSON.stringify({ error: 'Unauthorized' }), {
      status: 401,
      headers: { 'Content-Type': 'application/json' },
    });
  }

  const bucket = Deno.env.get('SUPABASE_STORAGE_BUCKET') ?? 'clipboard-images';

  const supabase = createClient(supabaseUrl, serviceKey);
  const nowIso = new Date().toISOString();

  const { data: expiredItems, error: fetchError } = await supabase
    .from('clipboard_items')
    .select('id, storage_path, thumbnail_path')
    .lt('expires_at', nowIso)
    .eq('is_pinned', false)
    .limit(500);

  if (fetchError) {
    return new Response(JSON.stringify({ error: fetchError.message }), {
      status: 500,
      headers: { 'Content-Type': 'application/json' },
    });
  }

  const pathsToDelete: string[] = [];
  const itemIds: string[] = [];

  for (const item of expiredItems ?? []) {
    itemIds.push(item.id);
    if (item.storage_path) pathsToDelete.push(item.storage_path);
    if (item.thumbnail_path) pathsToDelete.push(item.thumbnail_path);
  }

  if (pathsToDelete.length > 0) {
    await supabase.storage.from(bucket).remove(pathsToDelete);
  }

  if (itemIds.length > 0) {
    await supabase.from('clipboard_items').delete().in('id', itemIds);
  }

  await supabase
    .from('device_pairing_tokens')
    .update({ status: 'expired' })
    .eq('status', 'pending')
    .lt('expires_at', nowIso);

  await supabase
    .from('image_upload_sessions')
    .update({ status: 'expired' })
    .eq('status', 'in_progress')
    .lt('expires_at', nowIso);

  return new Response(
    JSON.stringify({
      cleanedItems: itemIds.length,
      cleanedObjects: pathsToDelete.length,
      timestamp: nowIso,
    }),
    {
      status: 200,
      headers: { 'Content-Type': 'application/json' },
    },
  );
});
