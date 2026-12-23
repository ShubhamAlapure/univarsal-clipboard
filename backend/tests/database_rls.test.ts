import pg from 'pg';
import { afterAll, beforeAll, describe, expect, it } from 'vitest';
import { ensureCleanTestDatabase } from './helpers/testDb.js';

describe('PostgreSQL Migrations, Triggers, Indexes & RLS Isolation', () => {
  let pool: pg.Pool;

  const userA = 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa';
  const userB = 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb';
  const deviceA = '11111111-aaaa-4aaa-8aaa-111111111111';
  const itemA = '22222222-aaaa-4aaa-8aaa-222222222222';

  beforeAll(async () => {
    pool = await ensureCleanTestDatabase();
    await pool.query(
      `INSERT INTO auth.users (id, email, raw_user_meta_data)
       VALUES
         ($1, 'alice@universalsync.test', '{"display_name":"Alice"}'::jsonb),
         ($2, 'bob@universalsync.test', '{"display_name":"Bob"}'::jsonb)`,
      [userA, userB],
    );
  });

  afterAll(async () => {
    await pool.end();
  });

  it('auto-creates profiles and default user_settings via auth.users trigger', async () => {
    const profileRes = await pool.query(`SELECT id, email, display_name FROM public.profiles ORDER BY email`);
    expect(profileRes.rowCount).toBe(2);
    expect(profileRes.rows[0].display_name).toBe('Alice');

    const settingsRes = await pool.query(
      `SELECT history_retention_days, auto_sync_enabled FROM public.user_settings WHERE user_id = $1`,
      [userA],
    );
    expect(settingsRes.rowCount).toBe(1);
    expect(settingsRes.rows[0].history_retention_days).toBe(7);
    expect(settingsRes.rows[0].auto_sync_enabled).toBe(true);
  });

  it('creates all required indexes on clipboard_items and foreign keys', async () => {
    const idxRes = await pool.query(
      `SELECT indexname FROM pg_indexes WHERE schemaname = 'public' AND tablename = 'clipboard_items'`,
    );
    const names = idxRes.rows.map((r) => String(r.indexname));
    expect(names).toContain('clipboard_items_user_id_idx');
    expect(names).toContain('clipboard_items_source_device_id_idx');
    expect(names).toContain('clipboard_items_created_at_idx');
    expect(names).toContain('clipboard_items_content_hash_idx');
    expect(names).toContain('clipboard_items_content_type_idx');
  });

  it('blocks anon role completely and strictly isolates userA vs userB via RLS', async () => {
    const client = await pool.connect();
    try {
      // Seed a device, clipboard item, and storage object for userA as superuser
      await client.query(
        `INSERT INTO public.devices (id, user_id, device_name, platform, device_public_key)
         VALUES ($1, $2, 'Alice Pixel', 'android', 'AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=')`,
        [deviceA, userA],
      );
      await client.query(
        `INSERT INTO public.clipboard_items (id, user_id, source_device_id, content_type, encrypted_content, encryption_nonce, content_hash)
         VALUES ($1, $2, $3, 'text', 'AAAA', 'BBBBBBBBBBBBBBBB', repeat('ab', 32))`,
        [itemA, userA, deviceA],
      );
      await client.query(
        `INSERT INTO storage.objects (bucket_id, name, owner)
         VALUES ('clipboard-images', $1, $2)`,
        [`${userA}/photo.enc`, userA],
      );

      // 1. Anon must be denied permission
      await client.query('BEGIN');
      await client.query('SET LOCAL ROLE anon');
      await expect(client.query('SELECT * FROM public.clipboard_items')).rejects.toThrow();
      await client.query('ROLLBACK');

      // 2. Authenticated User A sees User A rows
      await client.query('BEGIN');
      await client.query('SET LOCAL ROLE authenticated');
      await client.query(`SELECT set_config('request.jwt.claim.sub', $1, true)`, [userA]);
      const aItems = await client.query('SELECT id FROM public.clipboard_items');
      expect(aItems.rowCount).toBe(1);
      const aStorage = await client.query('SELECT name FROM storage.objects');
      expect(aStorage.rowCount).toBe(1);
      await client.query('COMMIT');

      // 3. Authenticated User B sees 0 rows of User A and cannot update/delete/insert for User A
      await client.query('BEGIN');
      await client.query('SET LOCAL ROLE authenticated');
      await client.query(`SELECT set_config('request.jwt.claim.sub', $1, true)`, [userB]);
      const bItems = await client.query('SELECT id FROM public.clipboard_items');
      expect(bItems.rowCount).toBe(0);
      const bStorage = await client.query('SELECT name FROM storage.objects');
      expect(bStorage.rowCount).toBe(0);

      const delAttempt = await client.query('DELETE FROM public.clipboard_items WHERE id = $1', [itemA]);
      expect(delAttempt.rowCount).toBe(0);

      await expect(
        client.query(
          `INSERT INTO public.clipboard_items (user_id, content_type, encrypted_content, encryption_nonce, content_hash)
           VALUES ($1, 'text', 'AAAA', 'BBBBBBBBBBBBBBBB', repeat('cd', 32))`,
          [userA],
        ),
      ).rejects.toThrow();
      await client.query('ROLLBACK');
    } finally {
      client.release();
    }
  });
});
