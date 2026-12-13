# Schnitt upscale server

Self-hosted GPU video upscaler for Schnitt's cloud upscale option. Runs on any
Linux/Windows GPU host (VPS with GPU, home GPU box, …). No framework: Python
stdlib HTTP server + ffmpeg + ONNX Runtime.

## Deploy

```sh
# requirements: ffmpeg + ffprobe on PATH, Python 3.10+
pip install -r requirements.txt          # onnxruntime-gpu for CUDA hosts
TOKEN=choose-a-secret PORT=8080 python server.py
```

- `TOKEN` (recommended): clients must send `Authorization: Bearer <TOKEN>`.
- `UPSCALE_MODEL` / `UPSCALE_MODEL_URL`: path/URL of a Real-ESRGAN x4 ONNX
  checkpoint (place an ONNX export of Real-ESRGAN-x4plus at `models/realesr-onnx.onnx`,
  or set `UPSCALE_MODEL_URL` to a direct .onnx link — it downloads on first job).
  Without a model the server falls back to a lanczos scale so jobs still finish,
  but that is a plain resize, not neural quality: for Wink-style results the
  model file is required. Frames are processed in feather-blended tiles, so
  large inputs neither OOM nor show seams.
- `DATA_DIR`: job storage (default `./data`).

## API

| Route | Description |
| --- | --- |
| `POST /jobs` | Raw video body. Headers: `X-Filename`, `X-Scale: 2\|4`, optional `X-Target-Height`. Returns `{"id","state":"queued"}`. |
| `GET /jobs/<id>` | `{"state","progress","error","engine"}` — poll until `done`/`failed`. |
| `GET /jobs/<id>/result` | The upscaled MP4 (H.264, faststart, original audio copied). |
| `GET /health` | Liveness + busy/queue length. |

One job runs at a time; further uploads queue. Point Schnitt at this server
(Community → Library/Settings → upscale server URL + token) and cloud upscale
jobs upload, poll progress, and download the result back into the project.

## Notes

- Frame extraction is PNG-based: a 10-minute 1080p job needs tens of GB of
  scratch space in `DATA_DIR` — size the disk accordingly or lower `X-Scale`.
- The converter service (other formats → Schnitt) runs on-device in the app,
  so no server is needed for imports.
