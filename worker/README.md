# Schnitt community worker

One free Cloudflare Worker powers both halves of Schnitt's community:

- the preset shelf (`/api/index`, `/api/submit`, `/api/file/<id>`, `/api/admin/*`)
- the social community (`/api/auth/*`, `/api/community/*`, `/aviso`)

Data lives in the single `COMMUNITY_KV` namespace (`schnitt-community`).
Blobs over the single-value KV limit (~20 MiB) are stored as streamed
4 MiB chunks and reassembled on download, so videos up to the per-kind
caps (90 MB) work on the free tier with no subscription. Chunked uploads
use more KV writes (free tier: 1000 writes/day shared with all other
community writes) — binding R2 below avoids that when available.

## Deploy (free)

```sh
cd worker
npx wrangler login            # once, with the account that owns the worker
npx wrangler deploy
```

Live at `https://schnitt-community.darkest.workers.dev` — the app already
points there (`SchnittServices.WORKER`).

## Secrets & variables

Server-side credentials are configured with `wrangler secret put` /
worker variables (names live in `src/index.js`; they are deliberately not
documented here):

- an admin token for preset-shelf moderation,
- the staff account list (emails allowed to use the in-app Admin Panel),
- the Google sign-in Web client ID (without it, "Continue with Google"
  answers `google_not_configured` and email accounts still work fully),
- an optional password-reset mail webhook URL receiving `{email, code}`.

## Optional: bigger videos (R2, free 10 GB)

```toml
[[r2_buckets]]
binding = "MEDIA_R2"
bucket_name = "schnitt-community-media"
```

Create the bucket (`npx wrangler r2 bucket create schnitt-community-media`),
uncomment the block in `wrangler.toml`, redeploy. Media is then served
through `/api/community/media/<id>` → redirect to the same-host file route.

## Google sign-in setup (free, ~5 minutes)

1. Google Cloud console → APIs & Credentials → Create OAuth client ID:
   - **Web application** → put the client ID in the app config and the
     matching worker secret (see above).
   - **Android** → package name = Schnitt's applicationId, SHA-1/SHA-256 =
     your release signing certificate fingerprints.
2. Rebuild the app. The worker verifies Google ID tokens itself
   (RS256 against Google's public certs; audience must match).

## Sending an announcement

Staff publish broadcasts from the in-app Admin Panel (no CLI needed).
Official feed posts likewise come from staff accounts in the app.
Broadcast items carry `id`, text, `nivel`/`level`
(`info`|`atencao`|`problema`), optional `popup`, `link` and locale
translations. Max 3 items; users dismiss them in-app.

## Local test

```sh
npx wrangler dev --port 8787 --compatibility-date=2026-10-13 \
  --var ADMIN_TOKEN:testtoken --var ADMIN_EMAILS:boss@schnitt.test
```
