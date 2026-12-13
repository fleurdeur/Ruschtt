# Schnitt TikTok pipeline profile worker

Standalone Cloudflare Worker (separate from the Community worker) that keeps
the TikTok upload optimizer current as TikTok's constantly-changing
compression pipeline evolves.

## How it works

1. The app reads back what TikTok actually served after an upload (or via
   Check-a-video): lane (`original` vs `ladder`), gear, codec, dimensions,
   fps, **actual** bitrate derived from DataSize, duration, container traits
   (ftyp, moov position, fragmented, encoder tag), hash verification.
2. The app POSTs that anonymized readback to `/report` (no URLs, accounts,
   tokens, or device IDs — whitelisted fields only).
3. The worker aggregates the last 300 reports into a consensus profile:
   most-common Lavf encoder tag / ftyp brands, majority moov-first, top
   ladder rung, median ladder audio bitrate, original-lane sample count.
4. The app fetches `/profile` in the background and applies it in the
   optimizer (muxer encoder tag, ftyp major/compat brands), so when TikTok
   patches a lane, fresh reports shift the consensus for every install —
   no app update required. A built-in seed profile (measured from real
   delivered files) is served until real reports accumulate.
5. Emergency override: `POST /admin/profile` with header `x-admin-token`
   (secret `ADMIN_TOKEN`) forces profile fields instantly.

## Deploy

```bash
npx wrangler kv namespace create TIKTOK_KV   # paste the id into wrangler.toml
npx wrangler secret put ADMIN_TOKEN          # optional, enables admin override
npx wrangler deploy
```

Then set `TIKTOK_PROFILE_BASE` in
`shared/kotlin/app/absentmotion/ui/home/TikTokUploadScreen.kt` to the
printed `https://schnitt-tiktok-profile.<subdomain>.workers.dev` URL.
