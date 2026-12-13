#include "mpv.h"
#include <algorithm>
#include <cstring>
#include <cmath>
#include <cstdlib>

namespace absent::mpv {

void Vlc::build(const char* const* codes, const int* values, int count) {
    int longest = 0;
    for (int i = 0; i < count; ++i) longest = std::max(longest, int(strlen(codes[i])));
    head = std::min(longest, 10);
    table.assign(size_t(1) << head, 0);
    std::vector<int> extra(size_t(1) << head, 0);
    std::vector<uint32_t> bits(static_cast<size_t>(count));
    for (int i = 0; i < count; ++i) {
        const int length = int(strlen(codes[i]));
        uint32_t code = 0;
        for (int k = 0; k < length; ++k) code = code << 1 | uint32_t(codes[i][k] == '1');
        bits[size_t(i)] = code;
        if (length > head) {
            int& most = extra[code >> (length - head)];
            most = std::max(most, length - head);
        }
    }
    for (size_t prefix = 0; prefix < extra.size(); ++prefix) {
        if (!extra[prefix]) continue;
        const size_t offset = table.size();
        table.resize(offset + (size_t(1) << extra[prefix]), 0);
        table[prefix] = uint32_t(offset) << 8 | 0x80 | uint32_t(extra[prefix]);
    }
    for (int i = 0; i < count; ++i) {
        const int length = int(strlen(codes[i]));
        const uint32_t code = bits[size_t(i)];
        const uint32_t entry = uint32_t(values[i]) << 8 | uint32_t(length);
        if (length <= head) {
            const uint32_t first = code << (head - length);
            for (uint32_t at = first; at < first + (uint32_t(1) << (head - length)); ++at) table[at] = entry;
            continue;
        }
        const uint32_t prefix = code >> (length - head);
        const int sub = extra[prefix];
        const uint32_t rest = code & ((uint32_t(1) << (length - head)) - 1);
        const size_t first = size_t(table[prefix] >> 8) + (size_t(rest) << (sub - (length - head)));
        for (size_t at = first; at < first + (size_t(1) << (sub - (length - head))); ++at) table[at] = entry;
    }
}

namespace {

constexpr int R1 = 16069, R2 = 15137, R3 = 13623, R4 = 11585, R5 = 9102, R6 = 6270, R7 = 3196;
constexpr int K1 = 4017, K2 = 3784, K3 = 3406, K4 = 2896, K5 = 2276, K6 = 1567, K7 = 799;

inline uint8_t clip8(int v) { return uint8_t(v < 0 ? 0 : v > 255 ? 255 : v); }

void exactTransform(const int16_t* block, int32_t* out) {
    static double c[8][8];
    static bool ready = false;
    if (!ready) {
        for (int k = 0; k < 8; ++k) for (int n = 0; n < 8; ++n) c[k][n] = (k ? 0.5 : 0.5 / sqrt(2.0)) * cos((2 * n + 1) * k * M_PI / 16);
        ready = true;
    }
    double tmp[64];
    for (int y = 0; y < 8; ++y) for (int u = 0; u < 8; ++u) { double s = 0; for (int v = 0; v < 8; ++v) s += block[v * 8 + u] * c[v][y]; tmp[y * 8 + u] = s; }
    for (int y = 0; y < 8; ++y) for (int x = 0; x < 8; ++x) { double s = 0; for (int u = 0; u < 8; ++u) s += tmp[y * 8 + u] * c[u][x]; out[y * 8 + x] = int(floor(s + 0.5)); }
}

void transform(const int16_t* block, int32_t* out) {
    static const bool exact = getenv("FFAMP_EXACT_IDCT") != nullptr;
    if (exact) return exactTransform(block, out);
    int32_t tmp[64];
    for (int c = 0; c < 8; ++c) {
        const int x0 = block[c], x1 = block[8 + c], x2 = block[16 + c], x3 = block[24 + c];
        const int x4 = block[32 + c], x5 = block[40 + c], x6 = block[48 + c], x7 = block[56 + c];
        const int t0 = R4 * (x0 + x4), t1 = R4 * (x0 - x4);
        const int t2 = R2 * x2 + R6 * x6, t3 = R6 * x2 - R2 * x6;
        const int e0 = t0 + t2 + 1024, e1 = t1 + t3 + 1024, e2 = t1 - t3 + 1024, e3 = t0 - t2 + 1024;
        const int o0 = R1 * x1 + R3 * x3 + R5 * x5 + R7 * x7;
        const int o1 = R3 * x1 - R7 * x3 - R1 * x5 - R5 * x7;
        const int o2 = R5 * x1 - R1 * x3 + R7 * x5 + R3 * x7;
        const int o3 = R7 * x1 - R5 * x3 + R3 * x5 - R1 * x7;
        tmp[c] = (e0 + o0) >> 11;
        tmp[56 + c] = (e0 - o0) >> 11;
        tmp[8 + c] = (e1 + o1) >> 11;
        tmp[48 + c] = (e1 - o1) >> 11;
        tmp[16 + c] = (e2 + o2) >> 11;
        tmp[40 + c] = (e2 - o2) >> 11;
        tmp[24 + c] = (e3 + o3) >> 11;
        tmp[32 + c] = (e3 - o3) >> 11;
    }
    int32_t turned[64];
    for (int r = 0; r < 8; ++r)
        for (int c = 0; c < 8; ++c) turned[c * 8 + r] = tmp[r * 8 + c];
    int32_t columns[64];
    for (int c = 0; c < 8; ++c) {
        const int x0 = turned[c], x1 = turned[8 + c], x2 = turned[16 + c], x3 = turned[24 + c];
        const int x4 = turned[32 + c], x5 = turned[40 + c], x6 = turned[48 + c], x7 = turned[56 + c];
        const int t0 = K4 * (x0 + x4), t1 = K4 * (x0 - x4);
        const int t2 = K2 * x2 + K6 * x6, t3 = K6 * x2 - K2 * x6;
        const int e0 = t0 + t2 + 65536, e1 = t1 + t3 + 65536, e2 = t1 - t3 + 65536, e3 = t0 - t2 + 65536;
        const int o0 = K1 * x1 + K3 * x3 + K5 * x5 + K7 * x7;
        const int o1 = K3 * x1 - K7 * x3 - K1 * x5 - K5 * x7;
        const int o2 = K5 * x1 - K1 * x3 + K7 * x5 + K3 * x7;
        const int o3 = K7 * x1 - K5 * x3 + K3 * x5 - K1 * x7;
        columns[c] = (e0 + o0) >> 17;
        columns[56 + c] = (e0 - o0) >> 17;
        columns[8 + c] = (e1 + o1) >> 17;
        columns[48 + c] = (e1 - o1) >> 17;
        columns[16 + c] = (e2 + o2) >> 17;
        columns[40 + c] = (e2 - o2) >> 17;
        columns[24 + c] = (e3 + o3) >> 17;
        columns[32 + c] = (e3 - o3) >> 17;
    }
    for (int r = 0; r < 8; ++r)
        for (int c = 0; c < 8; ++c) out[r * 8 + c] = columns[c * 8 + r];
}

inline int dcValue(int dc) {
    static const bool exact = getenv("FFAMP_EXACT_IDCT") != nullptr;
    if (!exact) return (K4 * ((R4 * dc + 1024) >> 11) + 65536) >> 17;
    int16_t block[64] = {};
    block[0] = int16_t(dc);
    int32_t out[64];
    exactTransform(block, out);
    return out[0];
}

}

void idct(const int16_t* block, int32_t* out) { transform(block, out); }

void idctPut(int16_t* block, uint8_t* dst, ptrdiff_t stride) {
    int32_t out[64];
    transform(block, out);
    for (int y = 0; y < 8; ++y, dst += stride)
        for (int x = 0; x < 8; ++x) dst[x] = clip8(out[y * 8 + x]);
    memset(block, 0, 64 * sizeof(int16_t));
}

void idctAdd(int16_t* block, uint8_t* dst, ptrdiff_t stride) {
    int32_t out[64];
    transform(block, out);
    for (int y = 0; y < 8; ++y, dst += stride)
        for (int x = 0; x < 8; ++x) dst[x] = clip8(dst[x] + out[y * 8 + x]);
    memset(block, 0, 64 * sizeof(int16_t));
}

void idctDcPut(int16_t* block, uint8_t* dst, ptrdiff_t stride) {
    const uint8_t v = clip8(dcValue(block[0]));
    block[0] = 0;
    for (int y = 0; y < 8; ++y, dst += stride) memset(dst, v, 8);
}

void idctDcAdd(int16_t* block, uint8_t* dst, ptrdiff_t stride) {
    const int v = dcValue(block[0]);
    block[0] = 0;
    for (int y = 0; y < 8; ++y, dst += stride)
        for (int x = 0; x < 8; ++x) dst[x] = clip8(dst[x] + v);
}

void copyBlock(uint8_t* dst, ptrdiff_t ds, const uint8_t* src, ptrdiff_t ss, int w, int h) {
    for (int y = 0; y < h; ++y, dst += ds, src += ss) memcpy(dst, src, size_t(w));
}

void halfPel(uint8_t* dst, ptrdiff_t ds, const uint8_t* src, ptrdiff_t ss, int w, int h, int fx, int fy, int rounding) {
    if (!fx && !fy) return copyBlock(dst, ds, src, ss, w, h);
    if (fx && fy) {
        const int bias = 2 - rounding;
        for (int y = 0; y < h; ++y, dst += ds, src += ss)
            for (int x = 0; x < w; ++x) dst[x] = uint8_t((src[x] + src[x + 1] + src[x + ss] + src[x + ss + 1] + bias) >> 2);
        return;
    }
    const ptrdiff_t step = fx ? 1 : ss;
    const int bias = 1 - rounding;
    for (int y = 0; y < h; ++y, dst += ds, src += ss)
        for (int x = 0; x < w; ++x) dst[x] = uint8_t((src[x] + src[x + step] + bias) >> 1);
}

namespace {

inline int mirror(int i, int n) { return i < 0 ? -1 - i : i > n ? 2 * n + 1 - i : i; }

void filterLine(const uint8_t* e, uint8_t* half, int n, int rounding) {
    const int bias = 16 - rounding;
    for (int c = 0; c < n; ++c) {
        const uint8_t* p = e + c + 3;
        const int v = 20 * (p[0] + p[1]) - 6 * (p[-1] + p[2]) + 3 * (p[-2] + p[3]) - (p[-3] + p[4]);
        half[c] = clip8((v + bias) >> 5);
    }
}

}

void quarterPel(uint8_t* dst, ptrdiff_t ds, const uint8_t* src, ptrdiff_t ss, int w, int h, int fx, int fy, int rounding) {
    uint8_t mid[17 * 16];
    uint8_t line[24];
    uint8_t half[16];
    const int rows = fy ? h + 1 : h;
    const int bias = 1 - rounding;
    for (int r = 0; r < rows; ++r) {
        const uint8_t* s = src + r * ss;
        uint8_t* m = mid + r * 16;
        if (!fx) {
            memcpy(m, s, size_t(w));
            continue;
        }
        for (int k = -3; k <= w + 3; ++k) line[k + 3] = s[mirror(k, w)];
        filterLine(line, half, w, rounding);
        if (fx == 2) memcpy(m, half, size_t(w));
        else
            for (int c = 0; c < w; ++c) m[c] = uint8_t((s[c + (fx == 3)] + half[c] + bias) >> 1);
    }
    if (!fy) return copyBlock(dst, ds, mid, 16, w, h);
    const uint8_t* at[23];
    for (int k = -3; k <= h + 3; ++k) at[k + 3] = mid + mirror(k, h) * 16;
    const int filterBias = 16 - rounding;
    for (int r = 0; r < h; ++r, dst += ds) {
        const uint8_t* const* p = at + r + 3;
        const uint8_t* near = mid + (r + (fy == 3)) * 16;
        for (int c = 0; c < w; ++c) {
            const int v = 20 * (p[0][c] + p[1][c]) - 6 * (p[-1][c] + p[2][c]) + 3 * (p[-2][c] + p[3][c]) - (p[-3][c] + p[4][c]);
            const int vh = clip8((v + filterBias) >> 5);
            dst[c] = uint8_t(fy == 2 ? vh : (near[c] + vh + bias) >> 1);
        }
    }
}

void average(uint8_t* dst, ptrdiff_t ds, const uint8_t* src, ptrdiff_t ss, int w, int h) {
    for (int y = 0; y < h; ++y, dst += ds, src += ss)
        for (int x = 0; x < w; ++x) dst[x] = uint8_t((dst[x] + src[x] + 1) >> 1);
}

void Frame::shape(int lumaWidth, int lumaHeight, int cw, int ch) {
    if (width == lumaWidth && height == lumaHeight && chromaWidth == cw && chromaHeight == ch && !memory.empty()) return;
    width = lumaWidth;
    height = lumaHeight;
    chromaWidth = cw;
    chromaHeight = ch;
    const int widths[3] = {lumaWidth, cw, cw};
    const int heights[3] = {lumaHeight, ch, ch};
    size_t offsets[3];
    size_t total = 0;
    for (int i = 0; i < 3; ++i) {
        stride[i] = ptrdiff_t((widths[i] + 2 * kPad + 31) & ~31);
        offsets[i] = total + size_t(kPad) * size_t(stride[i]) + size_t(kPad);
        total += size_t(stride[i]) * size_t(heights[i] + 2 * kPad);
    }
    memory.assign(total, 128);
    for (int i = 0; i < 3; ++i) plane[i] = memory.data() + offsets[i];
}

void Frame::extend(int lumaWidth, int lumaHeight, int cw, int ch) {
    const int widths[3] = {lumaWidth, cw, cw};
    const int heights[3] = {lumaHeight, ch, ch};
    for (int i = 0; i < 3; ++i) {
        const int w = widths[i], h = heights[i];
        const ptrdiff_t s = stride[i];
        uint8_t* p = plane[i];
        for (int y = 0; y < h; ++y) {
            uint8_t* row = p + y * s;
            memset(row - kPad, row[0], kPad);
            memset(row + w, row[w - 1], size_t(s - w - kPad));
        }
        for (int y = 1; y <= kPad; ++y) {
            memcpy(p - kPad - y * s, p - kPad, size_t(s));
            memcpy(p - kPad + (h - 1 + y) * s, p - kPad + (h - 1) * s, size_t(s));
        }
    }
}

}
