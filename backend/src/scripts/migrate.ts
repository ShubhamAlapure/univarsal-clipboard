import fs from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { createDatabasePool } from '../config/database.js';
import { loadConfig } from '../config/env.js';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const migrationsDir = path.resolve(__dirname, '../../supabase/migrations');

async function runMigrations() {
  const config = loadConfig();
  const pool = createDatabasePool(config);

  try {
    const files = (await fs.readdir(migrationsDir))
      .filter((f) => f.endsWith('.sql'))
      .sort();

    await pool.query(`
      CREATE TABLE IF NOT EXISTS public.schema_migrations_log (
        filename text PRIMARY KEY,
        applied_at timestamptz NOT NULL DEFAULT now()
      );
    `);

    for (const file of files) {
      const check = await pool.query(
        `SELECT 1 FROM public.schema_migrations_log WHERE filename = $1`,
        [file],
      );
      if ((check.rowCount ?? 0) > 0) {
        console.log(`Skipping already applied migration: ${file}`);
        continue;
      }

      const sql = await fs.readFile(path.join(migrationsDir, file), 'utf8');
      console.log(`Applying migration: ${file}`);
      await pool.query('BEGIN');
      try {
        await pool.query(sql);
        await pool.query(
          `INSERT INTO public.schema_migrations_log (filename) VALUES ($1)`,
          [file],
        );
        await pool.query('COMMIT');
      } catch (err) {
        await pool.query('ROLLBACK');
        throw err;
      }
    }

    console.log('All migrations applied successfully.');
  } finally {
    await pool.end();
  }
}

runMigrations().catch((err) => {
  console.error('Migration failed:', err);
  process.exit(1);
});
