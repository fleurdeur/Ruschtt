# Schnitt Collab Relay (free internet rooms)

LAN collab works phone-to-phone with no server. For internet rooms, deploy
this tiny Cloudflare Worker once (free tier); it only forwards WebSocket
frames inside a room — project authority, roles and media checks all happen
in the host phone.

```sh
cd server/collab-relay
npx wrangler login
npx wrangler deploy
```

Wrangler prints a `*.workers.dev` URL. In Schnitt's Collab panel, host a
room and replace the LAN address with:

```
wss://schnitt-collab.<you>.workers.dev/collab?room=YOURCODE
```

Guests paste the same link. Anyone holding the link can join (the host
sides them as Editor by default; flip them to Viewer in the panel).

Notes:

- Room codes are the only secret. Rotating the code cuts everyone off.
- Media files sync peer-to-host by content hash; large videos take as long
  as the link allows (chunks stream, nothing buffers whole in RAM).
- The relay stores nothing. Rooms disappear when the last peer leaves.
