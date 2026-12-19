import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { PGlite } from '@electric-sql/pglite';

test('independent switches, reservations and cumulative upload caps', async () => {
  const db = new PGlite();
  const schema = readFileSync(join(__dirname, '../lambda/migrate/schema.sql'), 'utf8');
  const migrate = async () => {
    for (const name of ['detection', 'upload']) {
      await db.exec(schema.split('-- BEGIN ' + name + ' quotas')[1].split('-- END ' + name + ' quotas')[0]);
    }
  };
  const reserve = async () => (await db.query<{ reason: string | null }>(
    "SELECT reserve_photo('a',gen_random_uuid()::text,gen_random_uuid(),'r','feedback') AS reason"
  )).rows[0].reason;
  try {
    await db.exec(`CREATE TABLE "user" (id text PRIMARY KEY); INSERT INTO "user" VALUES ('a');`);
    await migrate();
    await db.exec('UPDATE service_controls SET uploads_paused = true');
    await migrate();
    expect(await reserve()).toBe('paused');
    expect((await db.query("SELECT reason FROM reserve_detection('a',5,30,1000)")).rows[0]).toEqual({reason: null});
    await db.exec('UPDATE service_controls SET uploads_paused = false, detection_paused = true');
    expect((await db.query("SELECT reason FROM reserve_detection('a',5,30,1000)")).rows[0]).toEqual({reason: 'paused'});
    expect((await db.query('SELECT day_count FROM detection_total')).rows[0]).toEqual({day_count: 1});
    await db.exec("INSERT INTO photo_usage(image_key,user_id,bytes) VALUES ('old','a',496*1048576)");
    expect(await reserve()).toBeNull();
    expect(await reserve()).toBe('storage');
    await db.exec("UPDATE photo_usage SET issued_at = now() - interval '7 minutes' WHERE ticket IS NOT NULL");
    expect(await reserve()).toBeNull();
    await db.exec(`UPDATE photo_usage SET removed = true;
      INSERT INTO photo_usage(image_key,user_id,issued_at,removed,bytes)
      SELECT i::text,'a',now(),true,123 FROM generate_series(1,50) i`);
    expect(await reserve()).toBe('user_day');
    await db.exec("UPDATE photo_usage SET issued_at = now() - interval '1 day'");
    expect(await reserve()).toBeNull();
    await db.exec(`INSERT INTO photo_usage(image_key,user_id,issued_at,removed,bytes)
      SELECT i::text,'b',now(),true,4194304 FROM generate_series(1,512) i`);
    expect(await reserve()).toBe('global_day');
    await db.exec(`UPDATE photo_usage SET bytes=1;
      INSERT INTO photo_usage(image_key,user_id,issued_at,bytes)
      SELECT i::text,'b',now(),1 FROM generate_series(513,2000) i`);
    expect(await reserve()).toBe('global_day');
  } finally {
    await db.close();
  }
}, 30000);
