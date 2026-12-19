/**
 * Detect Lambda — ONNX bird detection inference pipeline.
 *
 * Accepts an image (base64 or S3 key), runs it through a YOLOv8 detection model,
 * and returns top-N predictions with confidence scores.
 *
 * Runs on x86_64 because onnxruntime-node only publishes x86 native binaries.
 * Uses a Docker container image because the ONNX model + onnxruntime exceeds the 250MB zip limit.
 */
import { S3Client, GetObjectCommand } from "@aws-sdk/client-s3";
import { InferenceSession, Tensor } from "onnxruntime-node";
import sharp from "sharp";
import { createWriteStream, existsSync, readFileSync } from "fs";
import { pipeline } from "stream/promises";
import { Readable } from "stream";
import { getDb } from "../lib/db.js";
import type {
  APIGatewayProxyEventV2,
  APIGatewayProxyResultV2,
} from "aws-lambda";

const s3 = new S3Client({});

const jsonResponse = (statusCode: number, body: unknown) => ({
  statusCode,
  headers: { "Content-Type": "application/json" },
  body: JSON.stringify(body),
});

const MODEL_TMP = "/tmp/model.onnx";
const CLASSES_TMP = "/tmp/classes.txt";
const MODEL_S3_KEY = process.env.MODEL_S3_KEY ?? "models/model.onnx";
const CLASSES_S3_KEY = process.env.CLASSES_S3_KEY ?? "models/classes.txt";

// Cap at 36 — matches the number of bird species in the database
const MAX_TOP_N = 36;

// Module-scope singletons: cached across warm Lambda invocations to avoid
// re-downloading the model from S3 and re-creating the ONNX session on every request.
let session: InferenceSession | null = null;
let classes: string[] | null = null;

async function downloadFromS3(key: string, dest: string): Promise<void> {
  const res = await s3.send(
    new GetObjectCommand({ Bucket: process.env.BUCKET_NAME!, Key: key }),
  );
  const body = res.Body as Readable;
  await pipeline(body, createWriteStream(dest));
}

async function getInferenceSession(): Promise<{
  session: InferenceSession;
  classes: string[];
}> {
  if (session && classes) return { session, classes };

  if (!existsSync(MODEL_TMP)) {
    console.log("Downloading model from S3...");
    await downloadFromS3(MODEL_S3_KEY, MODEL_TMP);
  }
  if (!existsSync(CLASSES_TMP)) {
    await downloadFromS3(CLASSES_S3_KEY, CLASSES_TMP);
  }

  session = await InferenceSession.create(MODEL_TMP);
  classes = readFileSync(CLASSES_TMP, "utf-8")
    .split("\n")
    .map((l) => l.trim())
    .filter(Boolean);

  return { session, classes };
}

async function sessionUserId(
  event: APIGatewayProxyEventV2,
): Promise<string | undefined> {
  const cookie = event.cookies?.join("; ") ?? event.headers["cookie"] ?? "";
  const authHeader = event.headers["authorization"] ?? "";
  const tokenMatch =
    cookie.match(/(?:__Secure-)?better-auth\.session_token=([^;]+)/) ??
    authHeader.match(/^Bearer (.+)$/);
  if (!tokenMatch) return undefined;
  const token = decodeURIComponent(tokenMatch[1]).split(".")[0];
  const db = await getDb(2);
  const rows = await db`
    SELECT "userId" FROM session WHERE token = ${token} AND "expiresAt" > NOW() LIMIT 1
  `;
  return rows[0]?.userId;
}

// Letterbox-resize to 640x640 (YOLOv8 input size), padded with gray (114,114,114) to
// preserve aspect ratio. Converts HWC uint8 RGB -> CHW float32 [0,1] tensor layout.
async function preprocessImage(imageData: Buffer): Promise<Float32Array> {
  const size = 640;
  const { data } = await sharp(imageData)
    .resize(size, size, { fit: "contain", background: { r: 114, g: 114, b: 114 } })
    .removeAlpha()
    .raw()
    .toBuffer({ resolveWithObject: true });

  const tensor = new Float32Array(3 * size * size);
  const stride = size * size;
  for (let i = 0; i < stride; i++) {
    tensor[i]              = data[i * 3]     / 255;
    tensor[stride + i]     = data[i * 3 + 1] / 255;
    tensor[stride * 2 + i] = data[i * 3 + 2] / 255;
  }
  return tensor;
}

// Parse YOLO output [1, 40, 8400]: 4 bbox coords + numClasses confidence scores per anchor.
// Keeps only the highest confidence per class (deduplication), then returns topN results.
function parseDetections(
  raw: Float32Array,
  classLabels: string[],
  confThreshold: number,
  topN: number,
): { label: string; confidence: number }[] {
  const numDet = 8400;
  const numCls = classLabels.length;
  const best = new Map<string, number>();

  for (let d = 0; d < numDet; d++) {
    let maxScore = 0;
    let maxCls = 0;
    for (let c = 0; c < numCls; c++) {
      const score = raw[(4 + c) * numDet + d];
      if (score > maxScore) { maxScore = score; maxCls = c; }
    }
    if (maxScore < confThreshold) continue;
    const label = classLabels[maxCls] ?? `class_${maxCls}`;
    if ((best.get(label) ?? 0) < maxScore) best.set(label, maxScore);
  }

  return [...best.entries()]
    .sort((a, b) => b[1] - a[1])
    .slice(0, topN)
    .map(([label, confidence]) => ({
      label,
      confidence: Math.round(confidence * 10000) / 100,
    }));
}

export async function handler(
  event: APIGatewayProxyEventV2,
): Promise<APIGatewayProxyResultV2> {
  try {
    const userId = await sessionUserId(event);
    if (!userId) {
      return jsonResponse(401, { error: "Unauthorized" });
    }

    let body: { imageBase64?: string; imageKey?: string; topN?: number };
    try {
      body = event.body
        ? JSON.parse(
            event.isBase64Encoded
              ? Buffer.from(event.body, "base64").toString()
              : event.body,
          )
        : {};
    } catch {
      return jsonResponse(400, { error: "Invalid JSON body" });
    }

    if (!body || typeof body !== "object" ||
        (body.imageBase64 !== undefined && typeof body.imageBase64 !== "string") ||
        (body.imageKey !== undefined && typeof body.imageKey !== "string")) {
      return jsonResponse(400, { error: "Invalid image request" });
    }
    const { imageBase64, imageKey } = body;
    const topN = Math.min(Math.max(body.topN ?? 3, 1), MAX_TOP_N);

    if (!imageBase64 && !imageKey) {
      return jsonResponse(400, { error: "imageBase64 or imageKey required" });
    }

    // Validate imageKey format: only allow paths under images/{userId}/{filename}.{ext}
    // to prevent path traversal attacks (e.g., accessing models/ or other S3 prefixes)
    if (imageKey && !/^images\/[a-zA-Z0-9_-]+\/[a-zA-Z0-9_-]+\.\w+$/.test(imageKey)) {
      return jsonResponse(400, { error: "Invalid imageKey format" });
    }

    // Count admitted attempts, including failed inference. Never run unmetered.
    const db = await getDb(2);
    const [quota] = await db`
      SELECT * FROM reserve_detection(
        ${userId}, ${Number(process.env.DETECT_PER_MINUTE)},
        ${Number(process.env.DETECT_PER_DAY)}, ${Number(process.env.DETECT_GLOBAL_PER_DAY)}
      )
    `;
    if (quota.reason) {
      const response = jsonResponse(429, {
        error: "Detection limit reached. Please try again later.",
        reason: quota.reason,
        retryAfter: quota.retry_after,
      });
      return {
        ...response,
        headers: { ...response.headers, "Retry-After": String(quota.retry_after) },
      };
    }

    let imageBuffer: Buffer;
    if (imageBase64) {
      imageBuffer = Buffer.from(imageBase64, "base64");
    } else {
      const res = await s3.send(
        new GetObjectCommand({
          Bucket: process.env.BUCKET_NAME!,
          Key: imageKey!,
        }),
      );
      const chunks: Uint8Array[] = [];
      for await (const chunk of res.Body as AsyncIterable<Uint8Array>) {
        chunks.push(chunk);
      }
      imageBuffer = Buffer.concat(chunks);
    }

    const { session: onnxSession, classes: classLabels } =
      await getInferenceSession();

    const inputData = await preprocessImage(imageBuffer);
    const inputTensor = new Tensor("float32", inputData, [1, 3, 640, 640]);
    const feeds: Record<string, Tensor> = { [onnxSession.inputNames[0]]: inputTensor };

    const results = await onnxSession.run(feeds);
    const raw = results[onnxSession.outputNames[0]].data as Float32Array;
    const topPredictions = parseDetections(raw, classLabels, 0.25, topN);

    // Fetch all predicted birds (with Pokédex stats) in one query so the
    // frontend can swap the matched bird instantly without extra requests.
    type BirdRow = {
      id: number;
      name: string;
      scientific_name: string;
      slug: string;
      wingspan: string | null;
      length: string | null;
      weight: string | null;
      conservation_status: string | null;
      habitat: string | null;
      diet: string | null;
      call_description: string | null;
      fun_fact: string | null;
      rarity: string | null;
      appearance: string | null;
    };
    const slugs = topPredictions.map((p) => p.label);
    let bird: BirdRow | null = null;
    const birds: Record<string, BirdRow> = {};
    if (slugs.length > 0) {
      const rows = await db<BirdRow[]>`
        SELECT id, name, scientific_name, slug, wingspan, length, weight,
               conservation_status, habitat, diet, call_description, fun_fact,
               rarity, appearance
        FROM bird WHERE slug = ANY(${slugs})
      `;
      for (const row of rows) birds[row.slug] = row;
      bird = birds[slugs[0]] ?? null;
    }

    return jsonResponse(200, { predictions: topPredictions, bird, birds });
  } catch (err) {
    console.error("Detect error:", err);
    return jsonResponse(500, { error: "Internal server error" });
  }
}
