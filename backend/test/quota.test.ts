import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { PGlite } from '@electric-sql/pglite';

test('quota migration, shared limits, denied attempts and UTC resets', async () => {
  const db = new PGlite();
  const schema = readFileSync(join(__dirname, '../lambda/migrate/schema.sql'), 'utf8');
  const migration = schema.split('-- BEGIN detection quotas')[1].split('-- END detection quotas')[0];
  const reserve = async (id: string, minute = 1) => {
    const result = await db.query<{reason: string | null; retry_after: number | null}>(
      'SELECT * FROM reserve_detection($1, $2, 2, 3)', [id, minute],
    );
    return result.rows[0];
  };
  try {
    await db.exec(`CREATE TABLE "user" (id text PRIMARY KEY);
      INSERT INTO "user" VALUES ('a'), ('b'), ('c');`);
    await db.exec(migration);
    expect((await reserve('a')).reason).toBeNull();
    await db.exec(migration);
    const minute = await reserve('a');
    expect(minute.reason).toBe('user_minute');
    expect(minute.retry_after).toBeGreaterThan(0);
    expect(minute.retry_after).toBeLessThanOrEqual(60);
    await db.exec("UPDATE detection_usage SET minute_start = now() - interval '2 minutes'");
    expect((await reserve('a')).reason).toBeNull();
    expect((await reserve('a')).reason).toBe('user_day');
    const results = await Promise.all(['b', 'c'].map(id => reserve(id)));
    expect(results.filter(r => !r.reason)).toHaveLength(1);
    expect(results.find(r => r.reason)?.reason).toBe('global_day');
    await db.exec(`UPDATE detection_total SET day_start = '-infinity';
      UPDATE detection_usage SET day_start = '-infinity', minute_start = '-infinity';`);
    expect((await reserve('a')).reason).toBeNull();
    await db.exec(`DELETE FROM "user" WHERE id = 'a'`);
    expect((await db.query("SELECT * FROM detection_usage WHERE user_id = 'a'")).rows).toHaveLength(0);
    expect((await db.query('SELECT day_count FROM detection_total')).rows).toEqual([{day_count: 1}]);
  } finally {
    await db.close();
  }
}, 30000);
