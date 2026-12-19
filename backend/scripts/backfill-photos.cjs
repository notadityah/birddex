const { database } = require("./services.cjs");
const { execFileSync } = require("node:child_process");

// Import sizes only. Never download photos or log object keys. Reruns skip
// existing reservations, including active uploads and already deleted keys.
async function backfill() {
  const bucket = execFileSync("aws", ["lambda", "get-function-configuration",
    "--region", "ap-southeast-2", "--function-name", "birddex-api",
    "--query", "Environment.Variables.BUCKET_NAME", "--output", "text"],
    { encoding: "utf8" }).trim();
  const db = await database();
  let token, imported = 0;
  try {
    do {
      const page = JSON.parse(execFileSync("aws", ["s3api", "list-objects-v2",
        "--region", "ap-southeast-2", "--bucket", bucket, "--prefix", "images/",
        "--no-paginate", "--output", "json", ...(token ? ["--continuation-token", token] : [])],
        { encoding: "utf8", maxBuffer: 8 * 1024 * 1024 }));
      const objects = (page.Contents || []).map(({Key, Size}) => ({key: Key, size: Size}));
      const result = await db.query(`
        INSERT INTO photo_usage(image_key, user_id, bytes)
        SELECT photos.key, records.user_id, photos.size
        FROM jsonb_to_recordset($1::jsonb) photos(key text, size bigint)
        JOIN (SELECT image_key, user_id FROM sighting
              UNION ALL SELECT image_key, user_id FROM feedback) records
          ON photos.key = records.image_key
        WHERE photos.size > 0 ON CONFLICT DO NOTHING`, [JSON.stringify(objects)]);
      imported += result.rowCount;
      token = page.NextContinuationToken;
    } while (token);
    console.log("Existing photo sizes imported:", imported);
  } finally {
    await db.end();
  }
}

backfill().catch(err => {
  console.error("Photo usage import failed", err.code);
  process.exitCode = 1;
});
