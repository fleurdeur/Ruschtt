import json
import os
import re
import subprocess
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
AMEDIA = os.environ.get("AMEDIA", os.path.join(HERE, "..", "build", "ffamp"))
FFMPEG = os.environ.get("FFMPEG", "ffmpeg")
FFPROBE = os.environ.get("FFPROBE", "ffprobe")
work = os.path.join("out", "vaapienc")
os.makedirs(work, exist_ok=True)

SOURCES = {
    "perlin": "perlin=size={s}:rate=30:octaves=6:persistence=0.6:xscale=3:yscale=3:tscale=0.4:random_mode=ken,scroll=h=0.0015:v=0.001,noise=alls=6:allf=t",
    "noise": "testsrc2=size={s}:rate=30,noise=alls=10:allf=t",
    "mandel": "mandelbrot=size={s}:rate=30",
    "bars": "testsrc2=size={s}:rate=30",
}

CASES = [
    ("perlin", "1280x720", 300, 4000000, 30, 34.0),
    ("noise", "1920x1080", 240, 8000000, 60, 30.0),
    ("mandel", "642x362", 300, 1500000, 25, 26.0),
    ("bars", "3840x2160", 60, 25000000, 30, 40.0),
]


def run(cmd, env=None):
    return subprocess.run(cmd, capture_output=True, env=env)


def listed(env=None):
    out = run([AMEDIA, "encoders"], env).stdout.decode()
    return {w[0]: w[-1] for w in (line.split() for line in out.splitlines()) if len(w) >= 3}


def clip(name, size, frames):
    path = os.path.join(work, f"{name}_{size}_{frames}.yuv")
    if not os.path.exists(path):
        r = run([FFMPEG, "-nostdin", "-hide_banner", "-v", "error", "-y", "-f", "lavfi", "-i", SOURCES[name].format(s=size), "-frames:v", str(frames),
                 "-pix_fmt", "yuv420p", "-f", "rawvideo", path])
        if r.returncode:
            raise SystemExit(r.stderr.decode())
    return path


def encode(codec, yuv, size, out, bitrate, gop, extra=(), env=None):
    r = run([AMEDIA, "encode", out, "--video", yuv, "--size", size, "--codec", codec, "--bitrate", str(bitrate), "--gop", str(gop), "--no-reorder", *extra], env)
    text = r.stderr.decode()
    m = re.search(r"with (\S+) in [\d.]+ s \(([\d.]+) fps\)", text)
    if r.returncode or not m:
        print(f"    {codec} {size}: {text.strip()[-200:]}")
        return None, 0.0
    return m.group(1), float(m.group(2))


def streams(path):
    r = run([FFPROBE, "-v", "error", "-select_streams", "v", "-show_streams", "-show_packets", "-show_entries",
             "stream=codec_name,codec_tag_string,profile,level,width,height,has_b_frames,is_avc,nal_length_size,color_primaries,color_transfer,color_space,color_range:packet=size,flags",
             "-of", "json", path])
    return json.loads(r.stdout or b"{}")


def psnr(yuv, size, coded):
    decoded = os.path.join(work, "decoded.yuv")
    r = run([FFMPEG, "-nostdin", "-v", "error", "-y", "-i", coded, "-f", "rawvideo", "-pix_fmt", "yuv420p", decoded])
    if r.returncode or r.stderr:
        return None
    r = run([FFMPEG, "-nostdin", "-hide_banner", "-s", size, "-pix_fmt", "yuv420p", "-f", "rawvideo", "-i", decoded, "-s", size, "-pix_fmt", "yuv420p",
             "-f", "rawvideo", "-i", yuv, "-lavfi", "[0:v][1:v]psnr", "-f", "null", "-"])
    os.remove(decoded)
    m = re.search(r"PSNR y:([\d.]+)", r.stderr.decode())
    return float(m.group(1)) if m else None


def report(ok, text):
    print(("    ok    " if ok else "    FAIL  ") + text)
    return ok


def check_stream(codec, path, size, frames, bitrate, gop, fps_rate=30):
    data = streams(path)
    s = (data.get("streams") or [{}])[0]
    packets = data.get("packets") or []
    width, height = (int(v) for v in size.split("x"))
    ok = report(len(packets) == frames, f"{len(packets)} packets for {frames} frames")
    ok &= report(s.get("width") == width and s.get("height") == height, f"size {s.get('width')}x{s.get('height')} (cropped exactly)")
    keys = [i for i, p in enumerate(packets) if "K" in p["flags"]]
    ok &= report(keys == list(range(0, frames, gop)), f"IDR at every {gop}th frame ({len(keys)} key frames)")
    actual = sum(int(p["size"]) for p in packets) * 8 * fps_rate / max(1, frames)
    ok &= report(abs(actual / bitrate - 1) <= 0.10, f"{actual / 1000:.0f} kbit/s for {bitrate // 1000} kbit/s ({(actual / bitrate - 1) * 100:+.1f}%)")
    if codec == "h264":
        sane = s.get("is_avc") == "true" and s.get("nal_length_size") == "4" and s.get("profile") in ("High", "Main", "Constrained Baseline") and int(s.get("level", 0)) > 0
        ok &= report(sane, f"avcC: {s.get('profile')} level {s.get('level')}, 4-byte lengths")
    else:
        sane = s.get("codec_tag_string") == "hvc1" and s.get("profile") == "Main" and int(s.get("level", 0)) > 0
        ok &= report(sane, f"hvcC: {s.get('codec_tag_string')} {s.get('profile')} level {s.get('level')}")
    ok &= report(s.get("has_b_frames", 0) == 0, "no reordering")
    r = run([FFMPEG, "-nostdin", "-v", "error", "-i", path, "-f", "null", "-"])
    ok &= report(not r.returncode and not r.stderr, "ffmpeg decodes it without a message")
    return ok


def codec_cases(codec):
    name = f"{codec}_vaapi"
    if listed().get(name) != "hardware":
        print(f"    {name} is not offered on this system")
        return True
    ok = True
    for source, size, frames, bitrate, gop, floor in CASES:
        yuv = clip(source, size, frames)
        out = os.path.join(work, f"{codec}_{source}_{size}.mp4")
        backend, fps = encode(codec, yuv, size, out, bitrate, gop)
        print(f"  {codec} {source} {size} {frames} frames, {bitrate // 1000} kbit/s, gop {gop}: {backend} {fps:.0f} fps")
        ok &= report(backend == "vaapi", "encoded on the GPU")
        if backend is None:
            continue
        ok &= check_stream(codec, out, size, frames, bitrate, gop)
        level = psnr(yuv, size, out)
        ok &= report(level is not None and level >= floor, f"PSNR-Y {level} dB (floor {floor})")
        if codec == "h264" and frames <= 300:
            soft = os.path.join(work, "soft.mp4")
            sb, sfps = encode(codec, yuv, size, soft, bitrate, gop, ["--software"])
            slevel = psnr(yuv, size, soft) if sb else None
            print(f"    software ffamp-h264: {sfps:.0f} fps, PSNR-Y {slevel} dB")
            os.remove(soft)
        os.remove(out)
        os.remove(yuv)
    return ok


def colour(codec):
    name = f"{codec}_vaapi"
    if listed().get(name) != "hardware":
        print(f"    {name} is not offered on this system")
        return True
    yuv = clip("bars", "640x360", 8)
    out = os.path.join(work, "colour.mp4")
    ok = True
    for extra, want in (([], ("bt709", "bt709", "bt709")), (["--primaries", "9", "--transfer", "16", "--matrix", "9"], ("bt2020", "smpte2084", "bt2020nc")),
                        (["--primaries", "6", "--transfer", "6", "--matrix", "6"], ("smpte170m", "smpte170m", "smpte170m"))):
        backend, _ = encode(codec, yuv, "640x360", out, 1000000, 4, extra)
        raw = os.path.join(work, "colour." + codec)
        r = run([FFMPEG, "-nostdin", "-v", "error", "-y", "-i", out, "-c", "copy", "-f", codec, raw])
        s = (streams(raw).get("streams") or [{}])[0] if backend and not r.returncode else {}
        got = (s.get("color_primaries"), s.get("color_transfer"), s.get("color_space"))
        ok &= report(backend == "vaapi" and got == want and s.get("color_range") == "tv", f"VUI with {' '.join(extra) or 'defaults'}: {got} {s.get('color_range')}")
        if os.path.exists(raw):
            os.remove(raw)
    os.remove(out)
    return ok


def fallback():
    ok = True
    names = listed()
    ok &= report(names.get("h264_ffamp") == "software", "h264_ffamp is listed")
    off = dict(os.environ, FFAMP_NO_SYSTEM_ENCODER="1")
    ok &= report("h264_vaapi" not in listed(off) and "hevc_vaapi" not in listed(off), "FFAMP_NO_SYSTEM_ENCODER hides the VA-API encoders")
    yuv = clip("bars", "640x360", 8)
    out = os.path.join(work, "fallback.mp4")
    backend, _ = encode("h264", yuv, "640x360", out, 1000000, 4, ["--software"])
    ok &= report(backend == "ffamp-h264", f"--software uses {backend}")
    backend, _ = encode("h264", yuv, "640x360", out, 1000000, 4, env=off)
    ok &= report(backend == "ffamp-h264", f"FFAMP_NO_SYSTEM_ENCODER uses {backend}")
    backend, _ = encode("h264", yuv, "640x360", out, 1000000, 4, env=dict(os.environ, FFAMP_NO_VAAPI="1"))
    ok &= report(backend == "ffamp-h264", f"FFAMP_NO_VAAPI uses {backend}")
    if os.path.exists(out):
        os.remove(out)
    return ok


def clean():
    for name in os.listdir(work):
        if name.endswith(".yuv"):
            os.remove(os.path.join(work, name))
    return True


checks = {"h264": lambda: codec_cases("h264"), "hevc": lambda: codec_cases("hevc"), "colour264": lambda: colour("h264"), "colour265": lambda: colour("hevc"),
          "fallback": fallback, "clean": clean}
sys.exit(0 if checks[sys.argv[1]]() else 1)
