# BirdDex Deployment Runbook

Concrete, copy-paste steps to deploy the whole app. All values below are the real
production values for this project.

## Environment / IDs

| Thing | Value |
|-------|-------|
| AWS account | `159987617860` |
| Region | `ap-southeast-2` |
| CloudFormation stack | `BackendStack` |
| Frontend S3 bucket | `backendstack-frontendbucketefe2e19c-vdgdgv7nhjjb` |
| Images S3 bucket | `backendstack-birddexbucketf7c906bd-0uedspheratt` |
| CloudFront distribution ID | `E2EZ5RFQJAH3C0` |
| CloudFront URL | https://dmelw6vnulrpb.cloudfront.net (custom domain: https://birddex.fun) |
| API Gateway | https://tjcctm87rf.execute-api.ap-southeast-2.amazonaws.com |
| Neon project / db | `long-leaf-02679026` / `neondb` |

> Bucket names and IDs come from the stack outputs. If the stack is ever recreated,
> refresh them with:
> ```bash
> aws cloudformation describe-stacks --stack-name BackendStack --region ap-southeast-2 \
>   --query "Stacks[0].Outputs" --output table
> ```

---

## 1. Database schema (only when `schema.sql` changed)

The schema is applied manually (there is no migration lambda). It is idempotent, so
re-running is safe. Apply via the Neon MCP `run_sql` or psql. Example (the "wrong match"
feature added this column):

```sql
ALTER TABLE feedback ADD COLUMN IF NOT EXISTS image_key TEXT;
```

Apply the relevant statements from `backend/lambda/migrate/schema.sql`.

---

## 2. Backend deploy (lambdas / API / infra)

### Detection cost controls

Before deploying the quota-aware Lambda for the first time, run the block between
`-- BEGIN detection quotas` and `-- END detection quotas` in
`backend/lambda/migrate/schema.sql` on Neon in a transaction. It is safe to rerun.
Check that `SELECT count(*) FROM detection_total` returns 1. The Lambda fails
closed if the database cannot reserve an attempt. Roll back the Lambda first
if necessary and leave the additive tables in place.

CloudFormation parameters are set with `--parameters NAME=VALUE` on CDK deploy.
Keep previous parameter values on updates. Set `BudgetEmail` to an address
on first deploy to enable the optional account-wide AWS budget. Leaving it
empty disables this stack's budget. Keep addresses out of source control.

| Parameter | Default | Meaning |
|---|---:|---|
| MonthlyBudgetUsd | 20 | Alert on actual spend above 50%, 75%, 90%, 100% and forecast above 100% |
| DetectPerMinute | 5 | Attempts per account per UTC clock minute |
| DetectPerDay | 30 | Attempts per account per UTC day |
| DetectGlobalPerDay | 1000 | Attempts across all users per UTC day |

AWS alerts can lag spend and do not stop charges. The detection route has a
5 request/s target with a burst of 5. Leave Lambda reservations off in Sydney
while regional concurrency is 10. Only use `-c reserveDetection=true` with at
least 105 available unreserved slots to reserve 5.

Authenticated attempts count after basic validation, even if the image fetch
or inference fails. Quota rejections consume no additional attempts and return
HTTP 429 with `Retry-After` in seconds and JSON `reason` and `retryAfter`.
Gateway throttles can also return 429 without that metadata. Counters roll
over in place on the next admitted request. No cleanup job is needed.

### Photo quotas and emergency controls

Admins can use **Admin Dashboard → Usage & costs** to refresh daily totals
and pause or resume either service after confirmation. AWS spend covers the
whole account and can lag. The API role can read only this stack's budget.
If the budget is disabled or its read fails, the dashboard still shows usage
and controls. The CLI below also works if the dashboard is unavailable.

Run these commands from `backend/` with the production AWS CLI login. The
operator needs permission to read the API Lambda configuration and its
application secret. The commands update Neon directly without a redeploy.

```sh
node scripts/services.cjs status
node scripts/services.cjs pause uploads
node scripts/services.cjs resume uploads
node scripts/services.cjs pause detection
node scripts/services.cjs resume detection
```

Each switch affects only the named service. Check the printed state after
every change. Detection returns 429 with reason `paused` and a 60-second
retry hint before reserving a quota slot. Photo creation requests with
attachments and outstanding PUT tickets return 503 during an upload pause.
Requests already admitted can finish. Text-only records, browsing, and
deletions remain available. A pause does not reset daily counts.

For first deployment or a database restore, run **both** marked quota
blocks in `backend/lambda/migrate/schema.sql` in one transaction. Run
`node scripts/backfill-photos.cjs` before rollout and again after any old
five-minute S3 upload links expire. The script needs S3 ListBucket access
and reads sizes of current objects linked to sightings and feedback. It
does not download photos. Reruns skip existing keys.

Both clients PUT a photo to the single-use URL in the create response.
Treat that ticket as a credential. It expires after five minutes. The API
accepts up to 4 MiB of binary data to allow for base64 expansion within
Lambda's request limit. It checks the file signature against the extension.
Failed or abandoned uploads leave the record without an attached photo.

| Shared sighting and feedback limits | Allowance |
|---|---:|
| Tickets per user per UTC day | 50 |
| Active photo storage per user | 500 MiB |
| Tickets across BirdDex per UTC day | 2,000 |
| New bytes across BirdDex per UTC day | 2 GiB |

The ticket issue date determines the UTC day charged. Each ticket reserves
4 MiB, so a new ticket needs that much headroom. Successful uploads replace
the reservation with actual bytes. Unused reservations expire after six
minutes including a one-minute grace period. Deleting a photo releases active
storage after S3 confirms deletion. Daily charges remain. Noncurrent S3
versions, unattached objects and other AWS costs are outside these quotas.

### Deployment checks

Review `cdk diff --no-change-set` before deploying. The deployed CloudFront
distribution uses a viewer function and default root object that differ from
the local SPA error responses. Preserve existing routing during unrelated updates.

**Preconditions:** Docker Desktop must be running (the DetectLambda is an x86_64
container image that gets built and pushed to ECR on every deploy).

```bash
cd backend
CDK_DEFAULT_ACCOUNT=159987617860 CDK_DEFAULT_REGION=ap-southeast-2 \
  npx cdk deploy --require-approval never
```

Optional sanity checks before deploying:
```bash
cd backend && npm run build && npm test   # tsc + 20 CDK assertion tests
CDK_DEFAULT_ACCOUNT=159987617860 CDK_DEFAULT_REGION=ap-southeast-2 npx cdk diff
```

### Known failure: ECR `broken pipe` on the Detect image push
The Docker image push to ECR sometimes dies mid-upload with
`write: broken pipe` / `Failed to publish asset DetectLambda/AssetImage`. This is a
transient network error, and it aborts the **entire** deploy (so the API lambda change
won't land either). **Just re-run the same `cdk deploy` command** — the image is already
built locally, so the retry resumes the push. Repeat until it completes.

> Note: `cdk deploy` rebuilds the Detect container image even when only `api/index.ts`
> changed, because the image hash is not perfectly reproducible. The rebuilt image is
> functionally identical (the ONNX model lives in S3, not in the image).

---

## 3. Frontend deploy (static site → S3 → CloudFront)

```bash
cd frontend
VITE_DEV_BYPASS_AUTH=false VITE_ENABLE_GOOGLE_AUTH=true VITE_API_URL=https://birddex.fun npm run build
aws s3 sync dist/ s3://backendstack-frontendbucketefe2e19c-vdgdgv7nhjjb --delete
aws cloudfront create-invalidation --distribution-id E2EZ5RFQJAH3C0 --paths "/*"
```

The invalidation takes a minute or two to propagate. After it completes, hard-refresh
https://birddex.fun (or the CloudFront URL) to see the new build.

`frontend/public/.well-known/assetlinks.json` ships with every build. It lets the Android
app open the verify-email and reset-password links from BirdDex emails (App Links), so it
must stay at https://birddex.fun/.well-known/assetlinks.json. To publish only that file:

```bash
aws s3 cp frontend/public/.well-known/assetlinks.json \
  s3://backendstack-frontendbucketefe2e19c-vdgdgv7nhjjb/.well-known/assetlinks.json \
  --content-type application/json
aws cloudfront create-invalidation --distribution-id E2EZ5RFQJAH3C0 --paths "/.well-known/*"
```

When an app ID or signing key changes (a release key, Play App Signing), add its SHA-256
fingerprint there and publish again.

---

## 4. Order of operations

For a change that touches DB + backend + frontend (like the "wrong match" report feature):

1. Apply schema changes (step 1).
2. Deploy backend (step 2) — retry on `broken pipe`.
3. Deploy frontend (step 3).

Frontend degrades gracefully if deployed before the backend (e.g. an image just won't
upload), but deploying backend first avoids any window of mismatch.

---

## 5. Local testing (no local backend)

There is no local backend — the Vue dev server talks to the **deployed** API.

```bash
cd frontend && npm run dev   # http://localhost:5173
```

- `.env` sets `VITE_API_URL=https://birddex.fun`, so the dev app calls the production API
  directly. To point dev at the raw API Gateway instead, blank `VITE_API_URL` (requests
  become relative `/api/*` and are proxied to `VITE_API_PROXY_TARGET`).
- Auth is real and server-side: you must be logged in for `POST /api/feedback` (401
  otherwise), and your user needs `role='admin'` to load the admin Feedback tab (403
  otherwise). Grant admin with:
  ```sql
  UPDATE "user" SET role = 'admin' WHERE email = '<your-email>';
  ```
