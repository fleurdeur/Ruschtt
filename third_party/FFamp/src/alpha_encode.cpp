#include "soft_video.h"
#include <algorithm>
#include <cmath>
#include <deque>
#include <map>

namespace absent {

struct AlphaEncoder::Impl {
    EncodeSpec spec;
    std::unique_ptr<SoftEncoder> colour, veil;
    std::vector<uint8_t> straight, planar, mask;
    std::vector<uint16_t> wide;
    std::deque<Packet> pictures;
    std::map<int64_t, std::vector<uint8_t>> masks;

    PacketSink keepPicture() {
        return [this](Packet&& packet) { pictures.push_back(std::move(packet)); };
    }
    PacketSink keepMask() {
        return [this](Packet&& packet) { masks[packet.pts] = std::move(packet.data); };
    }

    Picture i420(const uint8_t* data) const {
        Picture p;
        p.width = spec.width;
        p.height = spec.height;
        p.chromaWidth = (spec.width + 1) / 2;
        p.chromaHeight = (spec.height + 1) / 2;
        p.plane[0] = data;
        p.plane[1] = data + size_t(p.width) * size_t(p.height);
        p.plane[2] = p.plane[1] + size_t(p.chromaWidth) * size_t(p.chromaHeight);
        p.stride[0] = size_t(p.width);
        p.stride[1] = p.stride[2] = size_t(p.chromaWidth);
        return p;
    }

    void unpremultiply(const uint8_t* rgba, bool premultiplied) {
        const size_t count = size_t(spec.width) * size_t(spec.height);
        straight.assign(rgba, rgba + count * 4);
        mask.resize(count);
        for (size_t i = 0; i < count; i++) {
            uint8_t* px = &straight[i * 4];
            const unsigned a = px[3];
            mask[i] = uint8_t(a);
            if (!a) {
                px[0] = px[1] = px[2] = 0;
            } else if (premultiplied && a < 255) {
                for (int c = 0; c < 3; c++) px[c] = uint8_t(std::min(255u, (px[c] * 255u + a / 2) / a));
            }
        }
    }

    bool proRes(int64_t pts, int64_t duration) {
        const int w = spec.width, h = spec.height;
        const size_t count = size_t(w) * size_t(h);
        wide.resize(count * 3);
        inParallel(h, [&](int from, int to) {
            for (int y = from; y < to; y++) {
                for (int x = 0; x < w; x++) {
                    const size_t i = size_t(y) * size_t(w) + size_t(x);
                    const double r = straight[i * 4], g = straight[i * 4 + 1], b = straight[i * 4 + 2];
                    const double luma = 0.2126 * r + 0.7152 * g + 0.0722 * b;
                    auto put = [](double v) { return uint16_t(std::clamp<long>(std::lround(v), 0, 4095)); };
                    wide[i] = put(256 + luma * 3504 / 255);
                    wide[count + i] = put(2048 + (b - luma) / 1.8556 * 3584 / 255);
                    wide[2 * count + i] = put(2048 + (r - luma) / 1.5748 * 3584 / 255);
                }
            }
        });
        Picture p;
        p.width = p.chromaWidth = w;
        p.height = p.chromaHeight = h;
        p.bits = 12;
        for (int i = 0; i < 3; i++) {
            p.plane[i] = reinterpret_cast<const uint8_t*>(wide.data() + size_t(i) * count);
            p.stride[i] = size_t(w) * 2;
        }
        p.alpha = mask.data();
        p.alphaStride = size_t(w);
        return colour->encode(p, pts, duration, keepPicture());
    }

    bool vp9(int64_t pts, int64_t duration) {
        const size_t luma = size_t(spec.width) * size_t(spec.height);
        const size_t chroma = size_t((spec.width + 1) / 2) * size_t((spec.height + 1) / 2);
        planar.resize(luma + 2 * chroma);
        bgraToI420(straight.data(), size_t(spec.width) * 4, spec.width, spec.height, planar.data(), true);
        if (!colour->encode(i420(planar.data()), pts, duration, keepPicture())) return false;
        std::copy(mask.begin(), mask.end(), planar.begin());
        std::fill(planar.begin() + long(luma), planar.end(), 128);
        return veil->encode(i420(planar.data()), pts, duration, keepMask());
    }
};

AlphaEncoder::AlphaEncoder() : impl(new Impl) {}
AlphaEncoder::~AlphaEncoder() = default;

std::unique_ptr<AlphaEncoder> AlphaEncoder::open(const EncodeSpec& spec, std::string* error) {
    if (spec.width <= 0 || spec.height <= 0 || spec.width > 16384 || spec.height > 16384 || !spec.timescale) {
        if (error) *error = "bad encoder settings";
        return nullptr;
    }
    std::unique_ptr<AlphaEncoder> encoder(new AlphaEncoder);
    Impl& e = *encoder->impl;
    e.spec = spec;
    e.spec.alpha = true;
    e.spec.bgra = false;
    if (spec.codec == fourcc("ap4h")) {
        e.colour = openProResEncoder(e.spec, error);
    } else if (spec.codec == fourcc("vp09")) {
        e.colour = openVpxEncoder(e.spec, error);
        EncodeSpec matte = e.spec;
        matte.bitrate = std::max(spec.bitrate / 2, 1000);
        if (e.colour) e.veil = openVpxEncoder(matte, error);
        if (!e.veil) e.colour.reset();
    } else if (error) {
        *error = "this codec cannot hold transparency";
    }
    if (!e.colour) return nullptr;
    return encoder;
}

bool AlphaEncoder::encodeRGBA(const uint8_t* rgba, bool premultiplied, int64_t pts, int64_t duration) {
    impl->unpremultiply(rgba, premultiplied);
    return impl->veil ? impl->vp9(pts, duration) : impl->proRes(pts, duration);
}

bool AlphaEncoder::finish() {
    if (!impl->colour->finish(impl->keepPicture())) return false;
    return !impl->veil || impl->veil->finish(impl->keepMask());
}

bool AlphaEncoder::take(Packet& out) {
    Impl& e = *impl;
    if (e.pictures.empty()) return false;
    if (e.veil) {
        auto found = e.masks.find(e.pictures.front().pts);
        if (found == e.masks.end()) return false;
        e.pictures.front().alpha = std::move(found->second);
        e.masks.erase(found);
    }
    out = std::move(e.pictures.front());
    e.pictures.pop_front();
    return true;
}

const char* AlphaEncoder::backend() const { return impl->colour->name(); }

}
