/**
 * API Lambda — Hono REST server handling birds, sightings, gallery, feedback, and admin CRUD.
 *
 * Auth: Each protected route manually calls getSession()/requireAdmin() to validate the
 * better-auth session cookie. This is a manual auth guard — there's no middleware because
 * some routes (GET /api/birds) are public.
 *
 * Images: Sighting images are stored in S3 under `images/{userId}/{uuid}.{ext}`.
 * Clients receive single-use PUT URLs for upload and presigned GET URLs for viewing.
 */
import {
  S3Client,
  DeleteObjectCommand,
  GetObjectCommand,
} from "@aws-sdk/client-s3";
import { getSignedUrl } from "@aws-sdk/s3-request-presigner";
import { betterAuth } from "better-auth";
import { admin } from "better-auth/plugins/admin";
import { Hono } from "hono";
import { handle } from "hono/aws-lambda";
import { randomUUID } from "crypto";
import { getDb, getPgPool } from "../lib/db.js";
import { getSecretJson } from "../lib/secrets.js";
import { issuePhoto, transactionQuery, uploadDenied, uploadPhoto } from "./uploads.js";

import { monthlyBudget, usage } from "./usage.js";

const s3 = new S3Client({});

const ALLOWED_EXTS = new Set(["jpg", "jpeg", "png", "webp"]);
const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const MAX_OFFSET = 100_000;

// S3 delete is best-effort: log and continue on failure so the DB record is still
// cleaned up. Orphaned S3 objects can be garbage-collected later if needed.
async function deleteS3Object(key: string) {
  try {
    await s3.send(
      new DeleteObjectCommand({
        Bucket: process.env.BUCKET_NAME!,
        Key: key,
      }),
    );
    const db = await getDb();
    await db`UPDATE photo_usage SET removed = TRUE WHERE image_key = ${key}`;
  } catch (err) {
    console.error("Failed to delete S3 object:", key, err);
  }
}

interface AppSecret {
  BETTER_AUTH_SECRET: string;
}

// eslint-disable-next-line @typescript-eslint/no-explicit-any
let auth: any = null;

// Lazy-init better-auth on first request (warm starts reuse the cached instance).
// Uses pg Pool (not postgres.js) because better-auth's Kysely adapter requires node-pg.
async function getAuth() {
  if (auth) return auth as ReturnType<typeof betterAuth>;
  const [pool, appSecret] = await Promise.all([
    getPgPool(3),
    getSecretJson<AppSecret>(process.env.APP_SECRET_ARN!),
  ]);
  auth = betterAuth({
    secret: appSecret.BETTER_AUTH_SECRET,
    baseURL: process.env.APP_BASE_URL,
    trustedOrigins: (process.env.FRONTEND_ORIGIN ?? "")
      .split(",")
      .filter(Boolean),
    database: pool,
    plugins: [admin()],
    advanced: {
      defaultCookieAttributes: {
        sameSite: "none",
        secure: true,
      },
    },
  });
  return auth as ReturnType<typeof betterAuth>;
}

async function getSession(req: Request) {
  const a = await getAuth();
  return a.api.getSession({ headers: req.headers });
}

async function requireAdmin(req: Request) {
  const session = await getSession(req);
  if (!session || (session.user as Record<string, unknown>).role !== "admin")
    return null;
  return session;
}

const app = new Hono();

app.put("/api/uploads/:token", async (c) => {
  const token = c.req.param("token");
  if (!UUID_RE.test(token)) return c.json({ error: "Invalid upload link" }, 400);
  return uploadPhoto(c, s3, token);
});

// GET /api/birds — public endpoint
app.get("/api/birds", async (c) => {
  const db = await getDb();
  const rows = await db`
    SELECT id, name, scientific_name, slug, wingspan, length, weight,
           conservation_status, habitat, diet, call_description, fun_fact,
           rarity, appearance
    FROM bird ORDER BY name
  `;
  return c.json(rows);
});

// All sighting routes require authentication
app.get("/api/sightings", async (c) => {
  const session = await getSession(c.req.raw);
  if (!session) return c.json({ error: "Unauthorized" }, 401);

  const db = await getDb();
  const rows = await db`
    SELECT s.id, s.bird_id, b.slug, b.name AS bird_name, s.image_key, s.detected_at, s.notes, s.created_at, s.public
    FROM sighting s
    JOIN bird b ON b.id = s.bird_id
    WHERE s.user_id = ${session.user.id}
    ORDER BY s.created_at DESC
  `;

  const enriched = await Promise.all(
    rows.map(async (row) => {
      let image_url: string | null = null;
      if (row.image_key) {
        image_url = await getSignedUrl(
          s3,
          new GetObjectCommand({
            Bucket: process.env.BUCKET_NAME!,
            Key: row.image_key as string,
          }),
          { expiresIn: 3600 },
        );
      }
      return { ...row, image_url };
    }),
  );

  return c.json(enriched);
});

app.post("/api/sightings", async (c) => {
  const session = await getSession(c.req.raw);
  if (!session) return c.json({ error: "Unauthorized" }, 401);

  let body: {
    birdId?: number;
    imageExt?: string;
    detectedAt?: string;
    notes?: string;
    public?: boolean;
  };
  try {
    body = await c.req.json();
  } catch {
    return c.json({ error: "Invalid JSON body" }, 400);
  }

  if (!body.birdId || typeof body.birdId !== "number" || body.birdId < 1) {
    return c.json({ error: "birdId must be a positive number" }, 400);
  }

  let imageKey: string | null = null;
  if (body.imageExt !== undefined) {
    const rawExt = typeof body.imageExt === "string" ? body.imageExt.trim().toLowerCase() : "";
    if (!ALLOWED_EXTS.has(rawExt)) {
      return c.json(
        { error: "Invalid image extension. Allowed: jpg, jpeg, png, webp" },
        400,
      );
    }
    imageKey = `images/${session.user.id}/${randomUUID()}.${rawExt}`;
  }

  const detectedAt = body.detectedAt ? new Date(body.detectedAt) : new Date();
  if (isNaN(detectedAt.getTime())) {
    return c.json({ error: "Invalid detectedAt date" }, 400);
  }

  const isPublic = body.public === true;
  const birdId = body.birdId;

  const db = await getDb();
  const id = randomUUID();
  const result = await db.begin(async (transaction) => {
    const tx = transactionQuery(transaction);
    const slot = await issuePhoto(tx, session.user.id, imageKey, id, "sighting");
    if (slot.reason) return slot;
    await tx`
      INSERT INTO sighting (id, user_id, bird_id, image_key, detected_at, notes, public)
      VALUES (
        ${id},
        ${session.user.id},
        ${birdId},
        NULL,
        ${detectedAt},
        ${body.notes ?? null},
        ${isPublic}
      )
    `;
    return slot;
  });
  if (result.reason) return uploadDenied(c, result.reason);
  const { uploadUrl } = result;
  return c.json({ id, imageKey, uploadUrl }, 201);
});

// PATCH /api/sightings/:id — toggle public flag
app.patch("/api/sightings/:id", async (c) => {
  const session = await getSession(c.req.raw);
  if (!session) return c.json({ error: "Unauthorized" }, 401);

  let body: { public?: boolean };
  try {
    body = await c.req.json();
  } catch {
    return c.json({ error: "Invalid JSON body" }, 400);
  }

  if (typeof body.public !== "boolean") {
    return c.json({ error: "public must be a boolean" }, 400);
  }

  const db = await getDb();
  const result = await db`
    UPDATE sighting SET public = ${body.public}
    WHERE id = ${c.req.param("id")} AND user_id = ${session.user.id}
    RETURNING id, public
  `;

  if (result.length === 0) return c.json({ error: "Not found" }, 404);
  return c.json(result[0]);
});

// GET /api/gallery — paginated feed of non-anonymous sightings (auth required)
app.get("/api/gallery", async (c) => {
  const session = await getSession(c.req.raw);
  if (!session) return c.json({ error: "Unauthorized" }, 401);

  const limit = Math.min(parseInt(c.req.query("limit") ?? "20", 10), 100);
  const offset = Math.min(parseInt(c.req.query("offset") ?? "0", 10), MAX_OFFSET);
  const birdId = c.req.query("birdId")?.trim();

  const db = await getDb();

  let rows;
  let totalResult;

  if (birdId) {
    const bid = parseInt(birdId, 10);
    rows = await db`
      SELECT s.id, s.bird_id, b.name AS bird_name, b.scientific_name, b.slug,
             s.image_key, s.detected_at, s.notes, s.created_at,
             CASE WHEN u.gallery_anonymous THEN 'Anonymous' ELSE u.name END AS user_name
      FROM sighting s
      JOIN bird b ON b.id = s.bird_id
      JOIN "user" u ON u.id = s.user_id
      WHERE s.public = TRUE AND s.bird_id = ${bid}
      ORDER BY s.created_at DESC
      LIMIT ${limit} OFFSET ${offset}
    `;
    totalResult = await db`
      SELECT COUNT(*)::int AS count FROM sighting WHERE public = TRUE AND bird_id = ${bid}
    `;
  } else {
    rows = await db`
      SELECT s.id, s.bird_id, b.name AS bird_name, b.scientific_name, b.slug,
             s.image_key, s.detected_at, s.notes, s.created_at,
             CASE WHEN u.gallery_anonymous THEN 'Anonymous' ELSE u.name END AS user_name
      FROM sighting s
      JOIN bird b ON b.id = s.bird_id
      JOIN "user" u ON u.id = s.user_id
      WHERE s.public = TRUE
      ORDER BY s.created_at DESC
      LIMIT ${limit} OFFSET ${offset}
    `;
    totalResult = await db`
      SELECT COUNT(*)::int AS count FROM sighting WHERE public = TRUE
    `;
  }

  const enriched = await Promise.all(
    rows.map(async (row) => {
      let image_url: string | null = null;
      if (row.image_key) {
        image_url = await getSignedUrl(
          s3,
          new GetObjectCommand({
            Bucket: process.env.BUCKET_NAME!,
            Key: row.image_key as string,
          }),
          { expiresIn: 3600 },
        );
      }
      // image_key is deliberately NOT returned here: keys are
      // `images/{userId}/...`, so exposing it would leak the owner's user id
      // and defeat gallery_anonymous, which only masks the display name.
      const { image_key: _omitted, ...safe } = row;
      return { ...safe, image_url };
    }),
  );

  return c.json({
    sightings: enriched,
    total: totalResult[0].count,
    limit,
    offset,
  });
});

// GET /api/account/settings
app.get("/api/account/settings", async (c) => {
  const session = await getSession(c.req.raw);
  if (!session) return c.json({ error: "Unauthorized" }, 401);

  const db = await getDb();
  const result = await db`
    SELECT gallery_anonymous FROM "user" WHERE id = ${session.user.id}
  `;

  return c.json({ galleryAnonymous: result[0]?.gallery_anonymous ?? false });
});

// PATCH /api/account/settings
app.patch("/api/account/settings", async (c) => {
  const session = await getSession(c.req.raw);
  if (!session) return c.json({ error: "Unauthorized" }, 401);

  let body: { galleryAnonymous?: boolean };
  try {
    body = await c.req.json();
  } catch {
    return c.json({ error: "Invalid JSON body" }, 400);
  }

  if (typeof body.galleryAnonymous !== "boolean") {
    return c.json({ error: "galleryAnonymous must be a boolean" }, 400);
  }

  const db = await getDb();
  await db`
    UPDATE "user" SET gallery_anonymous = ${body.galleryAnonymous} WHERE id = ${session.user.id}
  `;

  return c.json({ galleryAnonymous: body.galleryAnonymous });
});

// DELETE /api/sightings — bulk delete all user's sightings
app.delete("/api/sightings", async (c) => {
  const session = await getSession(c.req.raw);
  if (!session) return c.json({ error: "Unauthorized" }, 401);

  const db = await getDb();
  const rows = await db`
    DELETE FROM sighting WHERE user_id = ${session.user.id} RETURNING image_key
  `;

  // Delete S3 objects in parallel
  await Promise.all(
    rows
      .filter((r) => r.image_key)
      .map((r) => deleteS3Object(r.image_key as string)),
  );

  return c.json({ ok: true, deleted: rows.count });
});

app.delete("/api/sightings/:id", async (c) => {
  const session = await getSession(c.req.raw);
  if (!session) return c.json({ error: "Unauthorized" }, 401);

  const db = await getDb();
  const result = await db`
    DELETE FROM sighting
    WHERE id = ${c.req.param("id")} AND user_id = ${session.user.id}
    RETURNING image_key
  `;

  if (result.length === 0) return c.json({ error: "Not found" }, 404);

  const imageKey = result[0].image_key as string | null;
  if (imageKey) await deleteS3Object(imageKey);

  return c.json({ ok: true });
});

// POST /api/feedback — submit feedback
const FEEDBACK_CATEGORIES = new Set(["bug", "detection", "suggestion", "other"]);

app.post("/api/feedback", async (c) => {
  const session = await getSession(c.req.raw);
  if (!session) return c.json({ error: "Unauthorized" }, 401);

  let body: { category?: string; message?: string; pageUrl?: string; imageExt?: string };
  try {
    body = await c.req.json();
  } catch {
    return c.json({ error: "Invalid JSON body" }, 400);
  }

  const category = body.category?.trim();
  if (!category || !FEEDBACK_CATEGORIES.has(category)) {
    return c.json({ error: "category must be one of: bug, detection, suggestion, other" }, 400);
  }

  const message = body.message?.trim();
  if (!message || message.length > 2000) {
    return c.json({ error: "message is required and must be at most 2000 characters" }, 400);
  }

  const pageUrl = body.pageUrl?.trim()?.slice(0, 500) ?? null;

  // Optional attached image (e.g. the user's photo from a "wrong match" detect
  // report). Shares the same quota as sighting photos.
  let imageKey: string | null = null;
  if (body.imageExt !== undefined) {
    const rawExt = typeof body.imageExt === "string" ? body.imageExt.trim().toLowerCase() : "";
    if (!ALLOWED_EXTS.has(rawExt)) {
      return c.json(
        { error: "Invalid image extension. Allowed: jpg, jpeg, png, webp" },
        400,
      );
    }
    // Under images/ so it's covered by the lambda's existing S3 grants
    // (bucket.grantPut/Read/Delete on "images/*" in backend-stack.ts).
    imageKey = `images/feedback/${session.user.id}/${randomUUID()}.${rawExt}`;
  }

  const db = await getDb();
  const id = randomUUID();
  const result = await db.begin(async (transaction) => {
    const tx = transactionQuery(transaction);
    const slot = await issuePhoto(tx, session.user.id, imageKey, id, "feedback");
    if (slot.reason) return slot;
    await tx`
      INSERT INTO feedback (id, user_id, category, message, page_url, image_key)
      VALUES (${id}, ${session.user.id}, ${category}, ${message}, ${pageUrl}, NULL)
    `;
    return slot;
  });
  if (result.reason) return uploadDenied(c, result.reason);
  const { uploadUrl } = result;
  return c.json({ id, uploadUrl }, 201);
});

// =========================================================
// === ADMIN ENDPOINTS ===
// =========================================================

app.get("/api/usage", async (c) => {
  const session = await getSession(c.req.raw);
  if (!session) return c.json({ error: "Unauthorized" }, 401);
  c.header("Cache-Control", "private, no-store");
  return c.json(await usage(await getDb(), session.user.id));
});

app.get("/api/admin/usage", async (c) => {
  if (!await requireAdmin(c.req.raw)) return c.json({ error: "Forbidden" }, 403);
  c.header("Cache-Control", "private, no-store");
  const [stats, budget] = await Promise.all([usage(await getDb(), null), monthlyBudget()]);
  return c.json({ ...stats, budget });
});

app.post("/api/admin/services", async (c) => {
  const session = await requireAdmin(c.req.raw);
  if (!session || !c.req.header("Origin") ||
      !process.env.FRONTEND_ORIGIN?.split(",").includes(c.req.header("Origin")!) ||
      c.req.header("X-Requested-With") !== "BirdDex") {
    return c.json({ error: "Forbidden" }, 403);
  }
  const body = await c.req.json().catch(() => null);
  if ((body?.service !== "detection" && body?.service !== "uploads") ||
      typeof body.paused !== "boolean") {
    return c.json({ error: "Invalid service or state" }, 400);
  }
  const db = await getDb();
  const column = db(body.service === "uploads" ? "uploads_paused" : "detection_paused");
  const rows = await db`UPDATE service_controls SET ${column} = ${body.paused} WHERE singleton RETURNING singleton`;
  if (!rows.length) return c.json({ error: "Controls unavailable" }, 503);
  console.info("[ADMIN] Service state", session.user.id, body.service, body.paused);
  return c.json({ ok: true });
});

// GET /api/admin/stats
app.get("/api/admin/stats", async (c) => {
  const session = await requireAdmin(c.req.raw);
  if (!session) return c.json({ error: "Forbidden" }, 403);

  const db = await getDb();
  const [users, birds, sightings, feedback] = await Promise.all([
    db`SELECT COUNT(*)::int AS count FROM "user"`,
    db`SELECT COUNT(*)::int AS count FROM bird`,
    db`SELECT COUNT(*)::int AS count FROM sighting`,
    db`SELECT COUNT(*)::int AS count FROM feedback WHERE status = 'open'`,
  ]);

  return c.json({
    users: users[0].count,
    birds: birds[0].count,
    sightings: sightings[0].count,
    feedback: feedback[0].count,
  });
});

// GET /api/admin/birds
app.get("/api/admin/birds", async (c) => {
  const session = await requireAdmin(c.req.raw);
  if (!session) return c.json({ error: "Forbidden" }, 403);

  const db = await getDb();
  const q = c.req.query("q")?.trim() ?? "";
  const limit = Math.min(parseInt(c.req.query("limit") ?? "50", 10), 200);
  const offset = Math.min(parseInt(c.req.query("offset") ?? "0", 10), MAX_OFFSET);

  let rows;
  if (q) {
    const pattern = `%${q}%`;
    rows = await db`
      SELECT id, name, scientific_name, slug FROM bird
      WHERE name ILIKE ${pattern} OR scientific_name ILIKE ${pattern} OR slug ILIKE ${pattern}
      ORDER BY name
      LIMIT ${limit} OFFSET ${offset}
    `;
  } else {
    rows = await db`
      SELECT id, name, scientific_name, slug FROM bird
      ORDER BY name
      LIMIT ${limit} OFFSET ${offset}
    `;
  }

  return c.json(rows);
});

// Bird create/update is intentionally not exposed: birds are seeded via
// schema.sql, and rows created here would lack the Pokédex stat columns.

// DELETE /api/admin/birds/:id
app.delete("/api/admin/birds/:id", async (c) => {
  const session = await requireAdmin(c.req.raw);
  if (!session) return c.json({ error: "Forbidden" }, 403);

  const birdId = parseInt(c.req.param("id"), 10);
  if (isNaN(birdId)) return c.json({ error: "Invalid bird ID" }, 400);

  const db = await getDb();

  // Check for sightings referencing this bird
  const sightings =
    await db`SELECT COUNT(*)::int AS count FROM sighting WHERE bird_id = ${birdId}`;
  if (sightings[0].count > 0) {
    return c.json(
      {
        error: `Cannot delete: ${sightings[0].count} sighting(s) reference this bird`,
      },
      409,
    );
  }

  const result =
    await db`DELETE FROM bird WHERE id = ${birdId} RETURNING id`;
  if (result.length === 0) return c.json({ error: "Bird not found" }, 404);

  console.log(
    `[ADMIN] Bird deleted by ${session.user.id}: id=${birdId}`,
  );
  return c.json({ ok: true });
});

// GET /api/admin/sightings
app.get("/api/admin/sightings", async (c) => {
  const session = await requireAdmin(c.req.raw);
  if (!session) return c.json({ error: "Forbidden" }, 403);

  const db = await getDb();
  const userId = c.req.query("userId")?.trim();
  const birdId = c.req.query("birdId")?.trim();
  const limit = Math.min(parseInt(c.req.query("limit") ?? "50", 10), 200);
  const offset = Math.min(parseInt(c.req.query("offset") ?? "0", 10), MAX_OFFSET);

  if (userId && !UUID_RE.test(userId)) {
    return c.json({ error: "Invalid userId format" }, 400);
  }

  const parsedBirdId = birdId ? parseInt(birdId, 10) : null;
  if (birdId && isNaN(parsedBirdId!)) {
    return c.json({ error: "Invalid birdId format" }, 400);
  }

  const conditions = [];
  if (userId) conditions.push(db`s.user_id = ${userId}`);
  if (parsedBirdId) conditions.push(db`s.bird_id = ${parsedBirdId}`);

  const where =
    conditions.length === 0
      ? db``
      : conditions.length === 1
        ? db`WHERE ${conditions[0]}`
        : db`WHERE ${conditions[0]} AND ${conditions[1]}`;

  const rows = await db`
    SELECT s.id, s.user_id, u.name AS user_name, u.email AS user_email,
           s.bird_id, b.name AS bird_name, s.image_key, s.detected_at, s.notes, s.created_at
    FROM sighting s
    JOIN "user" u ON u.id = s.user_id
    JOIN bird b ON b.id = s.bird_id
    ${where}
    ORDER BY s.created_at DESC
    LIMIT ${limit} OFFSET ${offset}
  `;
  return c.json(rows);
});

// DELETE /api/admin/sightings/:id
app.delete("/api/admin/sightings/:id", async (c) => {
  const session = await requireAdmin(c.req.raw);
  if (!session) return c.json({ error: "Forbidden" }, 403);

  const db = await getDb();
  const result = await db`
    DELETE FROM sighting WHERE id = ${c.req.param("id")} RETURNING image_key
  `;

  if (result.length === 0) return c.json({ error: "Not found" }, 404);

  const imageKey = result[0].image_key as string | null;
  if (imageKey) await deleteS3Object(imageKey);

  console.log(
    `[ADMIN] Sighting deleted by ${session.user.id}: id=${c.req.param("id")}`,
  );
  return c.json({ ok: true });
});

// GET /api/admin/feedback
const FEEDBACK_STATUSES = new Set(["open", "reviewed", "closed"]);

app.get("/api/admin/feedback", async (c) => {
  const session = await requireAdmin(c.req.raw);
  if (!session) return c.json({ error: "Forbidden" }, 403);

  const db = await getDb();
  const status = c.req.query("status")?.trim();
  const limit = Math.min(parseInt(c.req.query("limit") ?? "50", 10), 100);
  const offset = Math.min(parseInt(c.req.query("offset") ?? "0", 10), MAX_OFFSET);

  const where = status && FEEDBACK_STATUSES.has(status)
    ? db`WHERE f.status = ${status}`
    : db``;

  const [rows, totalResult] = await Promise.all([
    db`
      SELECT f.id, f.user_id, u.name AS user_name, u.email AS user_email,
             f.category, f.message, f.page_url, f.status, f.admin_notes,
             f.image_key, f.created_at
      FROM feedback f
      JOIN "user" u ON u.id = f.user_id
      ${where}
      ORDER BY f.created_at DESC
      LIMIT ${limit} OFFSET ${offset}
    `,
    db`
      SELECT COUNT(*)::int AS count FROM feedback f ${where}
    `,
  ]);

  // Attach a presigned GET URL for any report with an image, so admins can view
  // the uploaded photo inline (mirrors the sighting image flow).
  const feedback = await Promise.all(
    rows.map(async (row) => {
      let image_url: string | null = null;
      if (row.image_key) {
        image_url = await getSignedUrl(
          s3,
          new GetObjectCommand({
            Bucket: process.env.BUCKET_NAME!,
            Key: row.image_key as string,
          }),
          { expiresIn: 3600 },
        );
      }
      return { ...row, image_url };
    }),
  );

  return c.json({ feedback, total: totalResult[0].count });
});

// PATCH /api/admin/feedback/:id
app.patch("/api/admin/feedback/:id", async (c) => {
  const session = await requireAdmin(c.req.raw);
  if (!session) return c.json({ error: "Forbidden" }, 403);

  let body: { status?: string; adminNotes?: string };
  try {
    body = await c.req.json();
  } catch {
    return c.json({ error: "Invalid JSON body" }, 400);
  }

  const status = body.status?.trim();
  if (status && !FEEDBACK_STATUSES.has(status)) {
    return c.json({ error: "status must be one of: open, reviewed, closed" }, 400);
  }

  const adminNotes = body.adminNotes !== undefined ? body.adminNotes.trim().slice(0, 2000) : undefined;

  if (!status && adminNotes === undefined) {
    return c.json({ error: "At least one of status or adminNotes is required" }, 400);
  }

  const db = await getDb();
  const result = await db`
    UPDATE feedback SET
      status = COALESCE(${status ?? null}, status),
      admin_notes = COALESCE(${adminNotes ?? null}, admin_notes)
    WHERE id = ${c.req.param("id")}
    RETURNING id, status, admin_notes
  `;

  if (result.length === 0) return c.json({ error: "Not found" }, 404);

  console.log(`[ADMIN] Feedback updated by ${session.user.id}: id=${c.req.param("id")}`);
  return c.json(result[0]);
});

// DELETE /api/admin/feedback/:id
app.delete("/api/admin/feedback/:id", async (c) => {
  const session = await requireAdmin(c.req.raw);
  if (!session) return c.json({ error: "Forbidden" }, 403);

  const db = await getDb();
  const result = await db`
    DELETE FROM feedback WHERE id = ${c.req.param("id")} RETURNING image_key
  `;

  if (result.length === 0) return c.json({ error: "Not found" }, 404);

  const imageKey = result[0].image_key as string | null;
  if (imageKey) await deleteS3Object(imageKey);

  console.log(`[ADMIN] Feedback deleted by ${session.user.id}: id=${c.req.param("id")}`);
  return c.json({ ok: true });
});

export const handler = handle(app);
