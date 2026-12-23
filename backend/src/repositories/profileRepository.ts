import { DatabasePool } from '../config/database.js';
import { Profile } from '../types/domain.js';

export class ProfileRepository {
  constructor(private readonly pool: DatabasePool) {}

  async findById(userId: string): Promise<Profile | null> {
    const res = await this.pool.query(
      `SELECT id, email, display_name, avatar_url, created_at, updated_at
       FROM public.profiles
       WHERE id = $1`,
      [userId],
    );
    if (res.rowCount === 0) return null;
    return this.mapRow(res.rows[0]);
  }

  async ensureProfile(params: {
    userId: string;
    email: string;
    displayName?: string | null;
    createAuthUserIfLocalDev?: boolean;
  }): Promise<Profile> {
    const client = await this.pool.connect();
    try {
      await client.query('BEGIN');

      if (params.createAuthUserIfLocalDev) {
        await client.query(
          `INSERT INTO auth.users (id, email, raw_user_meta_data)
           VALUES ($1, $2, jsonb_build_object('display_name', COALESCE($3::text, split_part($2, '@', 1))))
           ON CONFLICT (id) DO NOTHING`,
          [params.userId, params.email, params.displayName ?? null],
        );
      }

      const res = await client.query(
        `INSERT INTO public.profiles (id, email, display_name)
         VALUES ($1, $2, COALESCE($3, split_part($2, '@', 1)))
         ON CONFLICT (id) DO UPDATE
           SET email = EXCLUDED.email
         RETURNING id, email, display_name, avatar_url, created_at, updated_at`,
        [params.userId, params.email, params.displayName ?? null],
      );

      await client.query(
        `INSERT INTO public.user_settings (user_id)
         VALUES ($1)
         ON CONFLICT (user_id) DO NOTHING`,
        [params.userId],
      );

      await client.query('COMMIT');
      return this.mapRow(res.rows[0]);
    } catch (error) {
      await client.query('ROLLBACK');
      throw error;
    } finally {
      client.release();
    }
  }

  async deleteUserCascade(userId: string): Promise<void> {
    await this.pool.query(`DELETE FROM public.profiles WHERE id = $1`, [userId]);
  }

  private mapRow(row: Record<string, unknown>): Profile {
    return {
      id: String(row.id),
      email: String(row.email),
      displayName: row.display_name ? String(row.display_name) : null,
      avatarUrl: row.avatar_url ? String(row.avatar_url) : null,
      createdAt: new Date(String(row.created_at)).toISOString(),
      updatedAt: new Date(String(row.updated_at)).toISOString(),
    };
  }
}
