import os
import subprocess
import sys

bench = sys.argv[1]
work = sys.argv[2]
os.makedirs(work, exist_ok=True)
ffmpeg = os.environ.get("FFMPEG", "ffmpeg")


def run(cmd):
    return subprocess.run(cmd, capture_output=True, text=True)


def make(source, size, frames, path):
    if os.path.exists(path):
        return
    r = run([ffmpeg, "-hide_banner", "-loglevel", "error", "-y", "-f", "lavfi", "-i", source, "-s", size,
             "-frames:v", str(frames), "-pix_fmt", "yuv420p", "-f", "rawvideo", path])
    if r.returncode:
        raise SystemExit(r.stderr)


def exact(name, source, size, frames, extra):
    clip = os.path.join(work, f"{name}_{size}_{frames}.yuv")
    make(source, size, frames, clip)
    out = os.path.join(work, "out.264")
    rec = os.path.join(work, "rec.yuv")
    dec = os.path.join(work, "dec.yuv")
    r = run([bench, clip, size, out, "--recon", rec] + extra)
    if r.returncode:
        return f"FAIL encode {r.stderr.strip()}"
    r = run([ffmpeg, "-hide_banner", "-loglevel", "error", "-y", "-i", out, "-f", "rawvideo", "-pix_fmt", "yuv420p", dec])
    if r.returncode:
        return f"FAIL decode {r.stderr.strip()[:200]}"
    a = open(rec, "rb").read()
    b = open(dec, "rb").read()
    w, h = map(int, size.split("x"))
    fs = w * h * 3 // 2
    if len(a) != len(b):
        return f"FAIL frames {len(a) // fs} vs {len(b) // fs}"
    for i in range(len(a) // fs):
        if a[i * fs:(i + 1) * fs] != b[i * fs:(i + 1) * fs]:
            return f"FAIL frame {i}"
    return "OK"


cases = []
for size in ["16x16", "32x18", "48x32", "176x144", "200x120", "320x240", "642x362", "1280x720"]:
    for qp in ["8", "30", "45"]:
        cases.append(("testsrc2", f"testsrc2=size={size}:rate=30", size, 8, ["--qp", qp, "--key", "5"]))
cases.append(("mandel", "mandelbrot=size=640x360:rate=30", "640x360", 10, ["--qp", "22"]))
cases.append(("life", "life=size=320x240:rate=30:mold=10:ratio=0.5", "320x240", 10, ["--qp", "28"]))
cases.append(("noise", "testsrc2=size=640x360:rate=30,noise=alls=30:allf=t", "640x360", 6, ["--qp", "20"]))
cases.append(("noise", "testsrc2=size=640x360:rate=30,noise=alls=30:allf=t", "640x360", 6, ["--qp", "0"]))
cases.append(("noise", "testsrc2=size=640x360:rate=30,noise=alls=30:allf=t", "640x360", 6, ["--qp", "51"]))
cases.append(("pan", "testsrc2=size=1920x1080:rate=30,scroll=h=0.003:v=0.002,crop=1280:720:7:3", "1280x720", 12, ["--qp", "26"]))
cases.append(("abr", "testsrc2=size=640x360:rate=30,noise=alls=8:allf=t", "640x360", 40, ["--bitrate", "800000", "--key", "15", "--threads", "4"]))
cases.append(("abr", "mandelbrot=size=642x362:rate=30", "642x362", 40, ["--bitrate", "300000", "--key", "8", "--threads", "8"]))
cases.append(("abr", "testsrc2=size=1280x720:rate=30", "1280x720", 30, ["--bitrate", "6000000", "--key", "30", "--threads", "3"]))
cases.append(("abr", "life=size=320x240:rate=30:mold=10:ratio=0.5", "320x240", 30, ["--bitrate", "200000", "--key", "1"]))
if len(sys.argv) > 3:
    cases = [c for c in cases if c[0] == sys.argv[3]]
failed = 0
for name, source, size, frames, extra in cases:
    result = exact(name, source, size, frames, extra)
    if not result.startswith("OK"):
        print(f"{result:6} {name} {size} {' '.join(extra)}", flush=True)
        failed += 1
print(f"{len(cases) - failed} of {len(cases)} streams match")
sys.exit(1 if failed else 0)
