// Schnitt TikTok pipeline profile worker (standalone, separate from the
// Community worker so profile traffic never touches community storage).
//
// TikTok constantly changes its encode ladder and container traits. Instead
// of hard-coding one vintage of traits into the app, clients report
// anonymized readbacks of what TikTok actually served (lane, gear, codec,
// actual bitrate from DataSize, container traits, encoder tag), this worker
// aggregates a consensus profile, and the app's optimizer applies it
// (muxer encoder tag, ftyp brands, ladder info). When TikTok patches a
// lane, fresh reports shift the consensus automatically — no app release
// needed. An admin override endpoint can also force a profile instantly.
//
// Endpoints:
//   GET  /health          -> { ok, samples }
//   GET  /profile         -> aggregated profile JSON (cached 5 min)
//   POST /report          -> submit one anonymized readback (JSON, <=8 KB)
//   POST /admin/profile   -> set manual override (x-admin-token header)
//   DELETE /admin/profile -> clear override
//
// Report fields (all optional except lane/gear/codec evidence):
//   lane ("original"|"ladder"), definition, codec, gear, width, height,
//   fps, kbps (actual average), durationSec, gopSeconds, moovFirst,
//   fragmented, hasFree, hasBtrt, ftypMajor, ftypCompatStr, encoderTag,
//   hashVerified, audioKbps, urlKey, vqScore, volumeLoudness, source.
// No URLs, accounts, tokens, or device identifiers are accepted or stored.

import { patchMp4 } from "./patcher.js";

const SEED_PROFILE = {
  version: 1,
  source: "seed",
  samples: 4,
  updatedAt: 0,
  // Lossless-upload patcher recipe, applied by /patch (or by a client that
  // implements the same OBX method). Ported from tiktok-lossless-upload (MIT).
  patcher: {
    method: "obx",
    inflationRate: 10,
    dummySizes: { avc1: 8, hvc1: 16, hev1: 16, vp09: 4, av01: 4, mp4v: 8 },
    trailingBytes: 184100,
    comment: "Patched by Schnitt",
  },
  encoderTag: "Lavf58.76.100",
  ftypMajor: "isom",
  ftypCompat: ["isom", "iso2", "avc1", "mp41"],
  moovFirst: true,
  hasFree: true,
  noBtrt: true,
  originalLane: { observed: true, samples: 3 },
  // All measured passthrough deliveries (Haze/Zilem) are 9:16 portrait; a
  // square 1:1 upload was laddered to lower_540_0 despite being short.
  originalAspects: ["9:16"],
  ladderAspects: ["16:9"],
  ladderTop: { gear: "adapt_lower_720_1", codec: "hevc", width: 1280, height: 720, actualKbps: 461 },
  audioKbps: 65,
  notes: [
    "Measured from delivered TikTok files: transcoded items carry Lavf58.76.100; short uploads may pass through untouched (original lane).",
    "Declared Bitrate on HEVC rungs is an encoder cap, not the average; use DataSize-derived actuals.",
  ],
};

const REPORTS_KEY = "reports:v1";
const PROFILE_KEY = "profile:current:v1";
const OVERRIDE_KEY = "profile:override:v1";
const MAX_REPORTS = 300;
const MAX_BODY = 8192;
// Buffered patching: the Worker holds the input and the output at once, so the
// cap keeps peak memory well inside the 128 MB isolate.
const MAX_PATCH = 32 * 1024 * 1024;

function jsonResponse(obj, status = 200, extraHeaders = {}) {
  return new Response(JSON.stringify(obj), {
    status,
    headers: { "content-type": "application/json", "cache-control": "no-store", ...extraHeaders },
  });
}

function clampNum(v, min, max, fallback = 0) {
  const n = typeof v === "number" && Number.isFinite(v) ? v : fallback;
  return Math.min(max, Math.max(min, n));
}

function cleanStr(v, maxLen) {
  return typeof v === "string" ? v.trim().slice(0, maxLen) : "";
}

function sanitizeReport(r) {
  if (!r || typeof r !== "object") return null;
  const lane = r.lane === "original" || r.lane === "ladder" ? r.lane : "";
  const gear = cleanStr(r.gear, 48);
  const codec = cleanStr(r.codec, 16);
  if (!lane && !gear && !codec) return null;
  return {
    lane: lane || (gear ? "ladder" : "original"),
    definition: cleanStr(r.definition, 16),
    codec,
    gear,
    width: Math.round(clampNum(r.width, 0, 16384)),
    height: Math.round(clampNum(r.height, 0, 16384)),
    fps: clampNum(r.fps, 0, 240),
    kbps: Math.round(clampNum(r.kbps, 0, 200000)),
    durationSec: clampNum(r.durationSec, 0, 86400),
    gopSeconds: clampNum(r.gopSeconds, 0, 60),
    moovFirst: r.moovFirst === true,
    fragmented: r.fragmented === true,
    hasFree: r.hasFree === true,
    hasBtrt: r.hasBtrt === true,
    ftypMajor: cleanStr(r.ftypMajor, 8),
    ftypCompatStr: cleanStr(r.ftypCompatStr, 64),
    encoderTag: cleanStr(r.encoderTag, 64),
    hashVerified: r.hashVerified === true,
    audioKbps: Math.round(clampNum(r.audioKbps, 0, 512)),
    urlKey: cleanStr(r.urlKey, 160),
    vqScore: cleanStr(r.vqScore, 16),
    volumeLoudness: clampNum(r.volumeLoudness, -70, 10),
    source: cleanStr(r.source, 16) || "check",
    at: Date.now(),
  };
}

function modeOf(values) {
  const counts = new Map();
  for (const v of values) {
    if (v === "" || v == null) continue;
    counts.set(v, (counts.get(v) || 0) + 1);
  }
  let best = null;
  let bestCount = 0;
  for (const [v, c] of counts) {
    if (c > bestCount) { best = v; bestCount = c; }
  }
  return best;
}

function gcd(a, b) {
  let x = Math.abs(a);
  let y = Math.abs(b);
  while (y) { const t = x % y; x = y; y = t; }
  return x || 1;
}

// Reduced aspect bucket ("9:16", "1:1") from served dimensions. Served
// aspect equals source aspect on both lanes (ladders preserve it), so
// these buckets track which shapes TikTok lets pass through untouched.
function aspectBucket(width, height) {
  const w = Math.round(width);
  const h = Math.round(height);
  if (!(w > 0) || !(h > 0)) return "";
  const g = gcd(w, h);
  const rw = w / g;
  const rh = h / g;
  if (rw <= 64 && rh <= 64) return `${rw}:${rh}`;
  return `${(w / h).toFixed(2)}:1`;
}

function aspectModes(rows) {
  const counts = new Map();
  for (const r of rows) {
    const b = aspectBucket(r.width, r.height);
    if (b) counts.set(b, (counts.get(b) || 0) + 1);
  }
  return [...counts.entries()].sort((a, b) => b[1] - a[1]).map(([b]) => b);
}

function median(nums) {
  const sorted = nums.filter((n) => n > 0).sort((a, b) => a - b);
  if (!sorted.length) return 0;
  return sorted[Math.floor(sorted.length / 2)];
}

function aggregate(reports) {
  const originals = reports.filter((r) => r.lane === "original");
  const ladder = reports.filter((r) => r.lane === "ladder");
  const lavfTags = reports.map((r) => r.encoderTag).filter((t) => t.startsWith("Lavf"));
  const ftypMajors = reports.map((r) => r.ftypMajor);
  const compatStr = modeOf(reports.map((r) => r.ftypCompatStr));
  // Layout majorities count only reports that actually scanned container
  // traits (ftypMajor present); trait-less reports default every flag to
  // false and would otherwise vote the profile moov-last/no-free blindly.
  const traitRows = reports.filter((r) => r.ftypMajor);
  const moovCount = traitRows.filter((r) => r.moovFirst).length;
  const freeCount = traitRows.filter((r) => r.hasFree).length;
  const btrtCount = traitRows.filter((r) => r.hasBtrt).length;
  const topGear = modeOf(ladder.map((r) => r.gear));
  const topRows = topGear ? ladder.filter((r) => r.gear === topGear) : [];
  const topRow = topRows[0] || null;
  const profile = {
    version: 1,
    source: "community",
    samples: reports.length,
    updatedAt: Date.now(),
    encoderTag: modeOf(lavfTags) || SEED_PROFILE.encoderTag,
    ftypMajor: modeOf(ftypMajors) || SEED_PROFILE.ftypMajor,
    ftypCompat: compatStr ? compatStr.split(/\s+/).filter(Boolean).slice(0, 6) : SEED_PROFILE.ftypCompat,
    moovFirst: traitRows.length ? moovCount * 2 >= traitRows.length : SEED_PROFILE.moovFirst,
    hasFree: traitRows.length ? freeCount * 2 >= traitRows.length : SEED_PROFILE.hasFree,
    noBtrt: traitRows.length ? btrtCount * 2 < traitRows.length : SEED_PROFILE.noBtrt,
    originalLane: { observed: originals.length > 0, samples: originals.length },
    // Fall back to the measured seed buckets until that lane has reports,
    // so one ladder-only report can't erase the known 9:16 passthrough.
    originalAspects: aspectModes(originals).length ? aspectModes(originals) : SEED_PROFILE.originalAspects,
    ladderAspects: aspectModes(ladder).length ? aspectModes(ladder) : SEED_PROFILE.ladderAspects,
    ladderTop: topRow
      ? {
          gear: topRow.gear,
          codec: topRow.codec,
          width: topRow.width,
          height: topRow.height,
          actualKbps: median(topRows.map((r) => r.kbps)) || topRow.kbps,
        }
      : SEED_PROFILE.ladderTop,
    audioKbps: median(ladder.map((r) => r.audioKbps)) || SEED_PROFILE.audioKbps,
    patcher: SEED_PROFILE.patcher,
    notes: SEED_PROFILE.notes,
  };
  return profile;
}

async function getJson(env, key, fallback) {
  try {
    const raw = await env.TIKTOK_KV.get(key);
    return raw ? JSON.parse(raw) : fallback;
  } catch {
    return fallback;
  }
}

async function currentProfile(env) {
  const override = await getJson(env, OVERRIDE_KEY, null);
  const current = await getJson(env, PROFILE_KEY, null);
  const base = current || SEED_PROFILE;
  if (override) return { ...base, ...override, source: "override" };
  return base;
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    const path = url.pathname.replace(/\/+$/, "") || "/";

    if (path === "/health" && request.method === "GET") {
      const reports = await getJson(env, REPORTS_KEY, []);
      return jsonResponse({ ok: true, samples: Array.isArray(reports) ? reports.length : 0 });
    }

    if (path === "/profile" && request.method === "GET") {
      const profile = await currentProfile(env);
      return jsonResponse(profile, 200, { "cache-control": "public, max-age=300" });
    }

    if (path === "/patch" && request.method === "POST") {
      const length = Number(request.headers.get("content-length") || 0);
      if (length > MAX_PATCH) return jsonResponse({ error: "too_large", limit: MAX_PATCH }, 413);
      const body = new Uint8Array(await request.arrayBuffer());
      if (body.length > MAX_PATCH) return jsonResponse({ error: "too_large", limit: MAX_PATCH }, 413);
      const profile = await currentProfile(env);
      const comment = profile.patcher && profile.patcher.comment ? profile.patcher.comment : "Patched by Schnitt";
      try {
        const patched = patchMp4(body, comment);
        return new Response(patched, {
          status: 200,
          headers: {
            "content-type": "video/mp4",
            "content-disposition": 'attachment; filename="patched.mp4"',
            "cache-control": "no-store",
          },
        });
      } catch (e) {
        return jsonResponse({ error: "patch_failed", message: String((e && e.message) || e) }, 422);
      }
    }

    if (path === "/report" && request.method === "POST") {
      const length = Number(request.headers.get("content-length") || 0);
      if (length > MAX_BODY) return jsonResponse({ error: "too_large" }, 413);
      let body;
      try {
        body = JSON.parse(await request.text());
      } catch {
        return jsonResponse({ error: "invalid_json" }, 400);
      }
      const report = sanitizeReport(body);
      if (!report) return jsonResponse({ error: "invalid_report" }, 400);
      const stored = await getJson(env, REPORTS_KEY, []);
      const reports = (Array.isArray(stored) ? stored : []).concat(report).slice(-MAX_REPORTS);
      await env.TIKTOK_KV.put(REPORTS_KEY, JSON.stringify(reports));
      await env.TIKTOK_KV.put(PROFILE_KEY, JSON.stringify(aggregate(reports)));
      return jsonResponse({ ok: true, samples: reports.length });
    }

    if (path === "/admin/profile" && (request.method === "POST" || request.method === "DELETE")) {
      if (!env.ADMIN_TOKEN) return jsonResponse({ error: "admin_not_configured" }, 501);
      if (request.headers.get("x-admin-token") !== env.ADMIN_TOKEN) {
        return jsonResponse({ error: "unauthorized" }, 401);
      }
      if (request.method === "DELETE") {
        await env.TIKTOK_KV.delete(OVERRIDE_KEY);
        return jsonResponse({ ok: true, cleared: true });
      }
      let body;
      try {
        body = JSON.parse(await request.text());
      } catch {
        return jsonResponse({ error: "invalid_json" }, 400);
      }
      if (!body || typeof body !== "object") return jsonResponse({ error: "invalid_profile" }, 400);
      const override = {};
      if (typeof body.encoderTag === "string") override.encoderTag = body.encoderTag.slice(0, 64);
      if (typeof body.ftypMajor === "string") override.ftypMajor = body.ftypMajor.slice(0, 8);
      if (Array.isArray(body.ftypCompat)) override.ftypCompat = body.ftypCompat.map((s) => String(s).slice(0, 4)).slice(0, 6);
      if (typeof body.moovFirst === "boolean") override.moovFirst = body.moovFirst;
      if (typeof body.hasFree === "boolean") override.hasFree = body.hasFree;
      if (typeof body.noBtrt === "boolean") override.noBtrt = body.noBtrt;
      if (body.ladderTop && typeof body.ladderTop === "object") override.ladderTop = body.ladderTop;
      if (typeof body.audioKbps === "number") override.audioKbps = clampNum(body.audioKbps, 0, 512);
      if (body.patcher && typeof body.patcher === "object") {
        override.patcher = {
          ...SEED_PROFILE.patcher,
          ...(typeof body.patcher.method === "string" ? { method: body.patcher.method.slice(0, 8) } : {}),
          ...(typeof body.patcher.comment === "string" ? { comment: body.patcher.comment.slice(0, 120) } : {}),
          ...(typeof body.patcher.inflationRate === "number" ? { inflationRate: Math.round(clampNum(body.patcher.inflationRate, 1, 100, 10)) } : {}),
          ...(typeof body.patcher.trailingBytes === "number" ? { trailingBytes: Math.round(clampNum(body.patcher.trailingBytes, 0, 1000000, 184100)) } : {}),
          ...(body.patcher.dummySizes && typeof body.patcher.dummySizes === "object" ? {
            dummySizes: Object.fromEntries(Object.entries(body.patcher.dummySizes).slice(0, 32)
              .map(([k, v]) => [String(k).slice(0, 4), Math.round(clampNum(v, 0, 4096, 8))])),
          } : {}),
        };
      }
      if (Array.isArray(body.originalAspects)) override.originalAspects = body.originalAspects.map((s) => String(s).slice(0, 16)).slice(0, 6);
      if (Array.isArray(body.ladderAspects)) override.ladderAspects = body.ladderAspects.map((s) => String(s).slice(0, 16)).slice(0, 6);
      if (Array.isArray(body.notes)) override.notes = body.notes.map((s) => String(s).slice(0, 200)).slice(0, 8);
      override.updatedAt = Date.now();
      await env.TIKTOK_KV.put(OVERRIDE_KEY, JSON.stringify(override));
      return jsonResponse({ ok: true, override });
    }

    return jsonResponse({ error: "not_found" }, 404);
  },
};
