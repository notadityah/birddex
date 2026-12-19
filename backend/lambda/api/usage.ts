import { BudgetsClient, DescribeBudgetCommand } from "@aws-sdk/client-budgets";
import type { Sql } from "postgres";
import { MAX_PHOTO_BYTES } from "./uploads.js";

const budgets = new BudgetsClient({ region: "us-east-1", maxAttempts: 1 });

export async function monthlyBudget() {
  if (!process.env.BUDGET_NAME) return null;
  try {
    const { Budget } = await budgets.send(new DescribeBudgetCommand({
      AccountId: process.env.BUDGET_ACCOUNT,
      BudgetName: process.env.BUDGET_NAME,
    }), { abortSignal: AbortSignal.timeout(2500) });
    const used = Number(Budget?.CalculatedSpend?.ActualSpend?.Amount);
    const limit = Number(Budget?.BudgetLimit?.Amount);
    return Number.isFinite(used) && limit > 0 ? { used, limit } : null;
  } catch {
    console.warn("AWS budget data unavailable");
    return null;
  }
}

// Match reserve_photo's UTC issue date, reservation grace and deletion rules.
// Only admin callers may omit the user ID.
export async function usage(db: Sql, userId: string | null) {
  const global = userId === null;
  const [row] = await db`
    WITH clock AS (
      SELECT date_trunc('day', now(), 'UTC') AS today
    ), photos AS (
      SELECT count(*) FILTER (WHERE issued_at >= today)::int AS uploads,
        coalesce(sum(coalesce(bytes, ${MAX_PHOTO_BYTES}::bigint)) FILTER (
          WHERE (bytes IS NOT NULL OR issued_at >= now() - interval '6 minutes')
            AND CASE WHEN ${global} THEN issued_at >= today ELSE NOT removed END
        ), 0) AS volume
      FROM photo_usage CROSS JOIN clock
      WHERE ${global ? db`issued_at >= today` : db`user_id = ${userId}`}
    )
    SELECT detection_paused, uploads_paused, uploads, volume,
      today + interval '24 hours' AS reset,
      coalesce(${global
        ? db`(SELECT day_count FROM detection_total WHERE singleton AND day_start = today)`
        : db`(SELECT day_count FROM detection_usage WHERE user_id = ${userId} AND day_start = today)`}, 0) AS detections
    FROM service_controls CROSS JOIN photos CROSS JOIN clock WHERE singleton
  `;
  return {
    detections: { used: row.detections, limit: Number(global ? process.env.DETECT_GLOBAL_PER_DAY : process.env.DETECT_PER_DAY) },
    uploads: { used: row.uploads, limit: global ? 2000 : 50 },
    bytes: { used: Number(row.volume), limit: global ? 2147483648 : 524288000 },
    detectionPaused: row.detection_paused,
    uploadsPaused: row.uploads_paused,
    resetsAt: row.reset,
  };
}
