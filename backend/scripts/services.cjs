// Operator-only CLI. Uses the active AWS CLI login, never prints credentials.
const { execFileSync } = require("node:child_process");
const { Client } = require("pg");

function aws(...args) {
  return execFileSync("aws", ["--region", "ap-southeast-2", ...args, "--output", "text"],
    { encoding: "utf8", stdio: ["ignore", "pipe", "pipe"] }).trim();
}

async function database() {
  const secret = aws("lambda", "get-function-configuration", "--function-name", "birddex-api",
    "--query", "Environment.Variables.APP_SECRET_ARN");
  const { DATABASE_URL } = JSON.parse(aws("secretsmanager", "get-secret-value",
    "--secret-id", secret, "--query", "SecretString"));
  const url = new URL(DATABASE_URL);
  if (!url.hostname.endsWith(".neon.tech")) throw Error("Unexpected database");
  url.searchParams.delete("sslmode");
  const db = new Client({
    connectionString: url.href, ssl: { rejectUnauthorized: true }, connectionTimeoutMillis: 10000,
  });
  await db.connect();
  return db;
}

async function main([action, service, ...extra]) {
  const valid = action === "status" && !service ||
    ["pause", "resume"].includes(action) && ["detection", "uploads"].includes(service);
  if (!valid || extra.length) {
    console.error("Usage: node scripts/services.cjs status | (pause|resume) (detection|uploads)");
    process.exitCode = 2;
    return;
  }
  const db = await database();
  try {
    if (service) {
      const field = service === "uploads" ? "uploads_paused" : "detection_paused";
      await db.query("UPDATE service_controls SET " + field + " = $1 WHERE singleton", [action === "pause"]);
    }
    const { rows } = await db.query("SELECT detection_paused, uploads_paused FROM service_controls WHERE singleton");
    if (!rows.length) throw Error("Missing controls");
    console.table(rows);
  } finally {
    await db.end();
  }
}

module.exports = { database };
if (require.main === module) main(process.argv.slice(2)).catch(err => {
  console.error("Could not access BirdDex controls. Check AWS login and database migration.", err.code);
  process.exitCode = 1;
});
