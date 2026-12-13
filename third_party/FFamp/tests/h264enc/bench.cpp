#include "avcenc/avcenc.h"
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>

using namespace absent;

namespace {

void writeAnnexB(FILE* out, const uint8_t* unit, size_t size) {
    static const uint8_t start[4] = {0, 0, 0, 1};
    fwrite(start, 1, 4, out);
    fwrite(unit, 1, size, out);
}

}

int main(int argc, char** argv) {
    if (argc < 5) {
        fprintf(stderr, "usage: h264enc_bench in.yuv WxH out.264 [--qp n] [--bitrate b] [--fps f] [--key n] [--frames n] [--threads n] [--speed n] [--recon r.yuv] [--bframes]\n");
        return 2;
    }
    const char* inPath = argv[1];
    int width = 0, height = 0;
    if (sscanf(argv[2], "%dx%d", &width, &height) != 2) return 2;
    const char* outPath = argv[3];
    avc::Config config;
    config.width = width;
    config.height = height;
    config.timescale = 90000;
    const char* reconPath = nullptr;
    long maxFrames = -1;
    for (int i = 4; i < argc; ++i) {
        std::string a = argv[i];
        auto next = [&]() { return i + 1 < argc ? argv[++i] : ""; };
        if (a == "--qp") config.qp = atoi(next());
        else if (a == "--bitrate") config.bitrate = atoi(next());
        else if (a == "--fps") config.fps = atof(next());
        else if (a == "--key") config.keyInterval = atoi(next());
        else if (a == "--frames") maxFrames = atol(next());
        else if (a == "--threads") config.threads = atoi(next());
        else if (a == "--speed") config.speed = atoi(next());
        else if (a == "--recon") reconPath = next();
        else if (a == "--bframes") config.bframes = true;
        else if (a == "--tree") config.treeStrength = atof(next());
        else if (a == "--primaries") config.color.primaries = atoi(next());
        else if (a == "--transfer") config.color.transfer = atoi(next());
        else if (a == "--matrix") config.color.matrix = atoi(next());
    }
    FILE* in = fopen(inPath, "rb");
    FILE* out = fopen(outPath, "wb");
    FILE* recon = reconPath ? fopen(reconPath, "wb") : nullptr;
    if (!in || !out) return 1;
    if (recon) {
        config.recon = [&](const avc::Plane& y, const avc::Plane& u, const avc::Plane& v) {
            for (int r = 0; r < height; ++r) fwrite(y.at(0, r), 1, size_t(width), recon);
            for (int r = 0; r < height / 2; ++r) fwrite(u.at(0, r), 1, size_t(width / 2), recon);
            for (int r = 0; r < height / 2; ++r) fwrite(v.at(0, r), 1, size_t(width / 2), recon);
        };
    }
    if (getenv("H264ENC_TRACE")) config.log = [](const std::string& line) { fprintf(stderr, "%s\n", line.c_str()); };
    avc::Encoder encoder;
    std::string error;
    if (!encoder.open(config, &error)) {
        fprintf(stderr, "open: %s\n", error.c_str());
        return 1;
    }
    std::vector<uint8_t> avcc = encoder.avcConfig();
    size_t at = 6;
    for (int list = 0; list < 2 && at < avcc.size(); ++list) {
        const int count = list == 0 ? (avcc[5] & 31) : avcc[at++];
        for (int i = 0; i < count; ++i) {
            const size_t n = size_t(avcc[at]) << 8 | avcc[at + 1];
            writeAnnexB(out, avcc.data() + at + 2, n);
            at += 2 + n;
        }
    }
    const size_t frameSize = size_t(width) * size_t(height) * 3 / 2;
    std::vector<uint8_t> frame(frameSize);
    size_t bytes = 0;
    long frames = 0;
    auto sink = [&](Packet&& p) {
        size_t o = 0;
        while (o + 4 <= p.data.size()) {
            const size_t n = size_t(p.data[o]) << 24 | size_t(p.data[o + 1]) << 16 | size_t(p.data[o + 2]) << 8 | p.data[o + 3];
            writeAnnexB(out, p.data.data() + o + 4, n);
            o += 4 + n;
        }
        bytes += p.data.size();
    };
    const auto begin = std::chrono::steady_clock::now();
    while ((maxFrames < 0 || frames < maxFrames) && fread(frame.data(), 1, frameSize, in) == frameSize) {
        const uint8_t* planes[3] = {frame.data(), frame.data() + size_t(width) * height, frame.data() + size_t(width) * height * 5 / 4};
        const size_t strides[3] = {size_t(width), size_t(width / 2), size_t(width / 2)};
        if (!encoder.encode(planes, strides, frames * 3000, sink)) return 1;
        ++frames;
    }
    encoder.finish(sink);
    const double seconds = std::chrono::duration<double>(std::chrono::steady_clock::now() - begin).count();
    const double fps = config.fps > 0 ? config.fps : 30;
    fprintf(stderr, "frames %ld bytes %zu kbps %.1f encode_fps %.2f\n", frames, bytes, frames ? bytes * 8.0 * fps / frames / 1000.0 : 0.0, frames / seconds);
    if (getenv("H264ENC_STATS")) fprintf(stderr, "%s\n", encoder.stats().c_str());
    fclose(in);
    fclose(out);
    if (recon) fclose(recon);
    return 0;
}
