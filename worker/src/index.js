const MAX_BYTES = 8 * 1024 * 1024;
const ADMIN_HEADER = "authorization";
const ALLOWED = new Set(["xml", "absproj", "zip", "json"]);

const cors = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET,POST,PUT,DELETE,OPTIONS",
  "Access-Control-Allow-Headers": "Content-Type,Authorization,X-Viewer-Id",
  "Access-Control-Max-Age": "86400",
};

function json(body, status = 200, extra = {}) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json; charset=utf-8", "Cache-Control": "no-store", ...cors, ...extra },
  });
}

function ext(name) {
  return (name.split(".").pop() || "").toLowerCase();
}

function clean(value, max = 80) {
  return String(value || "").replace(/[\u0000-\u001f<>]/g, "").trim().slice(0, max);
}

function mime(name) {
  const e = ext(name);
  if (e === "xml") return "application/xml; charset=utf-8";
  if (e === "zip" || e === "absproj") return "application/zip";
  if (e === "json") return "application/json; charset=utf-8";
  return "application/octet-stream";
}

function isAdmin(request, env) {
  const token = request.headers.get(ADMIN_HEADER) || "";
  return Boolean(env.ADMIN_TOKEN) && timingSafeEqual(token, `Bearer ${env.ADMIN_TOKEN}`);
}

async function readIndex(env) {
  const raw = await env.COMMUNITY_KV.get("index");
  if (!raw) return [];
  try { const value = JSON.parse(raw); return Array.isArray(value) ? value : []; } catch { return []; }
}

async function writeIndex(env, index) {
  await env.COMMUNITY_KV.put("index", JSON.stringify(index.slice(0, 1200)));
}

async function rateLimited(env, request) {
  const ip = request.headers.get("CF-Connecting-IP") || "unknown";
  const hour = Math.floor(Date.now() / 3600000);
  const key = `rl:${ip}:${hour}`;
  const count = Number(await env.COMMUNITY_KV.get(key) || "0");
  if (count >= 12) return true;
  await env.COMMUNITY_KV.put(key, String(count + 1), { expirationTtl: 7200 });
  return false;
}

async function submit(request, env) {
  if (await rateLimited(env, request)) return json({ error: "Too many uploads. Try again later." }, 429);
  let form;
  try { form = await request.formData(); } catch { return json({ error: "Use the upload form." }, 400); }
  const file = form.get("file");
  if (!(file instanceof File)) return json({ error: "Choose a file first." }, 400);
  const kind = clean(form.get("kind"), 12).toLowerCase() === "xml" ? "xml" : "preset";
  const e = ext(file.name);
  if (!ALLOWED.has(e)) return json({ error: "Use XML, .absproj, ZIP or JSON." }, 400);
  if (file.size <= 0 || file.size > MAX_BYTES) return json({ error: "Files must be between 1 byte and 8 MB." }, 400);
  const head = new Uint8Array(await file.slice(0, 4).arrayBuffer());
  const textLike = e === "xml" || e === "json";
  const looksText = head[0] === 0x3c || head[0] === 0x7b || head[0] === 0x5b || (head[0] === 0xef && head[1] === 0xbb && head[2] === 0xbf);
  const looksZip = head[0] === 0x50 && head[1] === 0x4b;
  if (textLike && !looksText) return json({ error: "That file does not look like XML or JSON." }, 400);
  if (!textLike && !looksZip) return json({ error: "That file does not look like a ZIP package." }, 400);

  const id = crypto.randomUUID();
  const receipt = [...crypto.getRandomValues(new Uint8Array(18))].map(b => b.toString(16).padStart(2, "0")).join("");
  const title = clean(form.get("title"), 90) || file.name.replace(/\.[^.]+$/, "");
  const author = clean(form.get("author"), 46) || "Anonymous";
  const note = clean(form.get("note"), 240);
  const now = new Date().toISOString();
  const entry = {
    id, title, author, note, type: kind, name: file.name.slice(0, 120), size: file.size,
    mime: mime(file.name), status: "pending", created: now, receipt,
  };
  await env.COMMUNITY_KV.put(`file:${id}`, await file.arrayBuffer(), { metadata: { name: entry.name, type: entry.mime } });
  await env.COMMUNITY_KV.put(`entry:${id}`, JSON.stringify(entry));
  const index = await readIndex(env);
  index.unshift(entry);
  await writeIndex(env, index);
  return json({ ok: true, id, receipt, status: "pending", entry: publicEntry(entry) }, 201);
}

function publicEntry(e, includeReceipt = false) {
  const out = {
    id: e.id, title: e.title, author: e.author, note: e.note || "", type: e.type,
    size: e.size, status: e.status, created: e.created,
    url: `/api/file/${e.id}`,
  };
  if (includeReceipt) out.receipt = e.receipt;
  return out;
}

async function api(request, env, url) {
  if (request.method === "OPTIONS") return new Response(null, { status: 204, headers: cors });
  const path = url.pathname;

  if (path === "/api/index" && request.method === "GET") {
    const type = url.searchParams.get("type");
    const index = await readIndex(env);
    const entries = index.filter(e => e.status === "approved" && (!type || e.type === type)).map(e => publicEntry(e));
    return json({ entries, updated: new Date().toISOString() }, 200, { "Cache-Control": "public, max-age=30" });
  }

  if (path === "/api/submit" && request.method === "POST") return submit(request, env);

  const file = path.match(/^\/api\/file\/([0-9a-f-]{36})$/i);
  if (file && request.method === "GET") {
    const entry = JSON.parse(await env.COMMUNITY_KV.get(`entry:${file[1]}`) || "null");
    if (!entry) return json({ error: "Not found" }, 404);
    const receipt = url.searchParams.get("receipt") || "";
    if (entry.status !== "approved" && receipt !== entry.receipt) return json({ error: "Not found" }, 404);
    const body = await env.COMMUNITY_KV.get(`file:${file[1]}`, "arrayBuffer");
    if (!body) return json({ error: "Not found" }, 404);
    return new Response(body, {
      headers: {
        "Content-Type": entry.mime || "application/octet-stream",
        "Content-Disposition": `inline; filename="${entry.name.replace(/"/g, "")}"`,
        "Cache-Control": entry.status === "approved" ? "public, max-age=86400" : "no-store",
        ...cors,
      },
    });
  }

  const status = path.match(/^\/api\/status\/([0-9a-f-]{36})$/i);
  if (status && request.method === "GET") {
    const entry = JSON.parse(await env.COMMUNITY_KV.get(`entry:${status[1]}`) || "null");
    if (!entry || (url.searchParams.get("receipt") || "") !== entry.receipt) return json({ error: "Not found" }, 404);
    return json({ entry: publicEntry(entry, true) });
  }

  if (path.startsWith("/api/admin/")) {
    const staffUser = await currentUser(env, request).catch(() => null);
    if (!isAdmin(request, env) && !isStaff(env, staffUser)) return json({ error: "Unauthorized" }, 401);
    if (path === "/api/admin/pending" && request.method === "GET") {
      const index = await readIndex(env);
      return json({ entries: index.filter(e => e.status === "pending").map(e => publicEntry(e, true)) });
    }
    if (path === "/api/admin/approve" && request.method === "POST") {
      const { id } = await request.json().catch(() => ({}));
      const entry = JSON.parse(await env.COMMUNITY_KV.get(`entry:${id}`) || "null");
      if (!entry) return json({ error: "Not found" }, 404);
      entry.status = "approved"; entry.approved = new Date().toISOString();
      await env.COMMUNITY_KV.put(`entry:${id}`, JSON.stringify(entry));
      const index = await readIndex(env);
      const at = index.findIndex(e => e.id === id);
      if (at >= 0) index[at] = entry; else index.unshift(entry);
      await writeIndex(env, index);
      return json({ ok: true, entry: publicEntry(entry) });
    }
    if (path === "/api/admin/reject" && request.method === "POST") {
      const { id } = await request.json().catch(() => ({}));
      const index = (await readIndex(env)).filter(e => e.id !== id);
      await writeIndex(env, index);
      await env.COMMUNITY_KV.delete(`entry:${id}`);
      await env.COMMUNITY_KV.delete(`file:${id}`);
      return json({ ok: true });
    }
    return json({ error: "Not found" }, 404);
  }

  return json({ error: "Not found" }, 404);
}

// =====================================================================
// Ruschtt Social — accounts, posts, likes, comments, profiles, media,
// notifications and announcements (Aurea-style contract, Ruschtt data).
// Storage is the same COMMUNITY_KV namespace as the preset shelf above;
// bind MEDIA_R2 (see wrangler.toml) to lift the KV 20 MiB blob limit.
// Errors are always { "error": "<code>" }.
// =====================================================================

const UUID_RE = /^[a-f0-9-]{36}$/i;
const USERNAME_RE = /^[a-z0-9_]{3,24}$/;
const BADGE_KEYS = new Set(["donator", "creator", "partner"]);
const CATEGORIES = new Set(["", "text", "showcase", "project", "preset", "announcement"]);
const KV_BLOB_MAX = 20 * 1024 * 1024;

function err(code, status = 400) { return json({ error: code }, status); }
function b64encode(bytes) {
  let s = ""; const b = new Uint8Array(bytes);
  for (let i = 0; i < b.length; i += 0x8000) s += String.fromCharCode(...b.subarray(i, i + 0x8000));
  return btoa(s);
}
function b64decode(text) {
  const bin = atob(text); const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}
function b64urlDecode(text) {
  let s = String(text || "").replace(/-/g, "+").replace(/_/g, "/");
  while (s.length % 4) s += "=";
  return b64decode(s);
}
async function sha256hex(text) {
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(text));
  return [...new Uint8Array(digest)].map(b => b.toString(16).padStart(2, "0")).join("");
}
async function hashPassword(password, saltB64, iterations = 60000) {
  const key = await crypto.subtle.importKey("raw", new TextEncoder().encode(password), "PBKDF2", false, ["deriveBits"]);
  const bits = await crypto.subtle.deriveBits({ name: "PBKDF2", salt: b64decode(saltB64), iterations, hash: "SHA-256" }, key, 256);
  return b64encode(bits);
}
function randomHex(bytes = 32) {
  return [...crypto.getRandomValues(new Uint8Array(bytes))].map(b => b.toString(16).padStart(2, "0")).join("");
}
async function kvGet(env, key, fallback = null) {
  const raw = await env.COMMUNITY_KV.get(key);
  if (!raw) return fallback;
  try { return JSON.parse(raw); } catch { return fallback; }
}
async function kvPut(env, key, value, options) {
  await env.COMMUNITY_KV.put(key, JSON.stringify(value), options);
}

// The feed used to read every post (and then every post again for each
// author's post count), which is O(posts²) KV work and seconds of latency.
// One materialised list of posts is shared by every reader instead, and is
// rebuilt only when a post is created/edited/deleted/pinned or after a day.
const FEED_TTL_MS = 24 * 60 * 60 * 1000;

async function feedGeneration(env) {
  return Number(await env.COMMUNITY_KV.get("feed:gen") || "0") || 0;
}

async function bumpFeed(env) {
  const next = (await feedGeneration(env)) + 1;
  await env.COMMUNITY_KV.put("feed:gen", String(next));
}

async function cachedPosts(env) {
  const key = `posts:all:${await feedGeneration(env)}`;
  const cached = await kvGet(env, key);
  if (cached && Array.isArray(cached.posts) && Date.now() - cached.at < FEED_TTL_MS) return cached.posts;
  const ids = (await kvGet(env, "posts:index", [])) || [];
  const posts = (await Promise.all(ids.map(id => kvGet(env, `post:${id}`)))).filter(Boolean);
  await kvPut(env, key, { at: Date.now(), posts }, { expirationTtl: 24 * 60 * 60 });
  return posts;
}
const CHUNK_BYTES = 4 * 1024 * 1024;
// Blobs over the single-value KV limit are split into CHUNK_BYTES pieces
// (streamed in/out) so big videos work on the free tier without R2.
async function blobPut(env, id, buffer) {
  if (env.MEDIA_R2) { await env.MEDIA_R2.put(id, buffer); return; }
  const bytes = buffer.byteLength;
  if (bytes <= KV_BLOB_MAX) { await env.COMMUNITY_KV.put(`blob:${id}`, buffer); return; }
  const chunks = Math.ceil(bytes / CHUNK_BYTES);
  for (let i = 0; i < chunks; i++) {
    await env.COMMUNITY_KV.put(`chunk:${id}:${i}`, buffer.slice(i * CHUNK_BYTES, (i + 1) * CHUNK_BYTES));
  }
  await kvPut(env, `blobmeta:${id}`, { chunks, bytes });
}
async function blobGet(env, id) {
  if (env.MEDIA_R2) { const o = await env.MEDIA_R2.get(id); return o ? o.body : null; }
  const meta = await kvGet(env, `blobmeta:${id}`);
  if (meta && meta.chunks) {
    const total = meta.chunks;
    return new ReadableStream({
      async start(controller) {
        for (let i = 0; i < total; i++) {
          const part = await env.COMMUNITY_KV.get(`chunk:${id}:${i}`, "arrayBuffer");
          if (part) controller.enqueue(new Uint8Array(part));
        }
        controller.close();
      },
    });
  }
  return env.COMMUNITY_KV.get(`blob:${id}`, "arrayBuffer");
}
async function blobDelete(env, id) {
  if (env.MEDIA_R2) { await env.MEDIA_R2.delete(id).catch(() => {}); return; }
  const meta = await kvGet(env, `blobmeta:${id}`);
  if (meta && meta.chunks) {
    for (let i = 0; i < meta.chunks; i++) await env.COMMUNITY_KV.delete(`chunk:${id}:${i}`);
    await env.COMMUNITY_KV.delete(`blobmeta:${id}`);
  }
  await env.COMMUNITY_KV.delete(`blob:${id}`);
}
async function deletePostEverywhere(env, postId) {
  const post = await kvGet(env, `post:${postId}`);
  if (!post) return false;
  const commentIds = (await kvGet(env, `comments:${postId}`, [])) || [];
  for (const cid of commentIds) await env.COMMUNITY_KV.delete(`comment:${cid}`);
  await env.COMMUNITY_KV.delete(`comments:${postId}`);
  await env.COMMUNITY_KV.delete(`post:${postId}`);
  if (post.asset) { await env.COMMUNITY_KV.delete(`asset:${post.asset}`); await blobDelete(env, post.asset); }
  if (post.media) { await env.COMMUNITY_KV.delete(`asset:${post.media}`); await blobDelete(env, post.media); }
  const index = ((await kvGet(env, "posts:index", [])) || []).filter(id => id !== postId);
  await kvPut(env, "posts:index", index);
  await bumpFeed(env);
  return true;
}
function blobMax(env) { return 95 * 1024 * 1024; }
function staffEmails(env) {
  return String(env.ADMIN_EMAILS || "").toLowerCase().split(",").map(s => s.trim()).filter(Boolean);
}
function isStaff(env, user) { return user && staffEmails(env).includes(String(user.email || "").toLowerCase()); }

async function issueToken(env, user) {
  const token = randomHex(32);
  const hash = await sha256hex(token);
  await env.COMMUNITY_KV.put(`token:${hash}`, user.id);
  user.sessions = [...(user.sessions || []).filter(s => s !== hash), hash].slice(-8);
  await kvPut(env, `user:${user.id}`, user);
  return token;
}
async function bearerToken(request) {
  const header = request.headers.get("Authorization") || "";
  return header.startsWith("Bearer ") ? header.slice(7).trim() : "";
}
async function currentUser(env, request) {
  const token = await bearerToken(request);
  if (!token) return null;
  const userId = await env.COMMUNITY_KV.get(`token:${await sha256hex(token)}`);
  if (!userId) return null;
  return kvGet(env, `user:${userId}`);
}
let googleCertsCache = null;
async function fetchGoogleCerts() {
  const res = await fetch("https://www.googleapis.com/oauth2/v3/certs");
  if (!res.ok) throw new Error("certs_unavailable");
  googleCertsCache = { at: Date.now(), keys: (await res.json()).keys || [] };
  return googleCertsCache.keys;
}
async function verifyGoogleIdToken(env, idToken) {
  if (!env.GOOGLE_WEB_CLIENT_ID) return { error: "google_not_configured" };
  try {
    const parts = String(idToken || "").split(".");
    if (parts.length !== 3) return { error: "invalid_token" };
    const [head, payload] = parts;
    let header, body;
    try {
      header = JSON.parse(new TextDecoder().decode(b64urlDecode(head)));
      body = JSON.parse(new TextDecoder().decode(b64urlDecode(payload)));
    } catch { return { error: "invalid_token" }; }
    if (header.alg !== "RS256" || !header.kid) return { error: "invalid_token" };
    if (!googleCertsCache || Date.now() - googleCertsCache.at > 3600000) await fetchGoogleCerts();
    let jwk = googleCertsCache.keys.find(k => k.kid === header.kid);
    if (!jwk) { // key rotation: refresh the certs once and retry
      await fetchGoogleCerts();
      jwk = googleCertsCache.keys.find(k => k.kid === header.kid);
    }
    if (!jwk) return { error: "invalid_token" };
    // WebCrypto calls RS256 "RSASSA-PKCS1-v1_5" — "RS256" is not a valid
    // algorithm name and throws, which used to surface as a bare HTTP 500.
    const alg = { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" };
    const key = await crypto.subtle.importKey("jwk", jwk, alg, false, ["verify"]);
    const ok = await crypto.subtle.verify(alg, key, b64urlDecode(parts[2]), new TextEncoder().encode(`${head}.${payload}`));
    if (!ok) return { error: "invalid_token" };
    if (body.iss !== "https://accounts.google.com" && body.iss !== "accounts.google.com") return { error: "invalid_token" };
    if (!body.aud || ![body.aud].flat().includes(env.GOOGLE_WEB_CLIENT_ID)) return { error: "invalid_token" };
    if (Date.now() / 1000 > Number(body.exp || 0) + 60) return { error: "token_expired" };
    if (!body.sub) return { error: "invalid_token" };
    return { sub: String(body.sub), email: String(body.email || "").toLowerCase(), emailVerified: body.email_verified === true, name: String(body.name || "") };
  } catch (e) {
    if (e && e.message === "certs_unavailable") return { error: "token_check_failed" };
    return { error: "invalid_token" };
  }
}

async function getProfile(env, profileId) { return profileId ? kvGet(env, `profile:${profileId}`) : null; }
async function profileByUserId(env, userId) {
  if (!userId) return null;
  const directId = await env.COMMUNITY_KV.get(`userprofile:${userId}`);
  if (directId) { const p = await getProfile(env, directId); if (p) return p; }
  const listed = await env.COMMUNITY_KV.list({ prefix: "profile:", limit: 1000 });
  for (const k of listed.keys) {
    const p = await kvGet(env, k.name);
    if (p && p.userId === userId) return p;
  }
  return null;
}
async function publicProfile(env, profile, viewerId = null, light = false, postCount = null) {
  if (!profile) return null;
  const follow = (await kvGet(env, `follow:${profile.id}`, { followers: [], following: [] })) || { followers: [], following: [] };
  const blockedList = (await kvGet(env, `block:${profile.id}`, [])) || [];
  const owner = profile.userId ? await kvGet(env, `user:${profile.userId}`) : null;
  // Light shaping (search results) skips the all-posts scan: counting a
  // profile's posts per search result blew the subrequest budget and
  // turned "Search people" into a server error. Feeds pass the count they
  // already know, so they skip the scan too.
  let posts = postCount ?? 0;
  if (postCount == null && !light) {
    const postIds = (await kvGet(env, "posts:index", [])) || [];
    for (const id of postIds) { const p = await kvGet(env, `post:${id}`); if (p && p.author === profile.id && (p.status !== "pending" || viewerId === profile.id)) posts++; }
  }
  return {
    id: profile.id, username: profile.username, name: profile.name || "", bio: profile.bio || "",
    avatar: profile.avatar ? publicAsset(await kvGet(env, `asset:${profile.avatar}`)) : null, verification: profile.verification || "",
    staff: isStaff(env, owner), badges: (profile.badges || []).filter(b => BADGE_KEYS.has(b)),
    customBadge: profile.customBadge ? publicAsset(await kvGet(env, `asset:${profile.customBadge}`)) : null,
    followers: follow.followers.length, following: follow.following.length, posts,
    followed: viewerId ? follow.followers.includes(viewerId) : false,
    blocked: viewerId ? blockedList.includes(viewerId) : false,
  };
}
async function authorOf(env, post, viewerId) { return publicProfile(env, await getProfile(env, post.author), viewerId); }
function publicAsset(asset) {
  if (!asset) return null;
  return { id: asset.id, kind: asset.kind, name: asset.name, bytes: asset.bytes };
}
async function publicPost(env, post, viewerId, author) {
  const comments = (await kvGet(env, `comments:${post.id}`, [])) || [];
  return {
    id: post.id, body: post.body, createdAt: post.createdAt,
    author: author !== undefined ? author : await authorOf(env, post, viewerId),
    asset: post.asset ? publicAsset(await kvGet(env, `asset:${post.asset}`)) : null,
    media: post.media ? publicAsset(await kvGet(env, `asset:${post.media}`)) : null,
    likes: (post.likes || []).length, comments: comments.length, views: Number(post.views || 0),
    liked: viewerId ? (post.likes || []).includes(viewerId) : false,
    category: post.category || "",
    tags: post.tags || [],
    status: post.status === "pending" ? "pending" : "published",
    pinned: !!post.pinnedAt,
  };
}
async function notify(env, profileId, kind, name, postId) {
  if (!profileId) return;
  const list = (await kvGet(env, `notif:${profileId}`, [])) || [];
  list.unshift({ id: crypto.randomUUID(), post: postId, kind, name: name || "", createdAt: Date.now(), unread: true });
  await kvPut(env, `notif:${profileId}`, list.slice(0, 200));
}
// One view per viewer per post. A viewer is a signed-in profile id, or for
// anonymous/guest users a stable per-device id the app sends in X-Viewer-Id
// (hashed before storage, never linked to an account). Reopening a post from
// the same viewer never adds another view.
async function addView(env, postId, viewer) {
  if (!viewer) return;
  const key = `views:${postId}`;
  const seen = (await kvGet(env, key, [])) || [];
  if (seen.includes(viewer)) return;
  seen.push(viewer);
  await kvPut(env, key, seen.slice(-20000), { expirationTtl: 60 * 60 * 24 * 60 });
  const post = await kvGet(env, `post:${postId}`);
  if (post) {
    post.views = Number(post.views || 0) + 1;
    await kvPut(env, `post:${postId}`, post);
  }
}

async function hourlyLimited(env, request, keyPrefix, limit = 30, suffix = "") {
  const ip = request.headers.get("CF-Connecting-IP") || "unknown";
  const hour = Math.floor(Date.now() / 3600000);
  // Optional suffix (e.g. hashed email) so users behind shared carrier
  // NAT addresses don't exhaust one shared per-IP bucket.
  const key = suffix ? `${keyPrefix}:${ip}:${suffix}:${hour}` : `${keyPrefix}:${ip}:${hour}`;
  const count = Number(await env.COMMUNITY_KV.get(key) || "0");
  if (count >= limit) return true;
  await env.COMMUNITY_KV.put(key, String(count + 1), { expirationTtl: 7200 });
  return false;
}

// Privacy / anti-enumeration: email addresses are never stored as plaintext
// KV keys and never returned raw — clients only ever receive a fully masked
// form ("*******@domain") that cannot be guessed or harvested.
function maskEmail(email) {
  const parts = String(email || "").split("@");
  if (parts.length !== 2 || !parts[0] || !parts[1]) return "";
  const stars = "*".repeat(Math.min(12, Math.max(3, parts[0].length)));
  return `${stars}@${parts[1]}`;
}
async function emailIndexKey(env, email) {
  return `emailh:${(await sha256hex(String(email || "").toLowerCase())).slice(0, 32)}`;
}
async function findUserIdByEmail(env, email) {
  if (!email) return null;
  const hashed = await env.COMMUNITY_KV.get(await emailIndexKey(env, email));
  if (hashed) return hashed;
  return env.COMMUNITY_KV.get(`email:${email}`); // legacy plaintext key (pre-migration accounts)
}
async function storeEmailIndex(env, email, userId) {
  await env.COMMUNITY_KV.put(await emailIndexKey(env, email), userId);
  await env.COMMUNITY_KV.delete(`email:${email}`).catch(() => {});
}
async function resetKey(email) {
  return `reset:${(await sha256hex(String(email || "").toLowerCase())).slice(0, 32)}`;
}
function timingSafeEqual(a, b) {
  const x = String(a || ""), y = String(b || "");
  if (x.length !== y.length) return false;
  let diff = 0;
  for (let i = 0; i < x.length; i++) diff |= x.charCodeAt(i) ^ y.charCodeAt(i);
  return diff === 0;
}

// Password-reset delivery. Uses Resend when RESEND_API_KEY is set
// (free tier; MAIL_FROM var overrides the sender), otherwise posts to a
// generic RESET_WEBHOOK mailer. Returns false when neither is configured.
async function sendResetEmail(env, email, code) {
  const subject = "Your Ruschtt password reset code";
  const text = `Your Ruschtt Community password reset code is: ${code}\n\nIt expires in 15 minutes. If you didn't request this, ignore this email — your password won't change.`;
  const html = `<p>Your Ruschtt Community password reset code is:</p><p style="font-size:28px;font-weight:bold;letter-spacing:4px">${code}</p><p>It expires in 15 minutes. If you didn't request this, ignore this email — your password won't change.</p>`;
  if (env.RESEND_API_KEY) {
    const res = await fetch("https://api.resend.com/emails", {
      method: "POST",
      headers: { Authorization: `Bearer ${env.RESEND_API_KEY}`, "Content-Type": "application/json" },
      body: JSON.stringify({ from: env.MAIL_FROM || "Ruschtt <onboarding@resend.dev>", to: [email], subject, text, html }),
    });
    if (!res.ok) throw new Error("resend_failed");
    return true;
  }
  if (env.RESET_WEBHOOK) {
    const res = await fetch(env.RESET_WEBHOOK, { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ email, code }) });
    if (!res.ok) throw new Error("webhook_failed");
    return true;
  }
  return false;
}

async function authApi(request, env, url) {
  const path = url.pathname.replace(/^\/api\/auth\//, "");
  const body = request.method === "POST" ? await request.json().catch(() => ({})) : {};
  if (path === "signup" || path === "login") {
    const email = String(body.email || "").trim().toLowerCase();
    const password = String(body.password || "");
    if (!/^[^@\s]+@[^@\s]+\.[^@\s]+$/.test(email) || password.length < 6) return err("invalid_credentials");
    if (await hourlyLimited(env, request, "authrl", 20, (await sha256hex(email)).slice(0, 16))) return err("rate_limited", 429);
    if (path === "signup") {
      const existing = await findUserIdByEmail(env, email);
      if (existing) return err("email_taken");
      const salt = b64encode(crypto.getRandomValues(new Uint8Array(16)));
      const user = { id: crypto.randomUUID(), email, pass: { salt, hash: await hashPassword(password, salt) }, googleSub: null, createdAt: Date.now(), sessions: [] };
      await kvPut(env, `user:${user.id}`, user);
      await storeEmailIndex(env, email, user.id);
      return json({ token: await issueToken(env, user), emailMasked: maskEmail(email) });
    }
    const userId = await findUserIdByEmail(env, email);
    const user = userId ? await kvGet(env, `user:${userId}`) : null;
    if (!user || !user.pass) return err("invalid_login", 401);
    const attemptedHash = await hashPassword(password, user.pass.salt);
    if (!timingSafeEqual(attemptedHash, user.pass.hash)) return err("invalid_login", 401);
    return json({ token: await issueToken(env, user), emailMasked: maskEmail(email) });
  }
  if (path === "firebase") {
    if (await hourlyLimited(env, request, "authrl", 60, "google")) return err("rate_limited", 429);
    const verified = await verifyGoogleIdToken(env, body.idToken || "");
    if (verified.error) return err(verified.error, verified.error === "google_not_configured" ? 503 : 401);
    let userId = await env.COMMUNITY_KV.get(`gsub:${verified.sub}`);
    let user = userId ? await kvGet(env, `user:${userId}`) : null;
    // Only link to an existing email account when Google verified the email.
    if (!user && verified.email && verified.emailVerified) {
      userId = await findUserIdByEmail(env, verified.email);
      user = userId ? await kvGet(env, `user:${userId}`) : null;
    }
    if (!user) {
      user = { id: crypto.randomUUID(), email: verified.email || "", pass: null, googleSub: verified.sub, createdAt: Date.now(), sessions: [] };
      await kvPut(env, `user:${user.id}`, user);
      if (user.email && verified.emailVerified) await storeEmailIndex(env, user.email, user.id);
    }
    if (!user.googleSub) { user.googleSub = verified.sub; await kvPut(env, `user:${user.id}`, user); }
    await env.COMMUNITY_KV.put(`gsub:${verified.sub}`, user.id);
    return json({ token: await issueToken(env, user), emailMasked: maskEmail(user.email) });
  }
  // Password reset must work while signed out — handle before the auth gate.
  if (path === "password/reset") {
    const email = String(body.email || "").trim().toLowerCase();
    if (!/^[^@\s]+@[^@\s]+\.[^@\s]+$/.test(email)) return err("invalid_credentials");
    if (await hourlyLimited(env, request, "resetrl", 5, (await sha256hex(email)).slice(0, 16))) return err("rate_limited", 429);
    const buf = new Uint32Array(1);
    crypto.getRandomValues(buf);
    const code = String(100000 + (buf[0] % 900000));
    await kvPut(env, await resetKey(email), { hash: await sha256hex(code), exp: Date.now() + 15 * 60000 });
    try {
      const sent = await sendResetEmail(env, email, code);
      return json({ sent });
    } catch { return err("mail_unavailable", 502); }
  }
  if (path === "password/confirm") {
    const email = String(body.email || "").trim().toLowerCase();
    const record = await kvGet(env, await resetKey(email)) || await kvGet(env, `reset:${email}`);
    if (!record || record.exp < Date.now() || record.hash !== await sha256hex(String(body.code || ""))) return err("invalid_code", 401);
    const password = String(body.password || "");
    if (password.length < 6) return err("invalid_credentials");
    const userId = await findUserIdByEmail(env, email);
    const user = userId ? await kvGet(env, `user:${userId}`) : null;
    if (!user) return err("invalid_credentials");
    const salt = b64encode(crypto.getRandomValues(new Uint8Array(16)));
    user.pass = { salt, hash: await hashPassword(password, salt) };
    await kvPut(env, `user:${user.id}`, user);
    await env.COMMUNITY_KV.delete(await resetKey(email));
    await env.COMMUNITY_KV.delete(`reset:${email}`);
  }
  const user = await currentUser(env, request);
  if (path === "session") {
    if (!user) return json({ ok: false }, 401);
    return json({ ok: true, emailMasked: maskEmail(user.email) });
  }
  if (!user) return err("unauthorized", 401);
  if (path === "logout") {
    const hash = await sha256hex(await bearerToken(request));
    await env.COMMUNITY_KV.delete(`token:${hash}`);
    user.sessions = (user.sessions || []).filter(s => s !== hash);
    await kvPut(env, `user:${user.id}`, user);
    return json({ ok: true });
  }
  if (path === "delete") {
    if (body.confirm !== true) return err("confirm_required");
    const profile = await profileByUserId(env, user.id);
    const postIds = (await kvGet(env, "posts:index", [])) || [];
    const kept = [];
    for (const id of postIds) {
      const post = await kvGet(env, `post:${id}`);
      if (post && post.author === profile?.id) {
        await env.COMMUNITY_KV.delete(`post:${id}`);
        await env.COMMUNITY_KV.delete(`comments:${id}`);
        if (post.asset) { await env.COMMUNITY_KV.delete(`asset:${post.asset}`); await blobDelete(env, post.asset); }
        if (post.media) { await env.COMMUNITY_KV.delete(`asset:${post.media}`); await blobDelete(env, post.media); }
      } else if (post) kept.push(id);
    }
    await kvPut(env, "posts:index", kept);
    if (profile) {
      await env.COMMUNITY_KV.delete(`userprofile:${user.id}`);
      await env.COMMUNITY_KV.delete(`profile:${profile.id}`);
      await env.COMMUNITY_KV.delete(`uname:${profile.username}`);
      await env.COMMUNITY_KV.delete(`follow:${profile.id}`);
      await env.COMMUNITY_KV.delete(`notif:${profile.id}`);
    }
    for (const s of user.sessions || []) await env.COMMUNITY_KV.delete(`token:${s}`);
    if (user.email) { await env.COMMUNITY_KV.delete(`email:${user.email}`); await env.COMMUNITY_KV.delete(await emailIndexKey(env, user.email)); }
    if (user.googleSub) await env.COMMUNITY_KV.delete(`gsub:${user.googleSub}`);
    await env.COMMUNITY_KV.delete(`user:${user.id}`);
    return json({ ok: true });
  }
  return err("not_found", 404);
}

async function uploadBlob(request, env, url, kind, maxBytes) {
  const user = await currentUser(env, request);
  if (!user) return { error: err("unauthorized", 401) };
  if (await hourlyLimited(env, request, "uploadrl", 30, String(user.id).slice(0, 8))) return { error: err("rate_limited", 429) };
  const name = clean(decodeURIComponent(url.searchParams.get("name") || "file"), 120) || "file";
  const length = Number(request.headers.get("Content-Length") || 0);
  if (length <= 0 || length > maxBytes) return { error: err("file_too_large") };
  // Large uploads stream straight into KV chunks (no whole-file buffering).
  if (!env.MEDIA_R2 && length > KV_BLOB_MAX && request.body) {
    const id = crypto.randomUUID();
    const reader = request.body.getReader();
    let total = 0, index = 0;
    let parts = [], partsBytes = 0;
    const flush = async (force) => {
      while (partsBytes >= CHUNK_BYTES || (force && partsBytes > 0)) {
        const take = Math.min(CHUNK_BYTES, partsBytes);
        const out = new Uint8Array(take);
        let filled = 0;
        while (filled < take) {
          const head = parts[0];
          const need = take - filled;
          if (head.byteLength <= need) {
            out.set(head, filled);
            filled += head.byteLength;
            parts.shift();
          } else {
            out.set(head.subarray(0, need), filled);
            parts[0] = head.subarray(need);
            filled = take;
          }
        }
        partsBytes -= take;
        await env.COMMUNITY_KV.put(`chunk:${id}:${index}`, out);
        index++;
      }
    };
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      total += value.byteLength;
      if (total > maxBytes) { reader.cancel().catch(() => {}); return { error: err("file_too_large") }; }
      parts.push(value);
      partsBytes += value.byteLength;
      if (partsBytes >= CHUNK_BYTES) await flush(false);
    }
    await flush(true);
    if (total !== length) return { error: err("invalid_file") };
    await kvPut(env, `blobmeta:${id}`, { chunks: index, bytes: total });
    const asset = { id, kind, name, bytes: total, mime: request.headers.get("Content-Type") || "application/octet-stream", owner: user.id, createdAt: Date.now() };
    await kvPut(env, `asset:${id}`, asset);
    return { asset: publicAsset(asset) };
  }
  const buffer = await request.arrayBuffer();
  if (buffer.byteLength !== length) return { error: err("invalid_file") };
  const id = crypto.randomUUID();
  const asset = { id, kind, name, bytes: buffer.byteLength, mime: request.headers.get("Content-Type") || "application/octet-stream", owner: user.id, createdAt: Date.now() };
  await blobPut(env, id, buffer);
  await kvPut(env, `asset:${id}`, asset);
  return { asset: publicAsset(asset) };
}

async function feedPage(env, viewer, { following = false, userId = null, sort = "newest", category = "", tag = "", cursor = 0 }) {
  let posts = await cachedPosts(env);
  const viewerProfile = viewer ? await profileByUserId(env, viewer.id) : null;
  // Pending posts are visible only to their author until staff approve them.
  posts = posts.filter(p => p.status !== "pending" || p.author === viewerProfile?.id);
  if (userId) posts = posts.filter(p => p.author === userId);
  if (tag) posts = posts.filter(p => (p.tags || []).includes(tag));
  if (category) posts = posts.filter(p => (p.category || "") === category);
  else if (following && viewerProfile) {
    const follow = (await kvGet(env, `follow:${viewerProfile.id}`, { following: [] })) || { following: [] };
    const allowed = new Set([viewerProfile.id, ...follow.following]);
    posts = posts.filter(p => allowed.has(p.author));
  }
  posts.sort((a, b) => {
    const pin = (b.pinnedAt || 0) - (a.pinnedAt || 0);
    if (pin) return pin;
    return sort === "popular"
      ? ((b.likes || []).length - (a.likes || []).length) || (b.createdAt - a.createdAt)
      : sort === "oldest" ? a.createdAt - b.createdAt : b.createdAt - a.createdAt;
  });
  const start = Math.max(0, Number(cursor) || 0);
  const page = posts.slice(start, start + 30);
  // The cached list carries the author counts, so shaping a page never scans
  // the whole post index again. Likes/comments are re-read for just the 30
  // visible posts, keeping counts current without the old O(n) x 30 reads.
  const counts = new Map();
  for (const p of posts) counts.set(p.author, (counts.get(p.author) || 0) + 1);
  const profiles = new Map();
  const items = await Promise.all(page.map(async p => {
    let author = profiles.get(p.author);
    if (author === undefined) {
      author = await publicProfile(env, await getProfile(env, p.author), viewerProfile?.id || null, true, counts.get(p.author) || 0);
      profiles.set(p.author, author);
    }
    return publicPost(env, p, viewerProfile?.id || null, author);
  }));
  return { items, cursor: start + page.length < posts.length ? String(start + page.length) : null };
}

async function communityApi(request, env, url) {
  const rest = url.pathname.replace(/^\/api\/community\/?/, "");
  const parts = rest.split("/").filter(Boolean);
  const method = request.method;
  const user = await currentUser(env, request);
  const myProfile = async () => (user ? profileByUserId(env, user.id) : null);
  const isUpload = method === "POST" && parts.length === 1 && (parts[0] === "media" || parts[0] === "assets");
  const body = !isUpload && (method === "POST" || method === "PUT") ? await request.json().catch(() => ({})) : {};

  if (parts[0] === "media" && parts.length === 1 && method === "POST") {
    const kind = url.searchParams.get("kind") || "";
    if (kind === "image") { const r = await uploadBlob(request, env, url, "image", 8 * 1024 * 1024); return r.error || json(r.asset); }
    if (kind === "video") { const r = await uploadBlob(request, env, url, "video", 90 * 1024 * 1024); return r.error || json(r.asset); }
    return err("invalid_file");
  }
  if (parts[0] === "media" && parts[1] && method === "GET" && UUID_RE.test(parts[1])) {
    const asset = await kvGet(env, `asset:${parts[1]}`);
    if (!asset) return err("not_found", 404);
    return new Response(null, { status: 302, headers: { Location: `/api/community/mediafile/${parts[1]}`, ...cors } });
  }
  if (parts[0] === "mediafile" && parts[1] && method === "GET") {
    const asset = await kvGet(env, `asset:${parts[1]}`);
    if (!asset) return err("not_found", 404);
    const data = await blobGet(env, parts[1]);
    if (!data) return err("not_found", 404);
    return new Response(data, { headers: { "Content-Type": asset.mime || "application/octet-stream", "Cache-Control": "public, max-age=31536000, immutable", ...cors } });
  }
  if (parts[0] === "media" && parts[1] && method === "DELETE") {
    if (!user) return err("unauthorized", 401);
    const asset = await kvGet(env, `asset:${parts[1]}`);
    if (!asset || asset.owner !== user.id) return err("not_found", 404);
    await env.COMMUNITY_KV.delete(`asset:${parts[1]}`);
    await blobDelete(env, parts[1]);
    return json({ ok: true });
  }
  if (parts[0] === "assets" && !parts[1] && method === "POST") {
    const kind = clean(url.searchParams.get("kind") || "project", 16).toLowerCase();
    if (!["badge", "avatar", "preset", "project"].includes(kind)) return err("invalid_file");
    const max = kind === "badge" ? 256 * 1024 : kind === "avatar" ? 512 * 1024 : kind === "preset" ? 1024 * 1024 : 50 * 1024 * 1024;
    const r = await uploadBlob(request, env, url, kind, max);
    return r.error || json(r.asset);
  }
  if (parts[0] === "assets" && parts[1] && method === "GET") {
    const asset = await kvGet(env, `asset:${parts[1]}`);
    if (!asset) return err("not_found", 404);
    const data = await blobGet(env, parts[1]);
    if (!data) return err("not_found", 404);
    return new Response(data, { headers: { "Content-Type": asset.mime || "application/octet-stream", "Cache-Control": "public, max-age=86400", ...cors } });
  }

  if (parts[0] === "me" && method === "GET") {
    const profile = await myProfile();
    const staff = isStaff(env, user);
    const payload = {
      profile: profile ? await publicProfile(env, profile, profile.id) : null,
      canVerify: staff,
      feedFilters: staff ? ["all", "following", "announcement"] : ["all", "following"],
      mediaPosts: 0, activity: 0,
    };
    if (profile) {
      const pub = payload.profile;
      payload.mediaPosts = pub.posts; payload.activity = pub.followers + pub.following;
    }
    if (url.searchParams.get("includeFeed") === "1") payload.feed = await feedPage(env, user, {});
    return json(payload);
  }
  if (parts[0] === "me" && method === "PUT") {
    if (!user) return err("unauthorized", 401);
    if (await hourlyLimited(env, request, "profilerl", 30)) return err("rate_limited", 429);
    const username = String(body.username || "").trim().toLowerCase();
    if (!USERNAME_RE.test(username)) return err("invalid_profile");
    const holder = await env.COMMUNITY_KV.get(`uname:${username}`);
    let profile = await myProfile();
    if (holder && (!profile || holder !== profile.id)) return err("username_taken");
    const name = clean(body.name, 60);
    const bio = clean(body.bio, 300);
    let avatar = null;
    if (body.avatar !== undefined) {
      avatar = body.avatar || null;
      if (avatar) {
        const asset = await kvGet(env, `asset:${avatar}`);
        if (!asset || asset.kind !== "avatar" || asset.owner !== user.id) return err("invalid_profile");
      }
    }
    if (!profile) {
      profile = { id: crypto.randomUUID(), userId: user.id, username, name, bio, avatar, verification: "", createdAt: Date.now() };
      const index = (await kvGet(env, "profiles:index", [])) || [];
      index.unshift(profile.id);
      await kvPut(env, "profiles:index", index.slice(0, 5000));
      await env.COMMUNITY_KV.put(`userprofile:${user.id}`, profile.id);
    } else {
      if (profile.username !== username) await env.COMMUNITY_KV.delete(`uname:${profile.username}`);
      profile.username = username; profile.name = name; profile.bio = bio;
      if (body.avatar !== undefined) profile.avatar = avatar;
    }
    await env.COMMUNITY_KV.put(`uname:${username}`, profile.id);
    await kvPut(env, `profile:${profile.id}`, profile);
    return json({ profile: await publicProfile(env, profile, profile.id) });
  }

  if (parts[0] === "posts" && parts.length === 1 && method === "GET") {
    const page = await feedPage(env, user, {
      following: url.searchParams.get("following") === "1",
      userId: url.searchParams.get("user") || null,
      sort: url.searchParams.get("sort") || "newest",
      category: url.searchParams.get("category") || "",
      tag: String(url.searchParams.get("tag") || "").trim().toLowerCase().replace(/^#/, ""),
      cursor: url.searchParams.get("cursor") || 0,
    });
    return json(page);
  }
  if (parts[0] === "posts" && parts.length === 1 && method === "POST") {
    if (!user) return err("unauthorized", 401);
    const profile = await myProfile();
    if (!profile) return err("profile_required");
    if (await hourlyLimited(env, request, "postrl", 30)) return err("rate_limited", 429);
    const text = String(body.body || "").trim();
    if (!text || text.length > 1000) return err("invalid_body");
    const category = String(body.category || "");
    if (!CATEGORIES.has(category)) return err("invalid_body");
    if (category === "announcement" && !isStaff(env, user)) return err("unauthorized", 403);
    let media = null, asset = null;
    if (body.media) {
      const m = await kvGet(env, `asset:${body.media}`);
      if (!m || m.owner !== user.id) return err("invalid_file");
      media = m.id;
    }
    if (body.asset) {
      const a = await kvGet(env, `asset:${body.asset}`);
      if (!a || a.owner !== user.id) return err("invalid_file");
      asset = a.id;
    }
    const tags = Array.isArray(body.tags)
      ? [...new Set(body.tags.map(t => String(t).trim().toLowerCase().replace(/^#/, "")).filter(t => /^[a-z0-9_]{1,24}$/.test(t)))].slice(0, 8)
      : [];
    // Regular posts wait for staff approval; staff posts go live at once.
    const post = { id: crypto.randomUUID(), author: profile.id, body: text, category, media, asset, tags, createdAt: Date.now(), likes: [], status: isStaff(env, user) ? "published" : "pending" };
    await kvPut(env, `post:${post.id}`, post);
    const index = (await kvGet(env, "posts:index", [])) || [];
    index.unshift(post.id);
    await kvPut(env, "posts:index", index.slice(0, 3000));
    await bumpFeed(env);
    if (category === "announcement") {
      const profiles = (await kvGet(env, "profiles:index", [])) || [];
      for (const pid of profiles.slice(0, 500)) await notify(env, pid, "announcement", profile.username, post.id);
    }
    return json(await publicPost(env, post, profile.id), 201);
  }
  if (parts[0] === "posts" && parts[1] && parts.length === 2 && method === "GET") {
    const post = await kvGet(env, `post:${parts[1]}`);
    if (!post) return err("not_found", 404);
    const me = await myProfile();
    if (post.status === "pending" && post.author !== me?.id && !isStaff(env, user)) return json(await publicPost(env, post, me?.id || null));
    // Count the view: profile id when signed in, else the app's stable
    // per-device guest id (hashed). The author's own opens count too, once.
    const guest = String(request.headers.get("X-Viewer-Id") || "").slice(0, 120);
    const viewer = me?.id || (guest ? "g:" + (await sha256hex(guest)).slice(0, 24) : "");
    await addView(env, post.id, viewer);
    return json(await publicPost(env, await kvGet(env, `post:${post.id}`), me?.id || null));
  }
  if (parts[0] === "posts" && parts[1] && parts.length === 2 && method === "PUT") {
    // Staff-only post editing (authors keep delete, staff fix the text).
    if (!isAdmin(request, env) && !isStaff(env, user)) return err("unauthorized", 403);
    const post = await kvGet(env, `post:${parts[1]}`);
    if (!post) return err("not_found", 404);
    const text = String(body.body || "").trim();
    if (!text || text.length > 1000) return err("invalid_body");
    post.body = text;
    if (Array.isArray(body.tags)) {
      post.tags = [...new Set(body.tags.map(t => String(t).trim().toLowerCase().replace(/^#/, "")).filter(t => /^[a-z0-9_]{1,24}$/.test(t)))].slice(0, 8);
    }
    await kvPut(env, `post:${parts[1]}`, post);
    await bumpFeed(env);
    const me = await myProfile();
    return json(await publicPost(env, post, me?.id || null));
  }
  if (parts[0] === "posts" && parts[1] && parts.length === 2 && method === "DELETE") {
    const profile = await myProfile();
    const post = await kvGet(env, `post:${parts[1]}`);
    if (!post || !profile || (post.author !== profile.id && !isStaff(env, user))) return err("not_found", 404);
    await deletePostEverywhere(env, parts[1]);
    return json({ ok: true });
  }
  if (parts[0] === "posts" && parts[1] && parts[2] === "like" && (method === "PUT" || method === "DELETE")) {
    const profile = await myProfile();
    if (!profile) return err("profile_required");
    const post = await kvGet(env, `post:${parts[1]}`);
    if (!post) return err("not_found", 404);
    if (post.status === "pending" && post.author !== profile.id && !isStaff(env, user)) return err("not_found", 404);
    post.likes = post.likes || [];
    if (method === "PUT" && !post.likes.includes(profile.id)) post.likes.push(profile.id);
    if (method === "DELETE") post.likes = post.likes.filter(id => id !== profile.id);
    await kvPut(env, `post:${parts[1]}`, post);
    return json({ ok: true, likes: post.likes.length, liked: post.likes.includes(profile.id) });
  }
  if (parts[0] === "posts" && parts[1] && parts[2] === "comments" && method === "GET") {
    const post = await kvGet(env, `post:${parts[1]}`);
    if (!post) return err("not_found", 404);
    const me = await myProfile();
    if (post.status === "pending" && post.author !== me?.id && !isStaff(env, user)) return err("not_found", 404);
    const ids = (await kvGet(env, `comments:${parts[1]}`, [])) || [];
    const start = Math.max(0, Number(url.searchParams.get("cursor") || 0) || 0);
    const items = [];
    for (const id of ids.slice(start, start + 30)) {
      const c = await kvGet(env, `comment:${id}`);
      if (!c) continue;
      let replyName = null;
      if (c.replyTo) { const target = await kvGet(env, `comment:${c.replyTo}`); if (target) { const rp = await getProfile(env, target.author); replyName = rp?.username || null; } }
      items.push({ id: c.id, body: c.body, createdAt: c.createdAt, author: await publicProfile(env, await getProfile(env, c.author), me?.id || null), replyName, likes: (c.likes || []).length, liked: me ? (c.likes || []).includes(me.id) : false });
    }
    return json({ items, cursor: start + 30 < ids.length ? String(start + 30) : null });
  }
  if (parts[0] === "posts" && parts[1] && parts[2] === "comments" && method === "POST") {
    const profile = await myProfile();
    if (!profile) return err("profile_required");
    const post = await kvGet(env, `post:${parts[1]}`);
    if (!post) return err("not_found", 404);
    if (post.status === "pending" && post.author !== profile.id && !isStaff(env, user)) return err("not_found", 404);
    const text = String(body.body || "").trim();
    if (!text || text.length > 1000) return err("invalid_body");
    if (await hourlyLimited(env, request, "commentrl", 60)) return err("rate_limited", 429);
    const comment = { id: crypto.randomUUID(), postId: parts[1], author: profile.id, body: text, replyTo: body.replyTo || null, likes: [], createdAt: Date.now() };
    await kvPut(env, `comment:${comment.id}`, comment);
    const ids = (await kvGet(env, `comments:${parts[1]}`, [])) || [];
    ids.push(comment.id);
    await kvPut(env, `comments:${parts[1]}`, ids);
    if (comment.replyTo) {
      const target = await kvGet(env, `comment:${comment.replyTo}`);
      if (target && target.author !== profile.id) await notify(env, target.author, "reply", profile.username, parts[1]);
    } else if (post.author !== profile.id) {
      await notify(env, post.author, "comment", profile.username, parts[1]);
    }
    return json({ id: comment.id }, 201);
  }
  if (parts[0] === "comments" && parts[1] && parts[2] === "like" && (method === "PUT" || method === "DELETE")) {
    const profile = await myProfile();
    if (!profile) return err("profile_required");
    const comment = await kvGet(env, `comment:${parts[1]}`);
    if (!comment) return err("not_found", 404);
    comment.likes = comment.likes || [];
    if (method === "PUT" && !comment.likes.includes(profile.id)) comment.likes.push(profile.id);
    if (method === "DELETE") comment.likes = comment.likes.filter(id => id !== profile.id);
    await kvPut(env, `comment:${parts[1]}`, comment);
    return json({ ok: true, likes: comment.likes.length, liked: comment.likes.includes(profile.id) });
  }
  if (parts[0] === "comments" && parts[1] && method === "DELETE") {
    const profile = await myProfile();
    const comment = await kvGet(env, `comment:${parts[1]}`);
    if (!comment || !profile || (comment.author !== profile.id && !isStaff(env, user))) return err("not_found", 404);
    await env.COMMUNITY_KV.delete(`comment:${parts[1]}`);
    const ids = ((await kvGet(env, `comments:${comment.postId}`, [])) || []).filter(id => id !== parts[1]);
    await kvPut(env, `comments:${comment.postId}`, ids);
    return json({ ok: true });
  }

  if (parts[0] === "profiles" && parts.length === 1 && method === "GET") {
    const q = String(url.searchParams.get("q") || "").trim().toLowerCase().replace(/^@/, "");
    // Anti-scraping: search requires a signed-in account, a minimum query
    // length (no single-letter harvesting of every username), and is
    // rate-limited per account+IP.
    const me = await myProfile();
    if (!me) return err("unauthorized", 401);
    if (q.length < 2) return json({ items: [] });
    if (await hourlyLimited(env, request, "searchrl", 60, String(me.id).slice(0, 8))) return err("rate_limited", 429);
    const ids = (await kvGet(env, "profiles:index", [])) || [];
    const items = [];
    for (const pid of ids.slice(0, 1000)) {
      // One malformed/legacy profile must never fail the whole search.
      try {
        const profile = await getProfile(env, pid);
        if (!profile) continue;
        const uname = String(profile.username || "").toLowerCase();
        if (!uname.includes(q) && !String(profile.name || "").toLowerCase().includes(q)) continue;
        const shaped = await publicProfile(env, profile, me?.id || null, true);
        if (shaped) items.push(shaped);
      } catch { continue; }
      if (items.length >= 20) break;
    }
    return json({ items });
  }
  if (parts[0] === "profiles" && parts[1] && parts.length === 2 && method === "GET") {
    const me = await myProfile();
    const profile = await getProfile(env, parts[1]);
    if (!profile) return err("not_found", 404);
    return json(await publicProfile(env, profile, me?.id || null));
  }
  if (parts[0] === "profiles" && parts[1] && (parts[2] === "followers" || parts[2] === "following") && method === "GET") {
    if (await hourlyLimited(env, request, "followrl", 120)) return err("rate_limited", 429);
    const me = await myProfile();
    const follow = (await kvGet(env, `follow:${parts[1]}`, { followers: [], following: [] })) || { followers: [], following: [] };
    const ids = parts[2] === "followers" ? follow.followers : follow.following;
    const start = Math.max(0, Number(url.searchParams.get("cursor") || 0) || 0);
    const items = [];
    for (const id of ids.slice(start, start + 30)) items.push(await publicProfile(env, await getProfile(env, id), me?.id || null));
    return items.length ? json({ items: items.filter(Boolean), cursor: start + 30 < ids.length ? String(start + 30) : null }) : json({ items: [], cursor: null });
  }
  if (parts[0] === "profiles" && parts[1] && parts[2] === "follow" && (method === "PUT" || method === "DELETE")) {
    const profile = await myProfile();
    if (!profile) return err("profile_required");
    if (profile.id === parts[1]) return err("invalid_profile");
    const targetFollow = (await kvGet(env, `follow:${parts[1]}`, { followers: [], following: [] })) || { followers: [], following: [] };
    const mineFollow = (await kvGet(env, `follow:${profile.id}`, { followers: [], following: [] })) || { followers: [], following: [] };
    if (method === "PUT") {
      if (!targetFollow.followers.includes(profile.id)) targetFollow.followers.push(profile.id);
      if (!mineFollow.following.includes(parts[1])) mineFollow.following.push(parts[1]);
    } else {
      targetFollow.followers = targetFollow.followers.filter(id => id !== profile.id);
      mineFollow.following = mineFollow.following.filter(id => id !== parts[1]);
    }
    await kvPut(env, `follow:${parts[1]}`, targetFollow);
    await kvPut(env, `follow:${profile.id}`, mineFollow);
    return json({ profile: await publicProfile(env, await getProfile(env, parts[1]), profile.id) });
  }
  if (parts[0] === "profiles" && parts[1] && parts[2] === "block" && (method === "PUT" || method === "DELETE")) {
    const profile = await myProfile();
    if (!profile) return err("profile_required");
    let list = (await kvGet(env, `block:${profile.id}`, [])) || [];
    if (method === "PUT" && !list.includes(parts[1])) list.push(parts[1]);
    if (method === "DELETE") list = list.filter(id => id !== parts[1]);
    await kvPut(env, `block:${profile.id}`, list);
    return json({ profile: await publicProfile(env, await getProfile(env, parts[1]), profile.id) });
  }
  if (parts[0] === "profiles" && parts[1] && parts[2] === "verification" && method === "PUT") {
    if (!isStaff(env, user)) return err("unauthorized", 403);
    const target = await getProfile(env, parts[1]);
    if (!target) return err("not_found", 404);
    const badge = ["blue", "green", "gold", ""].includes(body.verification) ? body.verification : "";
    target.verification = badge;
    await kvPut(env, `profile:${target.id}`, target);
    return json({ profile: await publicProfile(env, target, target.id) });
  }

  if (parts[0] === "notifications" && parts.length === 1 && method === "GET") {
    const profile = await myProfile();
    if (!profile) return err("profile_required");
    if (url.searchParams.get("summary") === "1") {
      const list = (await kvGet(env, `notif:${profile.id}`, [])) || [];
      return json({ unread: list.filter(n => n.unread).length });
    }
    const list = (await kvGet(env, `notif:${profile.id}`, [])) || [];
    const start = Math.max(0, Number(url.searchParams.get("cursor") || 0) || 0);
    const unread = list.filter(n => n.unread).length;
    const through = list[0]?.createdAt || 0;
    return json({ items: list.slice(start, start + 30), cursor: start + 30 < list.length ? String(start + 30) : null, through, unread });
  }
  if (parts[0] === "notifications" && parts[1] === "read" && method === "PUT") {
    const profile = await myProfile();
    if (!profile) return err("profile_required");
    const through = Number(body.through || 0);
    const list = (await kvGet(env, `notif:${profile.id}`, [])) || [];
    for (const n of list) if (n.createdAt <= through) n.unread = false;
    await kvPut(env, `notif:${profile.id}`, list);
    return json({ ok: true });
  }
  if (parts[0] === "reports" && method === "POST") {
    if (!user) return err("unauthorized", 401);
    if (await hourlyLimited(env, request, "reportrl", 30, String(user.id).slice(0, 8))) return err("rate_limited", 429);
    const report = { id: crypto.randomUUID(), kind: clean(body.kind, 16), target: String(body.id || ""), reason: clean(body.reason, 32), details: clean(body.details, 500), by: user.id, createdAt: Date.now() };
    if (!["post", "comment", "user", "store", "mural"].includes(report.kind) || !UUID_RE.test(report.target)) return err("invalid_report");
    await kvPut(env, `report:${report.id}`, report);
    return json({ ok: true }, 201);
  }

  // Admin: profile search + icon badges (staff award preset/custom badges).
  if (parts[0] === "admin" && parts[1] === "profiles" && method === "GET") {
    if (!isAdmin(request, env) && !isStaff(env, user)) return err("unauthorized", 401);
    const q = String(url.searchParams.get("q") || "").trim().toLowerCase().replace(/^@/, "");
    const ids = (await kvGet(env, "profiles:index", [])) || [];
    const items = [];
    for (const pid of ids.slice(0, 1000)) {
      const p = await kvGet(env, `profile:${pid}`);
      if (!p) continue;
      if (!q || p.username.includes(q) || String(p.name || "").toLowerCase().includes(q)) items.push(await publicProfile(env, p, null));
      if (items.length >= 20) break;
    }
    return json({ items });
  }
  if (parts[0] === "admin" && parts[1] === "badges" && method === "PUT") {
    if (!isAdmin(request, env) && !isStaff(env, user)) return err("unauthorized", 401);
    const profile = await kvGet(env, `profile:${String(body.profileId || "")}`);
    if (!profile) return err("not_found", 404);
    const wanted = Array.isArray(body.badges) ? body.badges.filter(b => BADGE_KEYS.has(b)) : [];
    profile.badges = [...new Set(wanted)];
    if (body.customBadge !== undefined) {
      const cb = body.customBadge || null;
      if (cb) {
        const asset = await kvGet(env, `asset:${cb}`);
        if (!asset || asset.kind !== "badge" || (user && asset.owner !== user.id)) return err("invalid_file");
      }
      profile.customBadge = cb;
    }
    await kvPut(env, `profile:${profile.id}`, profile);
    return json({ profile: await publicProfile(env, profile, profile.id) });
  }

  // Admin: reports list + counts (staff session or admin token).
  if (parts[0] === "admin" && parts[1] === "reports" && method === "GET") {
    if (!isAdmin(request, env) && !isStaff(env, user)) return err("unauthorized", 401);
    const listed = await env.COMMUNITY_KV.list({ prefix: "report:", limit: 200 });
    const items = [];
    for (const k of listed.keys) {
      const r = await kvGet(env, k.name);
      if (r) items.push(r);
    }
    items.sort((a, b) => (b.createdAt || 0) - (a.createdAt || 0));
    const [userKeys, profileKeys] = await Promise.all([
      env.COMMUNITY_KV.list({ prefix: "user:", limit: 1000 }),
      env.COMMUNITY_KV.list({ prefix: "profile:", limit: 1000 }),
    ]);
    const postIds = (await kvGet(env, "posts:index", [])) || [];
    let pendingPosts = 0;
    for (const pid of postIds) { const p = await kvGet(env, `post:${pid}`); if (p && p.status === "pending") pendingPosts++; }
    const shelf = await readIndex(env).catch(() => []);
    return json({
      items, summary: {
        users: userKeys.keys.length, profiles: profileKeys.keys.length,
        posts: postIds.length, reports: items.length,
        pendingPresets: shelf.filter(e => e.status === "pending").length,
        pendingPosts,
      },
    });
  }

  // Admin: post review queue — approve pending posts or remove any post.
  if (parts[0] === "admin" && parts[1] === "posts" && method === "GET") {
    if (!isAdmin(request, env) && !isStaff(env, user)) return err("unauthorized", 401);
    const wantPending = url.searchParams.get("status") !== "published";
    const ids = (await kvGet(env, "posts:index", [])) || [];
    const items = [];
    for (const id of ids) {
      const p = await kvGet(env, `post:${id}`);
      if (!p) continue;
      if ((p.status === "pending") === wantPending) items.push(await publicPost(env, p, null));
      if (items.length >= 100) break;
    }
    return json({ items });
  }
  if (parts[0] === "admin" && parts[1] === "posts" && parts[2] && parts[3] === "approve" && method === "PUT") {
    if (!isAdmin(request, env) && !isStaff(env, user)) return err("unauthorized", 401);
    const post = await kvGet(env, `post:${parts[2]}`);
    if (!post) return err("not_found", 404);
    post.status = "published";
    await kvPut(env, `post:${parts[2]}`, post);
    await bumpFeed(env);
    await notify(env, post.author, "post_approved", "", post.id);
    return json({ ok: true });
  }
  if (parts[0] === "admin" && parts[1] === "posts" && parts[2] && parts[3] === "pin" && method === "PUT") {
    if (!isAdmin(request, env) && !isStaff(env, user)) return err("unauthorized", 401);
    const post = await kvGet(env, `post:${parts[2]}`);
    if (!post) return err("not_found", 404);
    if (body.pinned) post.pinnedAt = Date.now(); else delete post.pinnedAt;
    await kvPut(env, `post:${parts[2]}`, post);
    await bumpFeed(env);
    return json({ ok: true, pinned: !!post.pinnedAt });
  }
  if (parts[0] === "admin" && parts[1] === "posts" && parts[2] && method === "DELETE") {
    if (!isAdmin(request, env) && !isStaff(env, user)) return err("unauthorized", 401);
    if (!(await deletePostEverywhere(env, parts[2]))) return err("not_found", 404);
    return json({ ok: true });
  }

  // Admin: announcements broadcast (admin token or staff session).
  if (parts[0] === "admin" && parts[1] === "aviso" && method === "POST") {
    if (!isAdmin(request, env) && !isStaff(env, user)) return err("unauthorized", 401);
    const now = Date.now();
    // Stamp when each announcement was made (older clients send none), so
    // the app can show its date; keep the original stamp on re-publishes.
    const avisos = (Array.isArray(body.avisos) ? body.avisos.slice(0, 3) : []).map((a) => ({
      ...a,
      time: Number(a && a.time) > 0 ? Number(a.time) : now,
    }));
    await kvPut(env, "aviso", { avisos });
    return json({ ok: true });
  }

  return err("not_found", 404);
}

async function avisoResponse(env) {
  const stored = (await kvGet(env, "aviso", { avisos: [] })) || { avisos: [] };
  return json(stored);
}

export default {
  async fetch(request, env) {
    try {
      const url = new URL(request.url);
      if (url.pathname === "/aviso" && request.method === "GET") return avisoResponse(env);
      if (url.pathname.startsWith("/api/auth/")) {
        if (request.method === "OPTIONS") return new Response(null, { status: 204, headers: cors });
        return authApi(request, env, url);
      }
      if (url.pathname.startsWith("/api/community")) {
        if (request.method === "OPTIONS") return new Response(null, { status: 204, headers: cors });
        return communityApi(request, env, url);
      }
      if (url.pathname.startsWith("/api/")) return api(request, env, url);
      return json({ name: "Ruschtt community", ok: true });
    } catch (e) {
      // Never leak an HTML error page to the app — always the JSON contract.
      console.error("ruschtt worker error", e);
      return err("server_error", 500);
    }
  },
};
