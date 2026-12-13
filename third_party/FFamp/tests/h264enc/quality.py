import json
import os
import re
import subprocess
import sys
import time

import numpy as np

bench = os.environ.get("BENCH", "../build/h264enc_bench")
work = os.environ.get("WORK", "out/h264enc_quality")
os.makedirs(work, exist_ok=True)
ffmpeg = os.environ.get("FFMPEG", "ffmpeg")

clips = {
    "testsrc2": ("lavfi", "testsrc2=size={s}:rate=30"),
    "noise": ("lavfi", "testsrc2=size={s}:rate=30,noise=alls=12:allf=t+u"),
    "mandelbrot": ("lavfi", "mandelbrot=size={s}:rate=30"),
    "life": ("lavfi", "life=size={s}:rate=30:mold=10:ratio=0.3:death_color=#202060:life_color=#e0c040"),
    "perlin": ("lavfi", "perlin=size={s}:rate=30:octaves=6:persistence=0.6:xscale=3:yscale=3:tscale=0.4:random_mode=ken,scroll=h=0.0015:v=0.001,noise=alls=6:allf=t"),
    "motion": ("file", os.environ.get("MOTION_CLIP", "")),
}


def run(cmd, **kw):
    return subprocess.run(cmd, capture_output=True, text=True, **kw)


def source(name, size, frames):
    path = os.path.join(work, f"{name}_{size}_{frames}.yuv")
    if os.path.exists(path):
        return path
    kind, spec = clips[name]
    if kind == "lavfi":
        args = ["-f", "lavfi", "-i", spec.format(s=size)]
    else:
        args = ["-stream_loop", "-1", "-i", spec, "-vf", f"scale={size.replace('x', ':')}:flags=bicubic"]
    r = run([ffmpeg, "-hide_banner", "-loglevel", "error", "-y"] + args + ["-frames:v", str(frames), "-pix_fmt", "yuv420p", "-f", "rawvideo", path])
    if r.returncode:
        raise SystemExit(r.stderr)
    return path


def measure(yuv, size, coded):
    decoded = os.path.join(work, "decoded.yuv")
    r = run([ffmpeg, "-hide_banner", "-loglevel", "error", "-y", "-i", coded, "-f", "rawvideo", "-pix_fmt", "yuv420p", decoded])
    if r.returncode:
        raise SystemExit(r.stderr)
    r = run([ffmpeg, "-hide_banner", "-s", size, "-pix_fmt", "yuv420p", "-f", "rawvideo", "-i", decoded, "-s", size, "-pix_fmt", "yuv420p", "-f", "rawvideo", "-i", yuv,
             "-lavfi", "[0:v][1:v]psnr;[0:v][1:v]ssim", "-f", "null", "-"])
    psnr = float(re.search(r"PSNR y:([\d.]+|inf)", r.stderr).group(1).replace("inf", "99"))
    ssim = float(re.search(r"SSIM Y:([\d.]+)", r.stderr).group(1))
    return psnr, ssim


def frames_of(yuv, size):
    w, h = map(int, size.split("x"))
    return os.path.getsize(yuv) // (w * h * 3 // 2)


def ours(yuv, size, fps, extra):
    out = os.path.join(work, "ours.264")
    begin = time.time()
    r = run([bench, yuv, size, out, "--fps", str(fps)] + extra)
    elapsed = time.time() - begin
    if r.returncode:
        raise SystemExit(r.stderr)
    m = re.search(r"encode_fps ([\d.]+)", r.stderr)
    n = frames_of(yuv, size)
    kbps = os.path.getsize(out) * 8 * fps / n / 1000
    psnr, ssim = measure(yuv, size, out)
    return {"kbps": kbps, "psnr": psnr, "ssim": ssim, "fps": float(m.group(1)) if m else n / elapsed}


def x264(yuv, size, fps, kbps, threads=None, qp=None):
    out = os.path.join(work, "x264.mp4")
    rate = ["-qp", str(qp)] if qp is not None else ["-b:v", f"{kbps}k", "-maxrate", f"{kbps}k", "-bufsize", f"{2 * kbps}k"]
    cmd = [ffmpeg, "-hide_banner", "-loglevel", "error", "-y", "-s", size, "-pix_fmt", "yuv420p", "-r", str(fps), "-f", "rawvideo", "-i", yuv,
           "-c:v", "libx264", "-preset", "veryfast", "-bf", "0"] + rate + ["-g", str(int(fps)), "-profile:v", "high"]
    if threads:
        cmd += ["-threads", str(threads)]
    begin = time.time()
    r = run(cmd + [out])
    elapsed = time.time() - begin
    if r.returncode:
        raise SystemExit(r.stderr)
    n = frames_of(yuv, size)
    real = os.path.getsize(out) * 8 * fps / n / 1000
    psnr, ssim = measure(yuv, size, out)
    return {"kbps": real, "psnr": psnr, "ssim": ssim, "fps": n / elapsed}


def bdrate(a, b, key="psnr"):
    ra = np.log([p["kbps"] for p in a])
    rb = np.log([p["kbps"] for p in b])
    qa = np.array([p[key] for p in a])
    qb = np.array([p[key] for p in b])
    if np.any(np.diff(qa[np.argsort(ra)]) <= 0) or np.any(np.diff(qb[np.argsort(rb)]) <= 0):
        return float("nan")
    if key == "ssim":
        qa = -10 * np.log10(1 - qa)
        qb = -10 * np.log10(1 - qb)
    lo, hi = max(qa.min(), qb.min()), min(qa.max(), qb.max())
    if lo >= hi:
        return float("nan")
    pa = np.polyfit(qa, ra, min(3, len(qa) - 1))
    pb = np.polyfit(qb, rb, min(3, len(qb) - 1))
    ia = np.polyval(np.polyint(pa), hi) - np.polyval(np.polyint(pa), lo)
    ib = np.polyval(np.polyint(pb), hi) - np.polyval(np.polyint(pb), lo)
    return (np.exp((ib - ia) / (hi - lo)) - 1) * 100


def main():
    mode = sys.argv[1]
    names = sys.argv[2].split(",")
    size = sys.argv[3]
    frames = int(sys.argv[4])
    fps = 30
    extra = sys.argv[5:]
    report = []
    for name in names:
        yuv = source(name, size, frames)
        if mode == "cqp":
            mine = [ours(yuv, size, fps, ["--qp", str(q), "--key", str(fps)] + extra) for q in (22, 27, 32, 37)]
            ref = [x264(yuv, size, fps, 0, qp=q) for q in (22, 27, 32, 37)]
        else:
            rates = [int(x) for x in mode.split(":")[1:]]
            mine = [ours(yuv, size, fps, ["--bitrate", str(r * 1000), "--key", str(fps)] + extra) for r in rates]
            ref = [x264(yuv, size, fps, r) for r in rates]
        bd = bdrate(ref, mine)
        bds = bdrate(ref, mine, "ssim")
        report.append({"clip": name, "size": size, "ours": mine, "x264": ref, "bd_psnr": bd, "bd_ssim": bds})
        print(f"{name:11} {size} BD-rate psnr {bd:+6.1f}% ssim {bds:+6.1f}%", flush=True)
        for a, b in zip(mine, ref):
            print(f"    ours {a['kbps']:8.0f}k {a['psnr']:6.2f} {a['ssim']:.4f} {a['fps']:7.1f}fps | x264 {b['kbps']:8.0f}k {b['psnr']:6.2f} {b['ssim']:.4f} {b['fps']:7.1f}fps", flush=True)
    with open(os.path.join(work, "last.json"), "w") as f:
        json.dump(report, f, indent=1)


main()
