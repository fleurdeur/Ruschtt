import base64
import os
import struct
import subprocess
import sys
import uuid

import numpy

HERE = os.path.dirname(os.path.abspath(__file__))
AMEDIA = os.environ.get("AMEDIA", os.path.join(HERE, "..", "build", "ffamp"))
FFMPEG = os.environ.get("FFMPEG", "ffmpeg")


def ff(*args):
    subprocess.run([FFMPEG, "-nostdin", "-hide_banner", "-v", "error", "-y"] + [str(a) for a in args], check=True)


def id3_tag(path):
    data = open(path, "rb").read()
    size = ((data[6] & 127) << 21) | ((data[7] & 127) << 14) | ((data[8] & 127) << 7) | (data[9] & 127)
    return data[:10 + size]


def wide(text):
    return (text + "\0").encode("utf-16-le")


def with_wm_picture(source, picture, out):
    data = bytearray(open(source, "rb").read())
    header_size, count = struct.unpack_from("<QI", data, 16)
    jpeg = open(picture, "rb").read()
    value = bytes([3]) + struct.pack("<I", len(jpeg)) + wide("image/jpeg") + wide("") + jpeg
    name = wide("WM/Picture")
    entry = struct.pack("<H", len(name)) + name + struct.pack("<HH", 1, len(value)) + value
    content = uuid.UUID("D2D0A440-E307-11D2-97F0-00A0C95EA850").bytes_le
    item = content + struct.pack("<QH", 26 + len(entry), 1) + entry
    data[30:30] = item
    struct.pack_into("<QI", data, 16, header_size + len(item), count + 1)
    open(out, "wb").write(data)


def make(folder):
    j = lambda name: os.path.join(folder, name)
    ff("-f", "lavfi", "-i", "mandelbrot=s=800x600,gblur=sigma=1.5", "-frames:v", "1", "-q:v", "3", j("cover.jpg"))
    ff("-f", "lavfi", "-i", "testsrc=s=300x500,format=rgba,geq=r='r(X,Y)':g='g(X,Y)':b='b(X,Y)':a='if(lt(X,150),255,128)'", "-frames:v", "1", j("cover.png"))
    ff("-f", "lavfi", "-i", "sine=r=44100:d=1", j("tone.wav"))
    pic = ["-map", "0", "-map", "1", "-c:v", "copy", "-disposition:v", "attached_pic"]
    ff("-i", j("tone.wav"), "-i", j("cover.jpg"), *pic, "-c:a", "libmp3lame", "-id3v2_version", "3", j("v23.mp3"))
    ff("-i", j("tone.wav"), "-i", j("cover.png"), *pic, "-c:a", "libmp3lame", "-id3v2_version", "4", j("v24png.mp3"))
    ff("-i", j("tone.wav"), "-i", j("cover.jpg"), *pic, "-c:a", "aac", j("covr.m4a"))
    ff("-i", j("tone.wav"), "-i", j("cover.png"), *pic, "-c:a", "aac", "-f", "mp4", j("covr.m4b"))
    ff("-i", j("tone.wav"), "-i", j("cover.jpg"), *pic, "-c:a", "flac", j("picture.flac"))
    ff("-i", j("tone.wav"), "-i", j("cover.jpg"), *pic, "-c:a", "pcm_s16be", "-write_id3v2", "1", j("id3.aiff"))
    ff("-i", j("tone.wav"), "-attach", j("cover.jpg"), "-metadata:s:t", "mimetype=image/jpeg", "-c:a", "libopus", j("attached.mka"))
    open(j("font.ttf"), "wb").write(os.urandom(3 << 20))
    ff("-i", j("tone.wav"), "-attach", j("font.ttf"), "-metadata:s:t:0", "mimetype=font/ttf", "-attach", j("cover.jpg"), "-metadata:s:t:1", "mimetype=image/jpeg",
       "-c:a", "libopus", j("fonted.mka"))
    ff("-i", j("tone.wav"), "-c:a", "wmav2", j("plain.wma"))
    with_wm_picture(j("plain.wma"), j("cover.jpg"), j("picture.wma"))
    tag = id3_tag(j("v23.mp3"))
    wav = bytearray(open(j("tone.wav"), "rb").read()) + b"id3 " + struct.pack("<I", len(tag)) + tag + (b"\0" if len(tag) & 1 else b"")
    struct.pack_into("<I", wav, 4, len(wav) - 8)
    open(j("id3.wav"), "wb").write(wav)
    ff("-i", j("tone.wav"), "-c:a", "aac", "-f", "adts", j("plain.aac"))
    open(j("id3.aac"), "wb").write(tag + open(j("plain.aac"), "rb").read())
    jpeg = open(j("cover.jpg"), "rb").read()
    mime = b"image/jpeg"
    block = struct.pack(">II", 3, len(mime)) + mime + struct.pack(">I", 0) + struct.pack(">IIII", 800, 600, 24, 0) + struct.pack(">I", len(jpeg)) + jpeg
    open(j("picture.txt"), "w").write(";FFMETADATA1\nMETADATA_BLOCK_PICTURE=" + base64.b64encode(block).decode().replace("=", "\\=") + "\n")
    ff("-i", j("tone.wav"), "-i", j("picture.txt"), "-map_metadata", "1", "-c:a", "vorbis", "-strict", "-2", "-ac", "2", j("picture.ogg"))
    ff("-i", j("tone.wav"), "-i", j("picture.txt"), "-map_metadata", "1", "-c:a", "libopus", j("picture.opus"))


def same(path, most, floor):
    reference = subprocess.run([FFMPEG, "-nostdin", "-v", "error", "-i", path, "-map", "0:v:disp:attached_pic:0", "-frames:v", "1", "-vf",
                                "scale='min(%s,iw)':'min(%s,ih)':force_original_aspect_ratio=decrease,format=rgba" % (most, most), "-f", "rawvideo", "-"],
                               capture_output=True).stdout
    probe = subprocess.run([AMEDIA, "cover", path, "--max", most, "--format", "rgba", "--out", path + ".rgba"], capture_output=True, text=True)
    if not reference:
        ok = probe.returncode != 0
        print(("ok   " if ok else "BAD  ") + "no picture in FFmpeg, none here (%s)" % probe.stderr.strip())
        return ok
    if probe.returncode != 0:
        print("BAD  FFmpeg finds a picture, ours: " + probe.stderr.strip())
        return False
    ours = open(path + ".rgba", "rb").read()
    if len(ours) != len(reference):
        print("BAD  size %s, FFmpeg's has %d bytes" % (probe.stdout.strip(), len(reference)))
        return False
    a = numpy.frombuffer(ours, numpy.uint8).astype(numpy.float64)
    b = numpy.frombuffer(reference, numpy.uint8).astype(numpy.float64)
    mse = numpy.mean((a - b) ** 2)
    score = 99.0 if mse == 0 else 10 * numpy.log10(255 * 255 / mse)
    ok = score >= float(floor)
    print(("ok   " if ok else "BAD  ") + "%s, %.1f dB against FFmpeg's picture" % (probe.stdout.strip(), score))
    return ok


if __name__ == "__main__":
    if sys.argv[1] == "make":
        make(sys.argv[2])
        sys.exit(0)
    sys.exit(0 if same(*sys.argv[2:5]) else 1)
