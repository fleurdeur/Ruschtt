import hashlib
import json
import os
import re
import subprocess
import sys

ffmpeg = os.environ.get("FFMPEG", "ffmpeg")
ffprobe = os.environ.get("FFPROBE", "ffprobe")
bench = "../build/h264enc_bench"
ffamp = "../build/ffamp.exe" if os.name == "nt" or os.path.exists("../build/ffamp.exe") else "../build/ffamp"
work = os.path.join("out", "h264enc")
os.makedirs(work, exist_ok=True)


def run(cmd, **kw):
    return subprocess.run(cmd, capture_output=True, **kw)


def clip(name, source, size, frames):
    path = os.path.join(work, f"{name}_{size}_{frames}.yuv")
    if not os.path.exists(path):
        r = run([ffmpeg, "-nostdin", "-hide_banner", "-v", "error", "-y", "-f", "lavfi", "-i", source.format(s=size), "-frames:v", str(frames),
                 "-pix_fmt", "yuv420p", "-f", "rawvideo", path])
        if r.returncode:
            raise SystemExit(r.stderr.decode())
    return path


def encode(yuv, size, out, extra):
    r = run([bench, yuv, size, out] + extra)
    if r.returncode:
        raise SystemExit(r.stderr.decode())
    return r.stderr.decode()


def digest(path):
    return hashlib.md5(open(path, "rb").read()).hexdigest()


def threads():
    yuv = clip("noise", "testsrc2=size={s}:rate=30,noise=alls=10:allf=t", "640x360", 48)
    out = os.path.join(work, "threads.264")
    for count in ("1", "2", "8"):
        seen = set()
        for _ in range(3):
            encode(yuv, "640x360", out, ["--bitrate", "900000", "--key", "15", "--threads", count])
            seen.add(digest(out))
        if len(seen) != 1:
            print(f"threads {count}: {len(seen)} different outputs")
            return False
    return True


def bitrate():
    cases = [("noise", "testsrc2=size={s}:rate=30,noise=alls=10:allf=t", 1000000), ("mandel", "mandelbrot=size={s}:rate=30", 2000000),
             ("perlin", "perlin=size={s}:rate=30:octaves=6:persistence=0.6:xscale=3:yscale=3:tscale=0.4:random_mode=ken,scroll=h=0.0015:v=0.001,noise=alls=6:allf=t", 1500000)]
    ok = True
    for name, source, target in cases:
        for frames in (60, 120):
            yuv = clip(name, source, "1280x720", frames)
            out = os.path.join(work, "rate.264")
            for count in ("1", "8"):
                encode(yuv, "1280x720", out, ["--bitrate", str(target), "--key", "30", "--threads", count, "--fps", "30"])
                actual = os.path.getsize(out) * 8 * 30 / frames
                error = actual / target - 1
                if abs(error) > 0.05:
                    print(f"{name} {frames} frames {count} threads: {actual:.0f} bits/s for {target} ({error * 100:+.1f}%)")
                    ok = False
    return ok


def probe_frames(path):
    r = run([ffprobe, "-v", "error", "-select_streams", "v", "-show_entries", "packet=pts_time,size,flags", "-of", "json", path])
    return json.loads(r.stdout)["packets"]


def keyframes():
    yuv = clip("noise", "testsrc2=size={s}:rate=30,noise=alls=10:allf=t", "640x360", 96)
    ok = True
    for gop in (30, 8, 1):
        out = os.path.join(work, f"gop{gop}.mp4")
        r = run([ffamp, "encode", out, "--video", yuv, "--size", "640x360", "--software", "--no-reorder", "--gop", str(gop), "--bitrate", "1500000"])
        if r.returncode:
            print(r.stderr.decode())
            return False
        packets = probe_frames(out)
        keys = [i for i, p in enumerate(packets) if "K" in p["flags"]]
        want = list(range(0, len(packets), gop))
        if keys != want or len(packets) != 96:
            print(f"gop {gop}: key frames {keys[:12]} of {len(packets)}")
            ok = False
    return ok


def colour():
    yuv = clip("noise", "testsrc2=size={s}:rate=30,noise=alls=10:allf=t", "640x360", 4)
    out = os.path.join(work, "colour.264")
    ok = True
    for extra, want in (([], ("bt709", "bt709", "bt709")), (["--primaries", "9", "--transfer", "16", "--matrix", "9"], ("bt2020", "smpte2084", "bt2020nc")),
                        (["--primaries", "6", "--transfer", "6", "--matrix", "6"], ("smpte170m", "smpte170m", "smpte170m"))):
        encode(yuv, "640x360", out, ["--qp", "30"] + extra)
        r = run([ffprobe, "-v", "error", "-show_entries", "stream=color_primaries,color_transfer,color_space,color_range,profile", "-of", "json", out])
        s = json.loads(r.stdout)["streams"][0]
        got = (s.get("color_primaries"), s.get("color_transfer"), s.get("color_space"))
        if got != want or s.get("color_range") != "tv" or s.get("profile") != "High":
            print(f"{extra}: {got} {s.get('color_range')} {s.get('profile')}")
            ok = False
    return ok


def vbv():
    ok = True
    for name, source, target in (("noise", "testsrc2=size={s}:rate=30,noise=alls=10:allf=t", 800000), ("cuts", "testsrc2=size={s}:rate=30,noise=alls=10:allf=t,geq=lum='if(lt(mod(N,20),10),p(X,Y),255-p(X,Y))':cb='p(X,Y)':cr='p(X,Y)'", 600000)):
        yuv = clip(name, source, "640x360", 150)
        out = os.path.join(work, f"vbv_{name}.mp4")
        r = run([ffamp, "encode", out, "--video", yuv, "--size", "640x360", "--software", "--no-reorder", "--gop", "8", "--bitrate", str(target)])
        if r.returncode:
            print(r.stderr.decode())
            return False
        buffer = 2.0 * target
        fill = 0.9 * buffer
        lowest = fill
        for p in probe_frames(out):
            bits = (int(p["size"]) - 4) * 8
            if bits > fill:
                print(f"{name}: buffer empty at {p['pts_time']}")
                ok = False
            fill = min(buffer, fill - bits + target / 30.0)
            lowest = min(lowest, fill)
    return ok


def decoders():
    yuv = clip("noise", "testsrc2=size={s}:rate=30,noise=alls=10:allf=t", "642x362", 40)
    out = os.path.join(work, "decode.mp4")
    r = run([ffamp, "encode", out, "--video", yuv, "--size", "642x362", "--software", "--no-reorder", "--gop", "15", "--bitrate", "1500000"])
    if r.returncode:
        print(r.stderr.decode())
        return False
    own = run([ffamp, "decode", out])
    judge = run([ffmpeg, "-nostdin", "-v", "error", "-i", out, "-f", "rawvideo", "-pix_fmt", "yuv420p", "-"])
    if own.returncode or judge.returncode or own.stdout != judge.stdout or len(own.stdout) != 642 * 362 * 3 // 2 * 40:
        print(f"system decoder {len(own.stdout)} bytes, ffmpeg {len(judge.stdout)} bytes, same {own.stdout == judge.stdout}")
        return False
    return True


def measure(yuv, size, coded):
    decoded = os.path.join(work, "measure.yuv")
    r = run([ffmpeg, "-nostdin", "-v", "error", "-y", "-i", coded, "-f", "rawvideo", "-pix_fmt", "yuv420p", decoded])
    if r.returncode:
        raise SystemExit(r.stderr.decode())
    r = run([ffmpeg, "-nostdin", "-hide_banner", "-s", size, "-pix_fmt", "yuv420p", "-f", "rawvideo", "-i", decoded, "-s", size, "-pix_fmt", "yuv420p",
             "-f", "rawvideo", "-i", yuv, "-lavfi", "[0:v][1:v]psnr;[0:v][1:v]ssim", "-f", "null", "-"])
    text = r.stderr.decode()
    return float(re.search(r"PSNR y:([\d.]+)", text).group(1)), float(re.search(r"SSIM Y:([\d.]+)", text).group(1))


def quality():
    ok = True
    for name, source, target in (("noise", "testsrc2=size={s}:rate=30,noise=alls=10:allf=t", 2000000), ("mandel", "mandelbrot=size={s}:rate=30", 3000000)):
        yuv = clip(name, source, "1280x720", 120)
        mine = os.path.join(work, "q_ours.mp4")
        theirs = os.path.join(work, "q_x264.mp4")
        r = run([ffamp, "encode", mine, "--video", yuv, "--size", "1280x720", "--software", "--no-reorder", "--gop", "30", "--bitrate", str(target)])
        if r.returncode:
            print(r.stderr.decode())
            return False
        k = target // 1000
        r = run([ffmpeg, "-nostdin", "-v", "error", "-y", "-s", "1280x720", "-pix_fmt", "yuv420p", "-r", "30", "-f", "rawvideo", "-i", yuv, "-c:v", "libx264", "-preset", "veryfast",
                 "-bf", "0", "-b:v", f"{k}k", "-maxrate", f"{k}k", "-bufsize", f"{2 * k}k", "-g", "30", theirs])
        if r.returncode:
            print("no libx264 in ffmpeg: " + r.stderr.decode()[:200])
            return False
        rate_ours = os.path.getsize(mine) * 8 * 30 / 120
        rate_x264 = os.path.getsize(theirs) * 8 * 30 / 120
        psnr_ours, ssim_ours = measure(yuv, "1280x720", mine)
        psnr_x264, ssim_x264 = measure(yuv, "1280x720", theirs)
        print(f"{name}: ours {rate_ours / 1000:.0f}k {psnr_ours:.2f} dB {ssim_ours:.4f}, x264 veryfast {rate_x264 / 1000:.0f}k {psnr_x264:.2f} dB {ssim_x264:.4f}")
        bits_ok = rate_ours <= rate_x264 * 1.02
        if not bits_ok or psnr_ours < psnr_x264 - 1.0 or ssim_ours < ssim_x264 - 0.01:
            ok = False
    return ok


checks = {"threads": threads, "bitrate": bitrate, "keyframes": keyframes, "colour": colour, "vbv": vbv, "decoders": decoders, "quality": quality}
sys.exit(0 if checks[sys.argv[1]]() else 1)
