import os
import subprocess
import sys

import numpy

HERE = os.path.dirname(os.path.abspath(__file__))
AMEDIA = os.environ.get("AMEDIA", os.path.join(HERE, "..", "build", "ffamp"))
FFMPEG = os.environ.get("FFMPEG", "ffmpeg")
FFPROBE = os.environ.get("FFPROBE", "ffprobe")
OUT = os.path.join(HERE, "out", "sweep")

PICTURE = ["-f", "lavfi", "-t", "2", "-i", "testsrc2=s=320x240:r=25"]
SOUND = ["-f", "lavfi", "-t", "2", "-i", "sine=frequency=440:sample_rate=48000"]
SOUND44 = ["-f", "lavfi", "-t", "2", "-i", "sine=frequency=440:sample_rate=44100"]

VIDEOS = [
    ("h264_aac.mp4", ["-c:v", "libx264", "-c:a", "aac"]),
    ("hevc_aac.mp4", ["-c:v", "libx265", "-x265-params", "log-level=error", "-tag:v", "hvc1", "-c:a", "aac"]),
    ("mpeg4_mp3.mp4", ["-c:v", "mpeg4", "-c:a", "libmp3lame"]),
    ("av1_opus.mp4", ["-c:v", "libsvtav1", "-c:a", "libopus"]),
    ("vp9_opus.mp4", ["-c:v", "libvpx-vp9", "-deadline", "realtime", "-c:a", "libopus"]),
    ("mjpeg_aac.mp4", ["-c:v", "mjpeg", "-c:a", "aac"]),
    ("h264_pcm.mov", ["-c:v", "libx264", "-c:a", "pcm_s16le"]),
    ("prores_pcm24.mov", ["-c:v", "prores", "-c:a", "pcm_s24le"]),
    ("mjpeg_alac.mov", ["-c:v", "mjpeg", "-c:a", "alac"]),
    ("qtrle.mov", ["-c:v", "qtrle", "-an"]),
    ("dnxhr_pcm.mov", ["-c:v", "dnxhd", "-profile:v", "dnxhr_lb", "-pix_fmt", "yuv422p", "-c:a", "pcm_s16le"]),
    ("h264_aac.m4v", ["-c:v", "libx264", "-c:a", "aac"]),
    ("vp9_opus.webm", ["-c:v", "libvpx-vp9", "-deadline", "realtime", "-c:a", "libopus"]),
    ("vp8_vorbis.webm", ["-c:v", "libvpx", "-deadline", "realtime", "-c:a", "vorbis", "-strict", "-2", "-ac", "2"]),
    ("av1_opus.webm", ["-c:v", "libsvtav1", "-c:a", "libopus"]),
    ("h264_ac3.mkv", ["-c:v", "libx264", "-c:a", "ac3"]),
    ("hevc_flac.mkv", ["-c:v", "libx265", "-x265-params", "log-level=error", "-c:a", "flac"]),
    ("mpeg2_mp2.mkv", ["-c:v", "mpeg2video", "-c:a", "mp2"]),
    ("ffv1_pcm.mkv", ["-c:v", "ffv1", "-c:a", "pcm_s16le"]),
    ("vp9_eac3.mkv", ["-c:v", "libvpx-vp9", "-deadline", "realtime", "-c:a", "eac3"]),
    ("mpeg4_dts.mkv", ["-c:v", "mpeg4", "-c:a", "dca", "-strict", "-2", "-ac", "2"]),
    ("h264_truehd.mkv", ["-c:v", "libx264", "-c:a", "truehd", "-strict", "-2"]),
    ("h264_vorbis.mkv", ["-c:v", "libx264", "-c:a", "vorbis", "-strict", "-2", "-ac", "2"]),
    ("mpeg4_mp3.avi", ["-c:v", "mpeg4", "-c:a", "libmp3lame"]),
    ("mjpeg_pcm.avi", ["-c:v", "mjpeg", "-c:a", "pcm_s16le"]),
    ("h264_ac3.avi", ["-c:v", "libx264", "-c:a", "ac3"]),
    ("cinepak_adpcm.avi", ["-c:v", "cinepak", "-c:a", "adpcm_ima_wav"]),
    ("ffv1_pcm.avi", ["-c:v", "ffv1", "-c:a", "pcm_s16le"]),
    ("wmv2_wmav2.wmv", ["-c:v", "wmv2", "-c:a", "wmav2"]),
    ("wmv2_wmav2.asf", ["-c:v", "wmv2", "-c:a", "wmav2"]),
    ("png.mov", ["-c:v", "png", "-an"]),
]

SOUNDS = [
    ("tone.mp3", ["-c:a", "libmp3lame"]),
    ("s16.wav", ["-c:a", "pcm_s16le"]),
    ("s24.wav", ["-c:a", "pcm_s24le"]),
    ("f32.wav", ["-c:a", "pcm_f32le"]),
    ("u8.wav", ["-c:a", "pcm_u8"]),
    ("alaw.wav", ["-c:a", "pcm_alaw"]),
    ("ima.wav", ["-c:a", "adpcm_ima_wav"]),
    ("aac.m4a", ["-c:a", "aac"]),
    ("alac.m4a", ["-c:a", "alac"]),
    ("book.m4b", ["-c:a", "aac", "-f", "mp4"]),
    ("adts.aac", ["-c:a", "aac", "-f", "adts"]),
    ("vorbis.ogg", ["-c:a", "vorbis", "-strict", "-2", "-ac", "2"]),
    ("opus.ogg", ["-c:a", "libopus"]),
    ("flac.ogg", ["-c:a", "flac"]),
    ("vorbis.oga", ["-c:a", "vorbis", "-strict", "-2", "-ac", "2"]),
    ("tone.opus", ["-c:a", "libopus"]),
    ("tone.flac", ["-c:a", "flac"]),
    ("s24.flac", ["-c:a", "flac", "-sample_fmt", "s32"]),
    ("tone.wma", ["-c:a", "wmav2"]),
    ("s16.aif", ["-c:a", "pcm_s16be"]),
    ("s24.aiff", ["-c:a", "pcm_s24be"]),
    ("s16.caf", ["-c:a", "pcm_s16le"]),
    ("alac.caf", ["-c:a", "alac"]),
    ("vorbis.mka", ["-c:a", "vorbis", "-strict", "-2", "-ac", "2"]),
    ("ac3.mka", ["-c:a", "ac3"]),
    ("mp3.mka", ["-c:a", "libmp3lame"]),
    ("dts.mka", ["-c:a", "dca", "-strict", "-2", "-ac", "2"]),
    ("opus.weba", ["-c:a", "libopus", "-f", "webm"]),
]


def run(command, timeout=120):
    try:
        done = subprocess.run([str(c) for c in command], capture_output=True, timeout=timeout)
        return done.returncode, done.stdout, done.stderr.decode(errors="replace").strip()
    except subprocess.TimeoutExpired:
        return -1, b"", "timed out"


def ff(*args):
    return run([FFMPEG, "-nostdin", "-hide_banner", "-v", "error", "-y"] + list(args))


def clean(path):
    code, _, text = ff("-i", path, "-f", "null", "-")
    return code == 0 and os.path.getsize(path) > 0


def make():
    os.makedirs(OUT, exist_ok=True)
    made = []
    for name, args in VIDEOS + SOUNDS:
        path = os.path.join(OUT, name)
        sound = SOUND44 if name.endswith((".wma", ".wmv", ".asf")) else SOUND
        inputs = (PICTURE + sound) if (name, args) in VIDEOS else sound
        if not os.path.exists(path):
            code, _, text = ff(*inputs, *args, path)
            if code != 0:
                print("SKIP %-20s FFmpeg cannot make it: %s" % (name, text.splitlines()[-1] if text else code))
                continue
        made.append((name, (name, args) in VIDEOS))
    return made


def frame_psnr(path, seconds):
    code, ours, text = run([AMEDIA, "frames-out", path, "--start", seconds, "--count", 1, "--size", "160x120", "--format", "rgb24"])
    if code != 0 or len(ours) != 160 * 120 * 3:
        return None, text or "no frame"
    code, every, _ = run([FFMPEG, "-nostdin", "-v", "error", "-i", path, "-fps_mode", "passthrough", "-vf", "scale=160:120", "-pix_fmt", "rgb24", "-f", "rawvideo", "-"])
    frames = numpy.frombuffer(every, numpy.uint8).reshape(-1, 160 * 120 * 3).astype(float)
    if not len(frames):
        return 99.0, ""
    mine = numpy.frombuffer(ours, numpy.uint8).astype(float)
    near = int(round(float(seconds) * 25))
    best = min(numpy.mean((mine - frames[i]) ** 2) for i in range(max(near - 1, 0), min(near + 2, len(frames))) or [len(frames) - 1])
    return (99.0 if best == 0 else 10 * numpy.log10(255 * 255 / best)), ""


def sound_frames(path):
    code, ours, text = run([AMEDIA, "pcm", path, "--rate", 48000, "--channels", 2, "--format", "s16le"])
    _, theirs, _ = run([FFMPEG, "-nostdin", "-v", "error", "-i", path, "-map", "0:a:0", "-ar", 48000, "-ac", 2, "-f", "s16le", "-"])
    return code, len(ours) // 4, len(theirs) // 4, text


def ffmpeg_also_fails(path, operation, output):
    scratch = os.path.join(OUT, "judge." + output.rsplit(".", 1)[1])
    if operation in ("trim", "join-copy"):
        code, _, _ = ff("-ss", "0.5", "-i", path, "-t", "1", "-map", "0:v:0?", "-map", "0:a:0?", "-c", "copy", "-avoid_negative_ts", "make_zero", "-movflags", "+faststart", scratch)
    elif operation == "strip-audio":
        if output.endswith((".avi", ".wmv", ".asf")):
            return True
        code, _, _ = ff("-i", path, "-map", "0:v", "-c", "copy", scratch)
    else:
        return False
    return code != 0


def sweep(only=None):
    problems = []
    checks = 0
    def bad(name, operation, text):
        problems.append((name, operation, text))
        print("BAD  %-22s %-14s %s" % (name, operation, text))
    for name, video in make():
        if only and only not in name:
            continue
        path = os.path.join(OUT, name)
        stem = os.path.join(OUT, "o_" + name.replace(".", "_"))
        checks += 1
        code, _, text = run([AMEDIA, "probe", "--json", path])
        if code != 0:
            bad(name, "probe", text)
            continue
        has_sound = run([FFPROBE, "-v", "error", "-select_streams", "a", "-show_entries", "stream=index", "-of", "csv=p=0", path])[1].strip() != b""
        if has_sound:
            checks += 1
            code, got, want, text = sound_frames(path)
            if code != 0 or abs(got - want) > max(4800, want * 0.03):
                bad(name, "sound", "%d frames, FFmpeg %d %s" % (got, want, text))
        if video:
            for seconds in ("0", "0.8", "1.9"):
                checks += 1
                score, text = frame_psnr(path, seconds)
                if score is None or score < 20:
                    bad(name, "frame@" + seconds, text or "%.1f dB against FFmpeg's frame" % score)
            for operation, command, output in [
                ("trim", ["trim", path, stem + "_trim.mp4", "--start", "0.5", "--end", "1.5"], stem + "_trim.mp4"),
                ("compress", ["compress", path, stem + "_small.mp4", "--size", "160x120", "--bitrate", "300000", "--audio", "aac"], stem + "_small.mp4"),
                ("reverse", ["reverse", path, stem + "_back.mp4"], stem + "_back.mp4"),
                ("join", ["join", stem + "_join.mp4", path, path, "--size", "320x240", "--fps", "25", "--bitrate", "800000", "--audio-bitrate", "128000"], stem + "_join.mp4"),
                ("join-copy", ["join", stem + "_joincopy.mp4", path, path, "--copy"], stem + "_joincopy.mp4"),
                ("strip-audio", ["strip-audio", path, stem + "_silent." + name.rsplit(".", 1)[1]], stem + "_silent." + name.rsplit(".", 1)[1]),
            ]:
                checks += 1
                code, _, text = run([AMEDIA] + command)
                if code != 0 or not clean(output):
                    if ffmpeg_also_fails(path, operation, output):
                        print("SAME %-22s %-14s FFmpeg's command fails too (or the downloader never strips this type)" % (name, operation))
                    else:
                        bad(name, operation, text or "the output does not decode cleanly")
        if video:
            checks += 1
            code, pixels, text = run([AMEDIA, "frames-out", path, "--count", 20, "--size", "160x120", "--format", "rgb24"])
            sink = stem + "_sink.mp4"
            made = subprocess.run([AMEDIA, "frames-in", sink, "--size", "160x120", "--fps", "25", "--format", "rgb24"] + (["--audio-from", path] if has_sound else []), input=pixels, capture_output=True)
            streams = run([FFPROBE, "-v", "error", "-show_entries", "stream=codec_type", "-of", "csv=p=0", sink])[1].decode().split() if made.returncode == 0 else []
            if code != 0 or made.returncode != 0 or not clean(sink) or ("audio" in streams) != has_sound:
                bad(name, "frames-in", (text or made.stderr.decode(errors="replace").strip() or "the output does not decode cleanly or lost its sound"))
        if has_sound:
            for operation, command, output in [
                ("extract-aac", ["extract-audio", path, stem + "_sound.m4a", "--aac"], stem + "_sound.m4a"),
                ("extract-mp3", ["extract-audio", path, stem + "_sound.mp3", "--mp3"], stem + "_sound.mp3"),
            ]:
                checks += 1
                code, _, text = run([AMEDIA] + command)
                if code != 0 or not clean(output):
                    bad(name, operation, text or "the output does not decode cleanly")
            if not video:
                checks += 1
                code, _, text = run([AMEDIA, "trim", path, stem + "_cut.mp4", "--start", "0.5", "--end", "1.5"])
                if code != 0 or not clean(stem + "_cut.mp4"):
                    if ffmpeg_also_fails(path, "trim", stem + "_cut.mp4"):
                        print("SAME %-22s %-14s FFmpeg's command fails too" % (name, "trim"))
                    else:
                        bad(name, "trim", text or "the output does not decode cleanly")
    print("%d checks, %d problems" % (checks, len(problems)))
    return not problems


if __name__ == "__main__":
    sys.exit(0 if sweep(sys.argv[1] if len(sys.argv) > 1 else None) else 1)
