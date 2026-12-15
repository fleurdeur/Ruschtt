#include "soft_video.h"
#include "parallel.h"
#include <algorithm>
#include <array>
#include <cmath>
#include <cstring>
#include <vector>

namespace absent {

namespace {

constexpr uint8_t kScan[64] = {
    0, 1, 8, 9, 2, 3, 10, 11, 16, 17, 24, 25, 18, 19, 26, 27, 4, 5, 12, 20, 13, 6, 7, 14, 21, 28, 29, 22, 15, 23, 30, 31,
    32, 33, 40, 48, 41, 34, 35, 42, 49, 56, 57, 50, 43, 36, 37, 44, 51, 58, 59, 52, 45, 38, 39, 46, 53, 60, 61, 54, 47, 55, 62, 63};
constexpr uint8_t kDcCodebook[7] = {0x04, 0x28, 0x28, 0x4D, 0x4D, 0x70, 0x70};
constexpr uint8_t kRunToCodebook[16] = {0x06, 0x06, 0x05, 0x05, 0x04, 0x29, 0x29, 0x29, 0x29, 0x28, 0x28, 0x28, 0x28, 0x28, 0x28, 0x4C};
constexpr uint8_t kLevelToCodebook[10] = {0x04, 0x0A, 0x05, 0x06, 0x04, 0x28, 0x28, 0x28, 0x28, 0x4C};
constexpr int kScales[] = {1, 2, 3, 4, 5, 6, 8, 10, 12, 16, 20, 24, 32, 40, 48, 64, 80, 96, 128};
constexpr int kSliceMbs = 8;
constexpr int kStep = 4;
constexpr size_t kBudgetPerMb = 170;

struct Basis {
    double c[8][8];
    Basis() {
        for (int k = 0; k < 8; k++)
            for (int n = 0; n < 8; n++) c[k][n] = (k ? 0.5 : std::sqrt(0.125)) * std::cos((2 * n + 1) * k * M_PI / 16);
    }
};
const Basis kBasis;

class BitWriter {
public:
    explicit BitWriter(std::vector<uint8_t>& out) : out(out) {}
    void put(int n, uint32_t value) {
        if (n <= 0) return;
        bits = (bits << n) | (value & (n == 32 ? 0xFFFFFFFFu : (1u << n) - 1));
        used += n;
        while (used >= 8) {
            out.push_back(uint8_t(bits >> (used - 8)));
            used -= 8;
        }
    }
    void flush() {
        if (used) put(8 - used, 0);
    }

private:
    std::vector<uint8_t>& out;
    uint64_t bits = 0;
    int used = 0;
};

void codeword(BitWriter& out, unsigned codebook, unsigned value) {
    const unsigned switchBits = (codebook & 3) + 1, rice = codebook >> 5, exp = (codebook >> 2) & 7, switchValue = switchBits << rice;
    if (value >= switchValue) {
        value -= switchValue - (1u << exp);
        const int top = 31 - __builtin_clz(value);
        out.put(top - int(exp) + int(switchBits), 0);
        out.put(top + 1, value);
    } else {
        const unsigned zeros = value >> rice;
        out.put(int(zeros), 0);
        out.put(1, 1);
        out.put(int(rice), value & ((1u << rice) - 1));
    }
}

unsigned signedCode(int value) { return value >= 0 ? unsigned(value) << 1 : (unsigned(-value) << 1) - 1; }

void coefficients(BitWriter& out, const int* q, int blocks) {
    int previous = q[0];
    codeword(out, 0xB8, signedCode(previous));
    unsigned code = 5;
    int sign = 0;
    for (int b = 1; b < blocks; b++) {
        const int dc = q[b * 64];
        const int delta = dc - previous;
        const int flipped = (delta ^ sign) - sign;
        const unsigned next = signedCode(flipped);
        codeword(out, kDcCodebook[std::min(code, 6u)], next);
        code = next;
        sign = delta < 0 ? -1 : 0;
        previous = dc;
    }
    unsigned run = 0, lastRun = 4, lastLevel = 2;
    for (int k = 1; k < 64; k++) {
        for (int b = 0; b < blocks; b++) {
            const int level = q[b * 64 + kScan[k]];
            if (!level) {
                run++;
                continue;
            }
            const unsigned size = unsigned(std::abs(level));
            codeword(out, kRunToCodebook[std::min(lastRun, 15u)], run);
            codeword(out, kLevelToCodebook[std::min(lastLevel, 9u)], size - 1);
            out.put(1, level < 0 ? 1 : 0);
            lastRun = run;
            lastLevel = size;
            run = 0;
        }
    }
}

void alphaDiff(BitWriter& out, int now, int before) {
    int diff = (now - before) & 0xFFFF;
    if (diff >= 0x10000 - 64) diff -= 0x10000;
    if (diff < -64 || diff > 64 || !diff) {
        out.put(1, 1);
        out.put(16, uint32_t(diff) & 0xFFFF);
    } else {
        out.put(1, 0);
        out.put(6, unsigned(std::abs(diff) - 1));
        out.put(1, diff < 0 ? 1 : 0);
    }
}

void alphaRun(BitWriter& out, int run) {
    if (!run) {
        out.put(1, 1);
        return;
    }
    out.put(1, 0);
    if (run < 16) out.put(4, unsigned(run));
    else out.put(15, unsigned(run));
}

void alphaPlane(BitWriter& out, const uint16_t* values, int count) {
    int before = 0xFFFF;
    int at = 0, run = 0;
    alphaDiff(out, values[at], before);
    before = values[at++];
    while (at < count) {
        const int now = values[at++];
        if (now != before) {
            alphaRun(out, run);
            alphaDiff(out, now, before);
            before = now;
            run = 0;
        } else {
            run++;
        }
    }
    if (run) alphaRun(out, run);
    else out.put(4, 1);
}

void forward(const double* in, double* out) {
    double rows[64];
    for (int y = 0; y < 8; y++)
        for (int k = 0; k < 8; k++) {
            double sum = 0;
            for (int n = 0; n < 8; n++) sum += kBasis.c[k][n] * in[y * 8 + n];
            rows[y * 8 + k] = sum;
        }
    for (int x = 0; x < 8; x++)
        for (int k = 0; k < 8; k++) {
            double sum = 0;
            for (int n = 0; n < 8; n++) sum += kBasis.c[k][n] * rows[n * 8 + x];
            out[k * 8 + x] = sum;
        }
}

struct SliceAt {
    int x = 0, y = 0, count = 0;
};

class ProResEncoder : public SoftEncoder {
public:
    ProResEncoder(int width, int height, bool alpha, const Color& color) : width(width), height(height), alpha(alpha), color(color) {
        mbWidth = (width + 15) / 16;
        mbHeight = (height + 15) / 16;
        for (int y = 0; y < mbHeight; y++) {
            int x = 0, mbs = kSliceMbs;
            while (x < mbWidth) {
                while (mbWidth - x < mbs) mbs >>= 1;
                slices.push_back({x, y, mbs});
                x += mbs;
            }
        }
    }

    const char* name() const override { return "ffamp-prores"; }
    uint32_t configType() const override { return 0; }
    std::vector<uint8_t> config() const override { return {}; }

    bool encode(const Picture& p, int64_t pts, int64_t duration, const PacketSink& sink) override {
        if (p.width != width || p.height != height || p.bits != 12 || p.chromaWidth != width || (alpha && !p.alpha)) return false;
        std::vector<std::vector<uint8_t>> coded(slices.size());
        parallelFor(slices.size(), [&](size_t i) { coded[i] = slice(p, slices[i]); });
        Packet packet;
        std::vector<uint8_t>& out = packet.data;
        out.reserve(1 << 16);
        auto u16 = [&](unsigned v) { out.push_back(uint8_t(v >> 8)); out.push_back(uint8_t(v)); };
        auto u32 = [&](uint32_t v) { u16(v >> 16); u16(v & 0xFFFF); };
        u32(0);
        out.insert(out.end(), {'i', 'c', 'p', 'f'});
        u16(148);
        u16(1);
        out.insert(out.end(), {'a', 'b', 's', 't'});
        u16(unsigned(width));
        u16(unsigned(height));
        out.push_back(0xC0);
        out.push_back(0);
        const bool known = color.known;
        out.push_back(uint8_t(known ? color.primaries : 1));
        out.push_back(uint8_t(known ? color.transfer : 1));
        out.push_back(uint8_t(known ? color.matrix : 1));
        out.push_back(alpha ? 2 : 0);
        out.push_back(0);
        out.push_back(3);
        out.insert(out.end(), 128, uint8_t(kStep));
        const size_t picture = out.size();
        out.push_back(8 << 3);
        u32(0);
        u16(unsigned(slices.size()));
        out.push_back(uint8_t(3 << 4));
        for (const auto& c : coded) u16(unsigned(c.size()));
        for (const auto& c : coded) out.insert(out.end(), c.begin(), c.end());
        const uint32_t pictureSize = uint32_t(out.size() - picture), frameSize = uint32_t(out.size());
        for (int i = 0; i < 4; i++) {
            out[picture + 1 + size_t(i)] = uint8_t(pictureSize >> (24 - 8 * i));
            out[size_t(i)] = uint8_t(frameSize >> (24 - 8 * i));
        }
        packet.pts = packet.dts = pts;
        packet.duration = uint32_t(std::max<int64_t>(duration, 1));
        packet.sync = true;
        sink(std::move(packet));
        return true;
    }

    bool finish(const PacketSink&) override { return true; }

private:
    int width, height;
    bool alpha;
    Color color;
    int mbWidth = 0, mbHeight = 0;
    std::vector<SliceAt> slices;

    uint16_t sample(const Picture& p, int plane, int x, int y) const {
        x = std::min(x, width - 1);
        y = std::min(y, height - 1);
        return reinterpret_cast<const uint16_t*>(p.plane[plane] + size_t(y) * p.stride[plane])[x];
    }

    std::vector<uint8_t> slice(const Picture& p, const SliceAt& s) const {
        const int blocks = s.count * 4;
        std::vector<double> dct(size_t(blocks) * 64 * 3);
        double pixels[64];
        for (int plane = 0; plane < 3; plane++) {
            for (int mb = 0; mb < s.count; mb++) {
                for (int b = 0; b < 4; b++) {
                    const int bx = plane ? b >> 1 : b & 1, by = plane ? b & 1 : b >> 1;
                    const int x0 = (s.x + mb) * 16 + bx * 8, y0 = s.y * 16 + by * 8;
                    for (int y = 0; y < 8; y++)
                        for (int x = 0; x < 8; x++) pixels[y * 8 + x] = double(sample(p, plane, x0 + x, y0 + y)) - 2048.0;
                    forward(pixels, &dct[(size_t(plane) * size_t(blocks) + size_t(mb) * 4 + size_t(b)) * 64]);
                }
            }
        }
        std::vector<uint8_t> veil;
        if (alpha) {
            const int across = s.count * 16;
            std::vector<uint16_t> values(size_t(across) * 16);
            for (int y = 0; y < 16; y++) {
                const int row = std::min(s.y * 16 + y, height - 1);
                const uint8_t* line = p.alpha + size_t(row) * p.alphaStride;
                for (int x = 0; x < across; x++) values[size_t(y) * size_t(across) + size_t(x)] = uint16_t(line[std::min(s.x * 16 + x, width - 1)] * 257);
            }
            BitWriter bits(veil);
            alphaPlane(bits, values.data(), int(values.size()));
            bits.flush();
        }
        const size_t budget = kBudgetPerMb * size_t(s.count);
        std::vector<uint8_t> out;
        std::vector<int> q(size_t(blocks) * 64);
        for (int scale : kScales) {
            out.assign(8, 0);
            size_t sizes[3];
            for (int plane = 0; plane < 3; plane++) {
                const double* from = &dct[size_t(plane) * size_t(blocks) * 64];
                const double step = double(kStep * scale);
                for (size_t i = 0; i < q.size(); i++) q[i] = int(std::lround(from[i] / step));
                const size_t before = out.size();
                BitWriter bits(out);
                coefficients(bits, q.data(), blocks);
                bits.flush();
                sizes[plane] = out.size() - before;
            }
            if (out.size() - 8 > budget && scale != kScales[std::size(kScales) - 1]) continue;
            out[0] = 8 << 3;
            out[1] = uint8_t(scale);
            for (int i = 0; i < 3; i++) {
                out[2 + 2 * size_t(i)] = uint8_t(sizes[i] >> 8);
                out[3 + 2 * size_t(i)] = uint8_t(sizes[i]);
            }
            break;
        }
        out.insert(out.end(), veil.begin(), veil.end());
        return out;
    }
};

}

std::unique_ptr<SoftEncoder> openProResEncoder(const EncodeSpec& spec, std::string* error) {
    if (spec.width <= 0 || spec.height <= 0 || spec.width > 16384 || spec.height > 16384) {
        if (error) *error = "bad ProRes size";
        return nullptr;
    }
    return std::make_unique<ProResEncoder>(spec.width, spec.height, spec.alpha, spec.color);
}

}
