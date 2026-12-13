#include "avcenc.h"
#include "parallel.h"
#include "soft_video.h"
#include <algorithm>

namespace absent {

namespace {

struct OwnH264Encoder : SoftEncoder {
    avc::Encoder encoder;
    std::vector<uint8_t> avcc;

    const char* name() const override { return "ffamp-h264"; }
    uint32_t configType() const override { return fourcc("avcC"); }
    std::vector<uint8_t> config() const override { return avcc; }

    bool encode(const Picture& picture, int64_t pts, int64_t, const PacketSink& sink) override {
        if (picture.bits != 8 || picture.interleaved || !picture.plane[0] || !picture.plane[1] || !picture.plane[2]) return false;
        const uint8_t* planes[3] = {picture.plane[0], picture.plane[1], picture.plane[2]};
        const size_t strides[3] = {picture.stride[0], picture.stride[1], picture.stride[2]};
        return encoder.encode(planes, strides, pts, sink);
    }

    bool finish(const PacketSink& sink) override { return encoder.finish(sink); }
};

}

std::unique_ptr<SoftEncoder> openOwnH264(const EncodeSpec& spec, std::string* error) {
    if (spec.width % 2 || spec.height % 2) {
        if (error) *error = "the H.264 software encoder needs an even width and height";
        return nullptr;
    }
    avc::Config config;
    config.width = spec.width;
    config.height = spec.height;
    config.timescale = spec.timescale ? spec.timescale : 90000;
    config.fps = spec.fps > 0 ? spec.fps : 30;
    config.bitrate = spec.bitrate > 0 ? spec.bitrate : 0;
    config.qp = 23;
    config.keyInterval = std::max(1, spec.keyInterval);
    config.bframes = spec.reorder;
    config.threads = encoderThreads();
    config.speed = spec.speed < 0 ? 1 : std::clamp(spec.speed, 0, 3);
    config.color = spec.color;
    config.color.full = false;
    auto encoder = std::make_unique<OwnH264Encoder>();
    if (!encoder->encoder.open(config, error)) return nullptr;
    encoder->avcc = encoder->encoder.avcConfig();
    if (encoder->avcc.empty()) {
        if (error) *error = "the H.264 software encoder gave no headers";
        return nullptr;
    }
    return encoder;
}

}
