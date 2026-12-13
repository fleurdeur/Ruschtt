import json
import os
import subprocess
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
AMEDIA = os.environ.get("AMEDIA", os.path.join(HERE, "..", "build", "ffamp"))
FFMPEG = os.environ.get("FFMPEG", "ffmpeg")
FFPROBE = os.environ.get("FFPROBE", "ffprobe")
OUT = os.path.join(HERE, "out", "exports")

VIDEO = {"mp4": ["h264", "hevc", "av1", "apv"], "mov": ["h264", "hevc"], "webm": ["vp9", "av1"], "mkv": ["h264", "hevc", "av1", "vp9"]}
SOUND = {"mp4": ["aac"], "mov": ["aac"], "webm": ["opus"], "mkv": ["aac", "opus"]}
NAMES = {"h264": "h264", "hevc": "hevc", "av1": "av1", "vp9": "vp9", "apv": "apv", "aac": "aac", "opus": "opus"}
AUDIO_ONLY = [("wav16", "wav", "pcm_s16le"), ("wav24", "wav", "pcm_s24le"), ("flac", "flac", "flac"), ("aac", "m4a", "aac"), ("opus", "ogg", "opus"), ("mp3", "mp3", "mp3")]


def run(command):
    done = subprocess.run([str(c) for c in command], capture_output=True)
    return done.returncode, done.stdout, done.stderr.decode(errors="replace").strip()


def probe(path):
    code, text, _ = run([FFPROBE, "-v", "error", "-show_entries", "stream=codec_type,codec_name,sample_rate,channels,bit_rate,width,height:format=duration", "-of", "json", path])
    return json.loads(text) if code == 0 else None


def clean(path):
    code, _, text = run([FFMPEG, "-nostdin", "-v", "error", "-i", path, "-f", "null", "-"])
    return code == 0 and not text


def main():
    os.makedirs(OUT, exist_ok=True)
    pictures = {}
    for size in ("1280x720", "4096x2160"):
        path = os.path.join(OUT, "pictures_%s.yuv" % size)
        if not os.path.exists(path):
            run([FFMPEG, "-nostdin", "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc2=s=%s:r=30" % size, "-t", "2" if size == "1280x720" else "0.5", "-pix_fmt", "yuv420p", "-f", "rawvideo", path])
        pictures[size] = path
    sounds = {}
    for rate, channels in ((44100, 2), (48000, 1)):
        path = os.path.join(OUT, "sound_%d_%d.s16" % (rate, channels))
        run([FFMPEG, "-nostdin", "-v", "error", "-y", "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=%d" % rate, "-t", "2", "-ac", channels, "-f", "s16le", path])
        sounds[(rate, channels)] = path
    problems = 0
    checks = 0
    hevc = b" hvc1 video " in run([AMEDIA, "encoders"])[1]

    def report(ok, text):
        nonlocal problems, checks
        checks += 1
        if not ok:
            problems += 1
        print(("ok   " if ok else "BAD  ") + text)

    for container, codecs in VIDEO.items():
        for codec in codecs:
            for sound in SOUND[container]:
                for (rate, channels), pcm in sounds.items():
                    for software in ([False, True] if codec in ("h264", "hevc") else [False]):
                        out = os.path.join(OUT, "%s_%s_%d_%d%s.%s" % (codec, sound, rate, channels, "_soft" if software else "", container))
                        command = [AMEDIA, "encode", out, "--video", pictures["1280x720"], "--size", "1280x720", "--fps", "30", "--codec", codec, "--bitrate", 4000000,
                                   "--audio", pcm, "--rate", 48000 if sound == "opus" else rate, "--channels", channels, "--acodec", sound, "--abitrate", 128000]
                        if sound == "opus" and rate != 48000:
                            continue
                        if software:
                            command.append("--software")
                        code, _, text = run(command)
                        label = "%s %s + %s %d Hz %d ch%s" % (container, codec, sound, rate, channels, " (software)" if software else "")
                        refusal = "no software encoder for this codec" if software else None if hevc else "this system has no HEVC encoder"
                        if codec == "hevc" and refusal:
                            report(code != 0 and refusal in text, label + ": refused (" + text + ")")
                            continue
                        if code != 0:
                            report(False, label + ": " + text)
                            continue
                        info = probe(out)
                        streams = {s["codec_type"]: s for s in (info or {}).get("streams", [])}
                        video = streams.get("video", {})
                        audio = streams.get("audio", {})
                        length = float((info or {}).get("format", {}).get("duration", 0))
                        ok = video.get("codec_name") == NAMES[codec] and audio.get("codec_name") == NAMES[sound] and int(audio.get("channels", 0)) == channels
                        ok = ok and abs(length - 2.0) < 0.15 and clean(out)
                        report(ok, "%s: %s/%s, %.3f s" % (label, video.get("codec_name"), audio.get("codec_name"), length))
    for codec in ("h264", "hevc"):
        out = os.path.join(OUT, "big_%s.mp4" % codec)
        code, _, text = run([AMEDIA, "encode", out, "--video", pictures["4096x2160"], "--size", "4096x2160", "--fps", "30", "--codec", codec, "--bitrate", 30000000])
        if codec == "hevc" and not hevc:
            report(code != 0 and "this system has no HEVC encoder" in text, "mp4 hevc at 4096x2160: refused (" + text + ")")
            continue
        report(code == 0 and clean(out), "mp4 %s at 4096x2160%s" % (codec, "" if code == 0 else ": " + text))
    for name, extension, expected in AUDIO_ONLY:
        for (rate, channels), pcm in sounds.items():
            if name == "opus" and rate != 48000:
                continue
            out = os.path.join(OUT, "sound_%s_%d_%d.%s" % (name, rate, channels, extension))
            code, _, text = run([AMEDIA, "aencode", out, "--pcm", pcm, "--sample", "s16", "--rate", rate, "--channels", channels, "--format", name, "--bitrate", 192000])
            label = "%s %d Hz %d ch" % (name, rate, channels)
            if code != 0:
                report(False, label + ": " + text)
                continue
            info = probe(out)
            audio = (info or {}).get("streams", [{}])[0]
            length = float((info or {}).get("format", {}).get("duration", 0))
            ok = audio.get("codec_name") == expected and int(audio.get("channels", 0)) == channels and abs(length - 2.0) < 0.1 and clean(out)
            report(ok, "%s: %s, %s Hz, %.3f s" % (label, audio.get("codec_name"), audio.get("sample_rate"), length))
    for path in list(pictures.values()):
        os.remove(path)
    print("%d exports, %d problems" % (checks, problems))
    return problems == 0


if __name__ == "__main__":
    sys.exit(0 if main() else 1)
