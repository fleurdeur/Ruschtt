// Schnitt Collab Relay — one-room WebSocket forwarder on Cloudflare Workers.
//
// Free tier is enough: Durable Objects hibernation keeps idle rooms cheap,
// and rooms vanish when the last socket closes. The relay is deliberately
// dumb: it forwards opaque text frames inside a room. All authority (roles,
// revisions, media) lives in the host phone's CollabSession, so a hostile
// room member can only spam their own room.
//
// Deploy (once, free):
//   cd server/collab-relay
//   npm i -g wrangler        (or: npx wrangler)
//   wrangler login
//   wrangler deploy
// Wrangler prints your workers.dev URL, e.g.
//   wss://schnitt-collab.<you>.workers.dev/collab?room=XXXX
// Paste that URL (with your room code) into Schnitt's Collab panel instead
// of a LAN address. Keep the room code secret-ish: anyone with the full
// link can join the room (as Editor until the host changes them).

const MAX_MESSAGE_BYTES = 4 * 1024 * 1024;
const MAX_PEERS = 32;
const RATE_PER_MINUTE = 4000; // app messages are signed + revision-checked by the host phone

export class CollabRoom {
  constructor(ctx, env) {
    this.ctx = ctx;
    this.env = env;
    this.buckets = new Map(); // ws -> { tokens, at }
  }

  allow(ws) {
    const now = Date.now();
    let bucket = this.buckets.get(ws);
    if (!bucket || now - bucket.at > 60_000) {
      bucket = { tokens: RATE_PER_MINUTE, at: now };
      this.buckets.set(ws, bucket);
    }
    if (bucket.tokens <= 0) return false;
    bucket.tokens -= 1;
    return true;
  }

  async fetch(request) {
    if (this.ctx.getWebSockets().length >= MAX_PEERS) {
      return new Response("Room full", { status: 503 });
    }
    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);
    this.ctx.acceptWebSocket(server);
    return new Response(null, { status: 101, webSocket: client });
  }

  async webSocketMessage(ws, message) {
    if (typeof message !== "string") return;
    if (message.length > MAX_MESSAGE_BYTES) return;
    if (!this.allow(ws)) return;
    for (const peer of this.ctx.getWebSockets()) {
      if (peer !== ws) {
        try { peer.send(message); } catch (e) { /* peer died mid-send */ }
      }
    }
  }

  async webSocketClose(ws, code, reason) {
    this.buckets.delete(ws);
    try { ws.close(code, reason); } catch (e) { /* already gone */ }
  }
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (url.pathname !== "/collab") {
      return new Response("Schnitt Collab Relay\nUse /collab?room=YOURCODE with a WebSocket client.\n", {
        status: 200,
        headers: { "content-type": "text/plain" },
      });
    }
    if (request.headers.get("Upgrade")?.toLowerCase() !== "websocket") {
      return new Response("WebSocket upgrade required", { status: 426 });
    }
    const room = (url.searchParams.get("room") || "").trim();
    if (!room) return new Response("Missing ?room=CODE", { status: 400 });
    const id = env.ROOMS.idFromName(room);
    const stub = env.ROOMS.get(id);
    return stub.fetch(request);
  },
};
