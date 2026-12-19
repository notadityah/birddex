import { PutObjectCommand, S3Client } from "@aws-sdk/client-s3";
import { randomUUID } from "node:crypto";
import type { Context } from "hono";
import type { Sql, TransactionSql } from "postgres";
import { getDb } from "../lib/db.js";

// postgres.js 3.x uses Omit for TransactionSql, losing the tagged-template
// signature even though the runtime transaction is callable.
export function transactionQuery(tx: TransactionSql): Sql {
  return tx as TransactionSql & Sql;
}

export const MAX_PHOTO_BYTES = 4 * 1024 * 1024;
type Kind = "sighting" | "feedback";

export async function issuePhoto(
  tx: Sql, userId: string, key: string | null, recordId: string, kind: Kind,
) {
  if (!key) return {};
  const token = randomUUID();
  const [row] = await tx`
    SELECT reserve_photo(${userId}, ${key}, ${token}, ${recordId}, ${kind}) AS reason
  `;
  if (row.reason) return { reason: String(row.reason) };
  return { uploadUrl: new URL("/api/uploads/" + token, process.env.APP_BASE_URL).href };
}

export function uploadDenied(c: Context, reason: string) {
  if (reason === "paused") return c.json({ error: "Photo uploads are paused", reason }, 503);
  if (reason === "storage") return c.json({ error: "Photo storage limit reached", reason }, 409);
  return c.json({ error: "Daily upload limit reached", reason }, 429);
}

export function photoType(data: Buffer, key: string) {
  const ext = key.split(".").pop();
  if ((ext === "jpg" || ext === "jpeg") && data.subarray(0, 3).toString("hex") === "ffd8ff")
    return "image/jpeg";
  if (ext === "png" && data.subarray(0, 8).toString("hex") === "89504e470d0a1a0a")
    return "image/png";
  if (ext === "webp" && data.toString("latin1", 0, 4) === "RIFF" &&
      data.toString("latin1", 8, 12) === "WEBP") return "image/webp";
}

// The random, short-lived ticket is the PUT credential. Existing clients
// already support this two-step protocol, including cross-origin uploads.
export async function uploadPhoto(c: Context, s3: S3Client, token: string) {
  const data = Buffer.from(await c.req.arrayBuffer());
  if (data.length > MAX_PHOTO_BYTES) return c.json({ error: "Photo exceeds 4 MiB" }, 413);
  const db = await getDb();
  return db.begin(async (transaction) => {
    const tx = transactionQuery(transaction);
    const [slot] = await tx`
      SELECT image_key, user_id, record_id, kind,
        (SELECT uploads_paused FROM service_controls WHERE singleton) AS paused
      FROM photo_usage WHERE ticket = ${token} AND bytes IS NULL AND NOT removed
        AND issued_at > clock_timestamp() - interval '5 minutes'
      FOR UPDATE
    `;
    if (!slot) return c.json({ error: "Expired or used upload link" }, 410);
    if (slot.paused !== false) return uploadDenied(c, "paused");
    const type = photoType(data, slot.image_key);
    if (!type) return c.json({ error: "Image format mismatch" }, 415);

    // Lock the target until the write completes. A concurrent deletion will
    // either prevent this upload or see the completed key for S3 cleanup.
    const table = slot.kind === "feedback" ? tx("feedback") : tx("sighting");
    const linked = await tx`
      UPDATE ${table} SET image_key = ${slot.image_key}
      WHERE id = ${slot.record_id} AND user_id = ${slot.user_id} AND image_key IS NULL
      RETURNING id
    `;
    if (!linked.length) return c.json({ error: "Upload target unavailable" }, 410);
    await s3.send(new PutObjectCommand({
      Bucket: process.env.BUCKET_NAME!, Key: slot.image_key, Body: data,
      ContentType: type, IfNoneMatch: "*",
    }), { abortSignal: AbortSignal.timeout(5000) });
    await tx`UPDATE photo_usage SET bytes = ${data.length}, ticket = NULL WHERE ticket = ${token}`;
    return c.body(null, 204);
  });
}
