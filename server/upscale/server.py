#!/usr/bin/env python3
"""Schnitt upscale server — self-hostable GPU video upscaler.

Stdlib HTTP server (no framework needed):
  POST /jobs            upload a video (raw body), headers:
                          X-Filename, X-Scale (2|4), X-Target-Height (optional)
                          Authorization: Bearer <TOKEN>   (if TOKEN set)
                          -> {"id": ..., "state": "queued"}
  GET  /jobs/<id>       -> {"id", "state", "progress", "error"}
  GET  /jobs/<id>/result  download the upscaled .mp4 when done
  GET  /health          -> {"ok": true, "busy": bool}

Pipeline per job: ffmpeg extracts frames -> ONNX upscaler per frame
(Real-ESRGAN ncnn/onnx checkpoint in $UPSCALE_MODEL, downloaded from
$UPSCALE_MODEL_URL when missing) -> ffmpeg encodes H.264 + copies audio.
If no model file is available the server falls back to a high-quality
lanczos scale so jobs still complete. One job runs at a time; the rest
wait in the queue (state "queued").

Env: PORT (8080), TOKEN, DATA_DIR (./data), UPSCALE_MODEL, UPSCALE_MODEL_URL,
     FFMPEG (ffmpeg), TILE (frame tile px for the model, 0 = whole frame).
"""
import json
import os
import re
import shutil
import subprocess
import sys
import threading
import time
import urllib.request
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

PORT = int(os.environ.get("PORT", "8080"))
TOKEN = os.environ.get("TOKEN", "")
DATA = Path(os.environ.get("DATA_DIR", "data"))
DATA.mkdir(parents=True, exist_ok=True)
JOBS = DATA / "jobs"
JOBS.mkdir(parents=True, exist_ok=True)
FFMPEG = shutil.which(os.environ.get("FFMPEG", "ffmpeg")) or "ffmpeg"
FFPROBE = shutil.which("ffprobe") or "ffprobe"
MODEL = Path(os.environ.get("UPSCALE_MODEL", "models/realesr-onnx.onnx"))
MODEL_URL = os.environ.get("UPSCALE_MODEL_URL", "")
TILE = int(os.environ.get("TILE", "512"))

lock = threading.Lock()
state = {"busy": False, "queue": []}
jobs: dict[str, dict] = {}


def log(*args):
    print(time.strftime("%H:%M:%S"), *args, flush=True)


def ensure_model() -> Path | None:
    if MODEL.is_file() and MODEL.stat().st_size > 1024 * 1024:
        return MODEL
    if not MODEL_URL:
        return None
    try:
        MODEL.parent.mkdir(parents=True, exist_ok=True)
        log("downloading upscale model ->", MODEL)
        urllib.request.urlretrieve(MODEL_URL, MODEL)
        return MODEL if MODEL.stat().st_size > 1024 * 1024 else None
    except Exception as e:  # noqa: BLE001
        log("model download failed, using lanczos fallback:", e)
        return None


def probe(path: Path) -> dict:
    out = subprocess.run(
        [FFPROBE, "-v", "error", "-show_entries",
         "stream=width,height,r_frame_rate,nb_frames,codec_type:dura"
         "tion", "-of", "json", str(path)],
        capture_output=True, text=True, timeout=120,
    )
    info = json.loads(out.stdout or "{}")
    video = next((s for s in info.get("streams", []) if s.get("codec_type") == "video"), {})
    fps = 30.0
    rate = str(video.get("r_frame_rate", "30/1"))
    if "/" in rate:
        num, den = rate.split("/", 1)
        fps = float(num) / max(1.0, float(den))
    return {
        "width": int(video.get("width", 0)),
        "height": int(video.get("height", 0)),
        "fps": fps,
        "has_audio": any(s.get("codec_type") == "audio" for s in info.get("streams", [])),
    }


def _probe_model(session, inp):
    """Detect the model's upscale factor and output range with one tiny run."""
    import numpy as np

    grid = np.linspace(0, 1, 16 * 16, dtype=np.float32).reshape(1, 1, 16, 16)
    probe = np.concatenate([grid, grid, grid], axis=1)
    out = session.run(None, {inp: probe})[0]
    scale = max(1, int(round(out.shape[-1] / 16)))
    remap = bool(out.min() < -0.05)  # model works in [-1, 1], not [0, 1]
    return scale, remap


def _run_model(session, inp, arr_hwc, model_scale, remap):
    import numpy as np

    arr = arr_hwc.transpose(2, 0, 1)[None].astype(np.float32)
    h, w = arr.shape[2], arr.shape[3]
    ph, pw = (-h) % 4, (-w) % 4
    if ph or pw:
        arr = np.pad(arr, ((0, 0), (0, 0), (0, ph), (0, pw)), mode="reflect")
    out = session.run(None, {inp: arr})[0][0].transpose(1, 2, 0)
    out = out[: h * model_scale, : w * model_scale]
    if remap:
        out = (out + 1.0) / 2.0
    return np.clip(out, 0, 1)


def _upscale_frame(session, inp, img, model_scale, remap):
    """Neural upscale one frame. Large frames run in feather-blended tiles
    so a 4K frame neither OOMs the GPU nor shows tile seams."""
    import numpy as np

    arr = np.asarray(img).astype(np.float32) / 255.0
    h, w = arr.shape[:2]
    if max(h, w) <= TILE:
        return _run_model(session, inp, arr, model_scale, remap)
    overlap = 32
    step = max(32, TILE - overlap)
    out = np.zeros((h * model_scale, w * model_scale, 3), dtype=np.float32)
    weight = np.zeros((h * model_scale, w * model_scale, 1), dtype=np.float32)
    ys = list(range(0, h, step))
    xs = list(range(0, w, step))
    if ys[-1] + TILE < h:
        ys.append(h - TILE)
    if xs[-1] + TILE < w:
        xs.append(w - TILE)
    for ty in ys:
        for tx in xs:
            th = min(TILE, h - ty)
            tw = min(TILE, w - tx)
            tile = arr[ty:ty + th, tx:tx + tw]
            up = _run_model(session, inp, tile, model_scale, remap)
            uh, uw = up.shape[:2]
            oy, ox = ty * model_scale, tx * model_scale
            fade = max(1, overlap * model_scale)

            def axis_weights(length, at_start, at_end):
                idx = np.arange(length, dtype=np.float32)
                dist = np.full(length, 1e9, dtype=np.float32)
                if not at_start:
                    dist = np.minimum(dist, idx)
                if not at_end:
                    dist = np.minimum(dist, length - 1 - idx)
                return np.clip((dist + 1) / (fade + 1), 0.0, 1.0).astype(np.float32)

            wy = axis_weights(uh, ty == 0, ty + th >= h)
            wx = axis_weights(uw, tx == 0, tx + tw >= w)
            wgt = (wy[:, None] * wx[None, :])[:, :, None]
            out[oy:oy + uh, ox:ox + uw] += up * wgt
            weight[oy:oy + uh, ox:ox + uw] += wgt
    return out / np.maximum(weight, 1e-6)


def run_upscale(job: dict, src: Path, dst: Path) -> None:
    info = probe(src)
    scale = job["scale"]
    target_height = job.get("target_height") or 0
    work = src.parent / "frames"
    audio = src.parent / "audio.m4a"
    frames_dir = work / "in"
    frames_dir.mkdir(parents=True, exist_ok=True)
    try:
        subprocess.run(
            [FFMPEG, "-y", "-v", "error", "-i", str(src),
             "-vsync", "0", str(frames_dir / "f%06d.png")],
            check=True, timeout=3600,
        )
        frames = sorted(p for p in frames_dir.glob("*.png"))
        if not frames:
            raise RuntimeError("no frames decoded")
        total = len(frames)
        model = ensure_model()
        session = None
        if model is not None:
            try:
                import onnxruntime as ort  # type: ignore

                providers = ort.get_available_providers()
                session = ort.InferenceSession(str(model), providers=providers)
                job["engine"] = "onnx:" + ",".join(providers[:1])
            except Exception as e:  # noqa: BLE001
                log("onnx unavailable, lanczos fallback:", e)
                session = None
        if session is not None:
            import numpy as np
            from PIL import Image  # type: ignore

            inp = session.get_inputs()[0].name
            model_scale, remap = _probe_model(session, inp)
            log("model scale", model_scale, "remap[-1,1]", remap)
            if model_scale < scale:
                log(f"note: model is x{model_scale}, requested x{scale}")
            for idx, frame in enumerate(frames):
                img = Image.open(frame).convert("RGB")
                arr = _upscale_frame(session, inp, img, model_scale, remap)
                out = (np.clip(arr, 0, 1) * 255).astype("uint8")
                result = Image.fromarray(out)
                if target_height and result.height != target_height:
                    result = result.resize(
                        (max(2, round(result.width * target_height / result.height)), target_height),
                        Image.LANCZOS,
                    )
                result.save(frame)
                job["progress"] = int(100 * (idx + 1) / total)
        else:
            job["engine"] = "lanczos"
            out_dir = work / "out"
            out_dir.mkdir(exist_ok=True)
            vf = (f"scale=-2:{target_height}:flags=lanczos" if target_height
                  else f"scale=iw*{scale}:ih*{scale}:flags=lanczos")
            subprocess.run(
                [FFMPEG, "-y", "-v", "error", "-i", str(src), "-vf", vf,
                 "-vsync", "0", str(out_dir / "f%06d.png")],
                check=True, timeout=3600,
            )
            shutil.rmtree(frames_dir)
            shutil.move(str(out_dir), str(frames_dir))
        out_frames = sorted(p for p in frames_dir.glob("*.png"))
        cmd = [FFMPEG, "-y", "-v", "error", "-framerate", str(info["fps"]),
               "-i", str(frames_dir / "f%06d.png")]
        if info["has_audio"]:
            subprocess.run([FFMPEG, "-y", "-v", "error", "-i", str(src),
                            "-vn", "-c:a", "copy", str(audio)],
                           check=True, timeout=600)
            cmd += ["-i", str(audio), "-map", "0:v", "-map", "1:a", "-shortest"]
        cmd += ["-c:v", "libx264", "-pix_fmt", "yuv420p", "-crf", "16",
                "-preset", "slow", "-movflags", "+faststart", str(dst)]
        subprocess.run(cmd, check=True, timeout=3600)
    finally:
        shutil.rmtree(work, ignore_errors=True)
        audio.unlink(missing_ok=True)


def worker():
    while True:
        with lock:
            if not state["queue"]:
                state["busy"] = False
                time.sleep(0.5)
                continue
            job_id = state["queue"].pop(0)
            state["busy"] = True
        job = jobs[job_id]
        job["state"] = "running"
        job["progress"] = 0
        src = JOBS / job_id / "input"
        dst = JOBS / job_id / "result.mp4"
        try:
            run_upscale(job, src, dst)
            job["state"] = "done"
            job["progress"] = 100
        except Exception as e:  # noqa: BLE001
            job["state"] = "failed"
            job["error"] = str(e)[:400]
        log("job", job_id, job["state"])


class Handler(BaseHTTPRequestHandler):
    def log_message(self, fmt, *args):  # keep stdout tidy
        log(self.address_string(), fmt % args)

    def _send(self, code, body, ctype="application/json"):
        data = body if isinstance(body, bytes) else json.dumps(body).encode()
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def _authorized(self):
        if not TOKEN:
            return True
        return self.headers.get("Authorization", "") == f"Bearer {TOKEN}"

    def do_GET(self):
        path = self.path.split("?", 1)[0]
        if path == "/health":
            self._send(200, {"ok": True, "busy": state["busy"], "queued": len(state["queue"])})
            return
        m = re.fullmatch(r"/jobs/([0-9a-f]{32})/result", path)
        if m:
            f = JOBS / m.group(1) / "result.mp4"
            if f.is_file():
                self._send(200, f.read_bytes(), "video/mp4")
            else:
                self._send(404, {"error": "not ready"})
            return
        m = re.fullmatch(r"/jobs/([0-9a-f]{32})", path)
        if m and m.group(1) in jobs:
            j = jobs[m.group(1)]
            self._send(200, {k: j.get(k) for k in ("id", "state", "progress", "error", "engine")})
            return
        self._send(404, {"error": "not found"})

    def do_POST(self):
        if self.path.split("?", 1)[0] != "/jobs":
            self._send(404, {"error": "not found"})
            return
        if not self._authorized():
            self._send(401, {"error": "unauthorized"})
            return
        length = int(self.headers.get("Content-Length", "0") or 0)
        if length <= 0 or length > 4 * 1024 * 1024 * 1024:
            self._send(400, {"error": "bad upload size"})
            return
        job_id = uuid.uuid4().hex
        folder = JOBS / job_id
        folder.mkdir(parents=True)
        src = folder / "input"
        remaining = length
        with open(src, "wb") as f:
            while remaining > 0:
                chunk = self.rfile.read(min(1024 * 1024, remaining))
                if not chunk:
                    break
                f.write(chunk)
                remaining -= len(chunk)
        try:
            scale = int(self.headers.get("X-Scale", "4"))
        except ValueError:
            scale = 4
        try:
            target_height = int(self.headers.get("X-Target-Height", "0") or 0)
        except ValueError:
            target_height = 0
        jobs[job_id] = {
            "id": job_id, "state": "queued", "progress": 0, "error": None,
            "engine": None, "scale": max(1, min(scale, 4)), "target_height": target_height,
        }
        with lock:
            state["queue"].append(job_id)
        log("queued", job_id, "bytes", length)
        self._send(202, {"id": job_id, "state": "queued"})


if __name__ == "__main__":
    threading.Thread(target=worker, daemon=True).start()
    log(f"schnit-upscale listening on :{PORT} (ffmpeg={FFMPEG}, token={'on' if TOKEN else 'off'})")
    ThreadingHTTPServer(("0.0.0.0", PORT), Handler).serve_forever()
