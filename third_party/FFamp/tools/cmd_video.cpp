#include "cli.h"
#include "../src/mpv.h"
#include "absent/capture.h"
#include "absent/encoders.h"
#include "absent/probe.h"
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <thread>

namespace cli {

namespace {

int probe(const Args& args) {
    if (args.has("json")) {
        std::string path = !args.plain.empty() ? args.plain[0] : args.get("json") != "1" ? args.get("json") : args.get("packets");
        std::string error;
        std::string json = probeJson(path, args.has("packets"), &error);
        if (json.empty()) return fail(error);
        fputs(json.c_str(), stdout);
        return 0;
    }
    if (args.plain.empty()) return fail("probe needs a file");
    std::string error;
    auto reader = Reader::open(args.plain[0], &error);
    if (!reader) return fail(error);
    for (const Track& t : reader->tracks()) {
        if (t.kind == Kind::Video) {
            printf("track %u video %s %dx%d rotation %d frames %zu duration %.3f fps %.3f timescale %u keyframes %zu start %lld\n", t.id, fourccText(t.codec).c_str(),
                t.width, t.height, t.rotation, t.order.size(), t.seconds(), t.rate(), t.timescale, t.syncs.size(), (long long)t.mediaStart);
        } else if (t.kind == Kind::Audio) {
            printf("track %u audio %s %d Hz %d ch packets %zu duration %.3f timescale %u start %lld\n", t.id, fourccText(t.codec).c_str(), t.sampleRate, t.channels,
                t.samples.size(), t.seconds(), t.timescale, (long long)t.mediaStart);
        } else {
            printf("track %u other %s samples %zu\n", t.id, fourccText(t.codec).c_str(), t.samples.size());
        }
    }
    if (!reader->tags().empty()) {
        std::string line = "tags";
        for (const auto& [key, value] : reader->tags()) line += " " + key + "=" + value + ";";
        for (char& c : line) if (c == '\n' || c == '\r') c = ' ';
        printf("%s\n", line.c_str());
    }
    return 0;
}

std::string decodeAll(const Args& args, FILE* out, std::vector<uint8_t>* kept) {
    std::string error;
    auto reader = Reader::open(args.plain[0], &error);
    if (!reader) return error;
    const Track* track = reader->first(Kind::Video);
    if (!track) return "no video track";
    auto decoder = VideoDecoder::open(*reader, *track, &error, args.has("software"));
    if (!decoder) return error;
    std::vector<uint8_t> picture;
    uint32_t count = decoder->frames();
    for (uint32_t n = 0; n < count; ++n) {
        Frame frame = decoder->frame(n);
        if (!frame || !pictureBytes(args, frame, picture)) return "frame " + std::to_string(n) + " did not decode";
        if (args.has("times")) {
            if (fprintf(out, "%.6f\n", double(frame.pts - track->mediaStart + track->delay) / track->timescale) < 0) return "output closed";
        } else if (kept) {
            kept->insert(kept->end(), picture.begin(), picture.end());
        } else if (fwrite(picture.data(), 1, picture.size(), out) != picture.size()) {
            return "output closed";
        }
    }
    return "";
}

int decode(const Args& args) {
    if (args.plain.empty()) return fail("decode needs a file");
    const size_t threads = size_t(std::clamp<long>(args.number("threads", 1), 1, 64));
    if (threads == 1) {
        std::string error = decodeAll(args, stdout, nullptr);
        return error.empty() ? 0 : fail(error);
    }
    std::vector<std::vector<uint8_t>> pictures(threads);
    std::vector<std::string> errors(threads);
    std::vector<std::thread> crew;
    for (size_t t = 0; t < threads; ++t) crew.emplace_back([&, t] { errors[t] = decodeAll(args, nullptr, &pictures[t]); });
    for (std::thread& worker : crew) worker.join();
    for (size_t t = 0; t < threads; ++t) {
        if (!errors[t].empty()) return fail("thread " + std::to_string(t) + ": " + errors[t]);
        if (pictures[t] != pictures[0]) return fail("thread " + std::to_string(t) + " decoded different pictures");
    }
    return fwrite(pictures[0].data(), 1, pictures[0].size(), stdout) == pictures[0].size() ? 0 : fail("output closed");
}

int frames(const Args& args) {
    if (args.plain.empty() || !args.has("list")) return fail("frames needs a file and --list a,b,c");
    std::string error;
    auto reader = Reader::open(args.plain[0], &error);
    if (!reader) return fail(error);
    const Track* track = reader->first(Kind::Video);
    if (!track) return fail("no video track");
    auto decoder = VideoDecoder::open(*reader, *track, &error, args.has("software"));
    if (!decoder) return fail(error);
    std::vector<uint8_t> picture;
    std::vector<double> times;
    std::string list = args.get("list");
    size_t at = 0;
    while (at < list.size()) {
        size_t comma = list.find(',', at);
        if (comma == std::string::npos) comma = list.size();
        uint32_t n = uint32_t(atol(list.substr(at, comma - at).c_str()));
        at = comma + 1;
        uint64_t before = decoder->fed();
        double start = now();
        Frame frame = decoder->frame(n);
        if (!frame || !pictureBytes(args, frame, picture)) return fail("frame " + std::to_string(n) + " did not decode");
        double spent = (now() - start) * 1000;
        times.push_back(spent);
        fprintf(stderr, "seek %u ms %.2f fed %llu\n", n, spent, (unsigned long long)(decoder->fed() - before));
        if (fwrite(picture.data(), 1, picture.size(), stdout) != picture.size()) return fail("output closed");
    }
    if (!times.empty()) {
        std::sort(times.begin(), times.end());
        double sum = 0;
        for (double t : times) sum += t;
        fprintf(stderr, "seeks %zu mean_ms %.2f median_ms %.2f max_ms %.2f\n", times.size(), sum / times.size(), times[times.size() / 2], times.back());
    }
    return 0;
}

int bench(const Args& args) {
    if (args.plain.empty()) return fail("bench needs a file");
    std::string error;
    auto reader = Reader::open(args.plain[0], &error);
    if (!reader) return fail(error);
    const Track* track = reader->first(Kind::Video);
    if (!track) return fail("no video track");
    auto decoder = VideoDecoder::open(*reader, *track, &error, args.has("software"));
    if (!decoder) return fail(error);
    std::string mode = args.get("mode", "async");
    double start = now();
    uint64_t count = 0;
    if (mode == "copy") {
        std::vector<uint8_t> picture;
        for (uint32_t n = 0; n < decoder->frames(); ++n) {
            Frame frame = decoder->frame(n);
            if (!frame || !pictureBytes(args, frame, picture)) return fail("frame " + std::to_string(n) + " did not decode");
            ++count;
        }
    } else if (mode == "frames") {
        for (uint32_t n = 0; n < decoder->frames(); ++n) {
            if (!decoder->frame(n)) return fail("frame " + std::to_string(n) + " did not decode");
            ++count;
        }
    } else {
        count = decoder->run(mode == "async");
    }
    double spent = now() - start;
    printf("mode %s frames %llu seconds %.3f fps %.1f\n", mode.c_str(), (unsigned long long)count, spent, count / spent);
    return 0;
}

int encode(const Args& args) {
    if (args.plain.empty() || !args.has("video") || !args.has("size")) return fail("encode needs an output file, --video raw.yuv and --size WxH");
    int width = 0, height = 0;
    if (sscanf(args.get("size").c_str(), "%dx%d", &width, &height) != 2 || width <= 0 || height <= 0 || width > 16384 || height > 16384) return fail("bad --size");
    int64_t num = 30, den = 1;
    if (!frameRateFrom(args.get("fps", "30"), num, den)) return fail("bad --fps");
    FILE* video = args.get("video") == "-" ? stdin : openFile(args.get("video").c_str(), "rb");
    if (!video) return fail("cannot open the raw video");
    bool redFirst = args.get("format", "i420") == "rgb0";
    bool bgra = redFirst || args.get("format", "i420") == "bgra";
    bool piped = args.get("video") == "-";
    size_t frameSize = bgra ? size_t(width) * height * 4 : size_t(width) * height + 2 * size_t((width + 1) / 2) * ((height + 1) / 2);
    long available = 0x7FFFFFFF;
    if (!piped) {
        fseeko(video, 0, SEEK_END);
        available = long(ftello(video) / int64_t(frameSize));
        fseeko(video, 0, SEEK_SET);
    }
    long total = std::min(available, args.number("frames", available));
    uint32_t codec = videoCodec(args);
    if (!codec) return fail("--codec is h264, hevc, av1, vp9 or apv");

    std::string error;
    EncodeSpec spec;
    spec.width = width;
    spec.height = height;
    spec.timescale = uint32_t(num);
    spec.fps = double(num) / den;
    spec.bitrate = int(args.number("bitrate", 8000000));
    spec.keyInterval = int(args.number("gop", long(spec.fps + 0.5)));
    spec.codec = codec;
    spec.speed = int(args.number("speed", -1));
    spec.reorder = !args.has("no-reorder");
    spec.software = args.has("software");
    spec.bgra = bgra;
    spec.color.primaries = int(args.number("primaries", 1));
    spec.color.transfer = int(args.number("transfer", 1));
    spec.color.matrix = int(args.number("matrix", 1));
    auto encoder = VideoEncoder::open(spec, &error);
    if (!encoder) return fail(error);
    auto writer = openOutput(args.plain[0], &error);
    if (!writer) return fail(error);

    TrackSpec picture;
    picture.kind = Kind::Video;
    picture.codec = codec;
    picture.timescale = uint32_t(num);
    picture.width = width;
    picture.height = height;
    picture.color = spec.color;
    int videoTrack = writer->add(picture);

    FILE* audio = nullptr;
    std::unique_ptr<AacEncoder> aac;
    int audioTrack = -1;
    int rate = int(args.number("rate", 48000)), channels = int(args.number("channels", 2));
    long soundFrames = 0;
    int step = 1024;
    bool opus = args.get("acodec", "aac") == "opus";
#ifdef ABSENT_OPUS
    std::unique_ptr<OpusEncoder> voice;
#endif
    if (args.has("audio")) {
        audio = openFile(args.get("audio").c_str(), "rb");
        if (!audio) return fail("cannot open the raw audio");
        if (opus) {
#ifdef ABSENT_OPUS
            if (rate != 48000) return fail("Opus needs 48000 Hz input");
            voice = OpusEncoder::open(channels, int(args.number("abitrate", 128000)), &error);
            if (!voice) return fail(error);
            step = 960;
#else
            return fail("built without Opus");
#endif
        } else {
            aac = AacEncoder::open(rate, channels, int(args.number("abitrate", 160000)), &error);
            if (!aac) return fail(error);
        }
        fseeko(audio, 0, SEEK_END);
        soundFrames = long(ftello(audio) / int64_t(channels * 2));
        fseeko(audio, 0, SEEK_SET);
        if (!piped) soundFrames = std::min(soundFrames, long(double(total) * den / num * rate + 0.5));
        TrackSpec sound;
        sound.kind = Kind::Audio;
        sound.timescale = uint32_t(rate);
        sound.sampleRate = rate;
        sound.channels = channels;
        sound.length = soundFrames;
        if (aac) {
            sound.codec = fourcc("mp4a");
            sound.configType = fourcc("esds");
            sound.config = aac->config();
            sound.skip = aac->priming();
        }
#ifdef ABSENT_OPUS
        if (voice) {
            sound.codec = fourcc("Opus");
            sound.configType = fourcc("OpHd");
            sound.config = voice->config();
            sound.skip = voice->priming();
        }
#endif
        audioTrack = writer->add(sound);
    }
    auto sound = [&](const int16_t* pcm, size_t count, bool last, const AudioSink& sink) {
#ifdef ABSENT_OPUS
        if (voice) return last ? voice->finish(sink) : voice->encode(pcm, count, sink);
#endif
        return last ? aac->finish(sink) : aac->encode(pcm, count, sink);
    };

    int64_t soundPackets = 0;
    AudioSink sink = [&](const uint8_t* data, size_t size) {
        writer->write(audioTrack, data, size, soundPackets * step, soundPackets * step, uint32_t(step), true);
        ++soundPackets;
    };
    bool configured = false;
    auto drain = [&] {
        Packet packet;
        while (encoder->take(packet)) {
            if (!configured) {
                writer->configure(videoTrack, encoder->configType(), encoder->config());
                configured = true;
            }
            writer->write(videoTrack, packet.data.data(), packet.data.size(), packet.pts, packet.dts, packet.duration ? packet.duration : uint32_t(den), packet.sync);
        }
    };

    std::vector<uint8_t> raw(frameSize);
    std::vector<int16_t> pcm;
    long soundDone = 0;
    double start = now();
    long done = 0;
    for (long n = 0; n < total; ++n) {
        size_t got = 0;
        while (got < frameSize) {
            size_t more = fread(raw.data() + got, 1, frameSize - got, video);
            if (!more) break;
            got += more;
        }
        if (got != frameSize) {
            if (piped && got == 0) break;
            return fail("raw video ended early");
        }
        ++done;
        if (!(bgra ? encoder->encodeBGRA(raw.data(), n * den, den, redFirst) : encoder->encodeI420(raw.data(), n * den, den))) return fail("the encoder refused a frame");
        if (audio) {
            long want = std::min(soundFrames, long(double(n + 1) * den / num * rate)) - soundDone;
            if (want > 0) {
                pcm.resize(size_t(want) * channels);
                size_t got = fread(pcm.data(), size_t(channels) * 2, size_t(want), audio);
                if (!sound(pcm.data(), got, false, sink)) return fail("the audio encoder failed");
                soundDone += long(got);
            }
        }
        drain();
    }
    if (!encoder->finish()) return fail("the encoder failed");
    drain();
    total = done;
    while (audio && soundDone < soundFrames) {
        long want = std::min<long>(soundFrames - soundDone, rate);
        pcm.resize(size_t(want) * channels);
        size_t got = fread(pcm.data(), size_t(channels) * 2, size_t(want), audio);
        if (!got) break;
        if (!sound(pcm.data(), got, false, sink)) return fail("the audio encoder failed");
        soundDone += long(got);
    }
    if (audio && !sound(nullptr, 0, true, sink)) return fail("the audio encoder failed");
    if (!writer->finish(&error)) return fail(error);
    double spent = now() - start;
    fprintf(stderr, "encoded %ld frames with %s in %.3f s (%.1f fps)\n", total, encoder->backend(), spent, total / spent);
    return 0;
}

int transcode(const Args& args) {
    if (args.plain.size() < 2) return fail("transcode needs an input and an output file");
    std::string error;
    auto reader = Reader::open(args.plain[0], &error);
    if (!reader) return fail(error);
    const Track* track = reader->first(Kind::Video);
    if (!track) return fail("no video track");
    auto decoder = VideoDecoder::open(*reader, *track, &error, args.has("software"));
    if (!decoder) return fail(error);
    uint32_t codec = videoCodec(args);
    if (!codec) return fail("--codec is h264, hevc, av1, vp9 or apv");
    EncodeSpec spec;
    spec.width = track->width;
    spec.height = track->height;
    spec.timescale = track->timescale;
    spec.fps = track->rate();
    spec.bitrate = int(args.number("bitrate", 8000000));
    spec.keyInterval = int(args.number("gop", long(spec.fps + 0.5)));
    spec.codec = codec;
    spec.speed = int(args.number("speed", -1));
    spec.reorder = !args.has("no-reorder");
    spec.software = args.has("software");
    auto encoder = VideoEncoder::open(spec, &error);
    if (!encoder) return fail(error);
    auto writer = openOutput(args.plain[1], &error);
    if (!writer) return fail(error);
    TrackSpec picture;
    picture.kind = Kind::Video;
    picture.codec = codec;
    picture.timescale = track->timescale;
    picture.width = track->width;
    picture.height = track->height;
    picture.rotation = track->rotation;
    int videoTrack = writer->add(picture);
    const Track* sound = reader->first(Kind::Audio);
    std::unique_ptr<Copier> copier;
    if (sound && !sound->config.empty()) copier.reset(new Copier{*reader, *writer, *sound, writer->add(specOf(*sound))});
    bool configured = false;
    auto drain = [&] {
        Packet packet;
        while (encoder->take(packet)) {
            if (!configured) {
                writer->configure(videoTrack, encoder->configType(), encoder->config());
                configured = true;
            }
            writer->write(videoTrack, packet.data.data(), packet.data.size(), packet.pts, packet.dts, packet.duration, packet.sync);
        }
    };
    double start = now();
    uint32_t count = decoder->frames();
    for (uint32_t n = 0; n < count; ++n) {
        Frame frame = decoder->frame(n);
        if (!frame) return fail("frame " + std::to_string(n) + " did not decode");
        if (!encoder->encode(frame, frame.pts - track->mediaStart, frame.duration)) return fail("the encoder refused a frame");
        drain();
        if (copier && !copier->until(double(frame.pts - track->mediaStart) / track->timescale)) return fail("copying audio failed");
    }
    if (!encoder->finish()) return fail("the encoder failed");
    drain();
    if (copier && !copier->until(1e299)) return fail("copying audio failed");
    if (!writer->finish(&error)) return fail(error);
    double spent = now() - start;
    fprintf(stderr, "transcoded %u frames in %.3f s (%.1f fps)\n", count, spent, count / spent);
    return 0;
}

int remux(const Args& args) {
    if (args.plain.size() < 2) return fail("remux needs an input and an output file");
    std::string error;
    auto reader = Reader::open(args.plain[0], &error);
    if (!reader) return fail(error);
    auto writer = Writer::open(args.plain[1], &error);
    if (!writer) return fail(error);
    std::vector<Copier> copiers;
    for (const Track& t : reader->tracks()) {
        if (t.kind == Kind::Other || t.config.empty() || t.samples.empty()) continue;
        if (t.kind == Kind::Audio && args.has("video-only")) continue;
        copiers.push_back(Copier{*reader, *writer, t, writer->add(specOf(t))});
    }
    if (copiers.empty()) return fail("nothing to copy");
    for (;;) {
        Copier* best = nullptr;
        for (Copier& c : copiers) if (c.next < c.track.samples.size() && (!best || c.time() < best->time())) best = &c;
        if (!best) break;
        if (!best->step()) return fail("copying failed");
    }
    if (!writer->finish(&error)) return fail(error);
    return 0;
}

int idct1180(const Args&) {
    double c[8][8];
    for (int k = 0; k < 8; ++k)
        for (int n = 0; n < 8; ++n) c[k][n] = (k ? 0.5 : 0.5 / std::sqrt(2.0)) * std::cos((2 * n + 1) * k * M_PI / 16);
    const int ranges[3][2] = {{256, 255}, {5, 5}, {300, 300}};
    bool all = true;
    for (int sign = 1; sign >= -1; sign -= 2) {
        for (const auto& range : ranges) {
            uint64_t seed = 1;
            auto random = [&](long low, long high) {
                seed = (seed * 1103515245 + 12345) & 0xffffffff;
                const double x = double(seed & 0x7ffffffe) / double(0x7fffffff) * double(low + high + 1);
                return long(x) - low;
            };
            double error[64] = {}, square[64] = {};
            int peak = 0;
            for (int b = 0; b < 10000; ++b) {
                double pixels[64], coefficients[64];
                int16_t block[64];
                for (double& p : pixels) p = double(random(range[0], range[1]) * sign);
                for (int v = 0; v < 8; ++v)
                    for (int u = 0; u < 8; ++u) {
                        double sum = 0;
                        for (int y = 0; y < 8; ++y)
                            for (int x = 0; x < 8; ++x) sum += pixels[y * 8 + x] * c[v][y] * c[u][x];
                        coefficients[v * 8 + u] = std::clamp(std::floor(sum + 0.5), -2048.0, 2047.0);
                        block[v * 8 + u] = int16_t(coefficients[v * 8 + u]);
                    }
                int32_t ours[64];
                absent::mpv::idct(block, ours);
                for (int y = 0; y < 8; ++y)
                    for (int x = 0; x < 8; ++x) {
                        double sum = 0;
                        for (int v = 0; v < 8; ++v)
                            for (int u = 0; u < 8; ++u) sum += coefficients[v * 8 + u] * c[v][y] * c[u][x];
                        const int want = int(std::clamp(std::floor(sum + 0.5), -256.0, 255.0));
                        const int got = std::clamp(ours[y * 8 + x], -256, 255);
                        const int e = got - want;
                        peak = std::max(peak, std::abs(e));
                        error[y * 8 + x] += e;
                        square[y * 8 + x] += e * e;
                    }
            }
            double pmse = 0, omse = 0, pme = 0, ome = 0;
            for (int i = 0; i < 64; ++i) {
                pmse = std::max(pmse, square[i] / 10000);
                omse += square[i];
                pme = std::max(pme, std::fabs(error[i]) / 10000);
                ome += error[i];
            }
            omse /= 640000;
            ome = std::fabs(ome) / 640000;
            const bool ok = peak <= 1 && pmse <= 0.06 && omse <= 0.02 && pme <= 0.015 && ome <= 0.0015;
            all = all && ok;
            printf("range -%d..%d sign %d: peak %d pmse %.4f omse %.4f pme %.4f ome %.5f %s\n", range[0], range[1], sign, peak, pmse, omse, pme, ome, ok ? "meets IEEE 1180" : "FAILS IEEE 1180");
        }
    }
    int16_t zero[64] = {};
    int32_t out[64];
    absent::mpv::idct(zero, out);
    for (int32_t v : out) all = all && v == 0;
    return all ? 0 : 1;
}

int alphaEncode(const Args& args) {
    if (args.plain.empty()) return fail("alphaencode needs an output .mov or .webm");
    const std::string out = args.plain[0];
    const bool mov = out.size() > 4 && out.compare(out.size() - 4, 4, ".mov") == 0;
    int width = 0, height = 0;
    if (sscanf(args.get("size", "320x240").c_str(), "%dx%d", &width, &height) != 2) return fail("--size WxH");
    const int fps = int(args.number("fps", 30)), count = int(args.number("frames", 60));
    EncodeSpec spec;
    spec.width = width;
    spec.height = height;
    spec.timescale = uint32_t(fps);
    spec.fps = fps;
    spec.keyInterval = fps;
    spec.bitrate = int(args.number("bitrate", 4000000));
    spec.codec = mov ? fourcc("ap4h") : fourcc("vp09");
    std::string error;
    auto encoder = AlphaEncoder::open(spec, &error);
    if (!encoder) return fail(error);
    auto writer = Writer::open(out, &error);
    if (!writer) return fail(error);
    TrackSpec track;
    track.codec = spec.codec;
    track.timescale = spec.timescale;
    track.width = width;
    track.height = height;
    track.alpha = true;
    const int index = writer->add(track);
    if (index < 0) return fail("the writer refused the track");
    std::vector<uint8_t> rgba(size_t(width) * size_t(height) * 4);
    Packet packet;
    auto drain = [&] {
        while (encoder->take(packet))
            if (!writer->writeAlpha(index, packet.data.data(), packet.data.size(), packet.alpha, packet.pts, packet.dts, packet.duration, packet.sync)) return false;
        return true;
    };
    for (int n = 0; n < count; n++) {
        for (int y = 0; y < height; y++)
            for (int x = 0; x < width; x++) {
                uint8_t* px = &rgba[(size_t(y) * size_t(width) + size_t(x)) * 4];
                px[0] = uint8_t(255 * x / width);
                px[1] = uint8_t(255 * y / height);
                px[2] = uint8_t((n * 8 + x / 4) & 255);
                px[3] = uint8_t(255 * x / width);
            }
        if (!encoder->encodeRGBA(rgba.data(), false, n, 1) || !drain()) return fail("encoding failed");
    }
    if (!encoder->finish() || !drain()) return fail("encoding failed");
    return writer->finish(&error) ? 0 : fail(error);
}

int listEncoders(const Args&) {
    for (const EncoderInfo& e : encoders()) printf("%s %s %s %s\n", e.name.c_str(), fourccText(e.codec).c_str(), e.kind == Kind::Video ? "video" : "audio", e.hardware ? "hardware" : "software");
    return 0;
}

Register idct1180Command("idct1180", idct1180);
Register encodersCommand("encoders", listEncoders);
Register alphaEncodeCommand("alphaencode", alphaEncode);
Register probeCommand("probe", probe);
Register decodeCommand("decode", decode);
Register framesCommand("frames", frames);
Register benchCommand("bench", bench);
Register encodeCommand("encode", encode);
Register transcodeCommand("transcode", transcode);
Register remuxCommand("remux", remux);

}

}
