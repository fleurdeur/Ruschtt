#include "avcenc.h"
#include <cmath>
#include <cstdlib>

namespace absent::avc {

QuantTables quantTables;

void Plane::make(int w, int h, int padding) {
    width = w;
    height = h;
    pad = padding;
    stride = (w + 2 * padding + 63) & ~63;
    data.assign(size_t(stride) * size_t(h + 2 * padding) + 64, 0);
    origin = data.data() + size_t(stride) * size_t(padding) + size_t(padding);
}

void Plane::extendRows(int from, int to) {
    for (int y = from; y < to; ++y) {
        uint8_t* row = at(0, y);
        std::memset(row - pad, row[0], size_t(pad));
        std::memset(row + width, row[width - 1], size_t(pad));
    }
    if (from == 0) {
        for (int y = -pad; y < 0; ++y) std::memcpy(at(-pad, y), at(-pad, 0), size_t(width + 2 * pad));
    }
    if (to == height) {
        for (int y = height; y < height + pad; ++y) std::memcpy(at(-pad, y), at(-pad, height - 1), size_t(width + 2 * pad));
    }
}

namespace {

template <class F>
inline void fill4(uint8_t* dst, int stride, F f) {
    for (int y = 0; y < 4; ++y)
        for (int x = 0; x < 4; ++x) dst[y * stride + x] = uint8_t(f(x, y));
}

template <class F>
inline void fill8(uint8_t* dst, int stride, F f) {
    for (int y = 0; y < 8; ++y)
        for (int x = 0; x < 8; ++x) dst[y * stride + x] = uint8_t(f(x, y));
}

}

void intra4x4Predict(uint8_t* dst, int stride, const uint8_t* topIn, const uint8_t* left, int topLeft, int mode, int available) {
    uint8_t top[8];
    if (available & HasTop) {
        for (int i = 0; i < 4; ++i) top[i] = topIn[i];
        for (int i = 4; i < 8; ++i) top[i] = (available & HasTopRight) ? topIn[i] : topIn[3];
    }
    auto P = [&](int x, int y) -> int {
        if (y < 0) return x < 0 ? topLeft : top[x];
        return left[y];
    };
    switch (mode) {
    case 0: {
        fill4(dst, stride, [&](int x, int) {
            int v = 128;
            v = P(x, -1);
            return v;
        });
        break;
    }
    case 1: {
        fill4(dst, stride, [&](int, int y) {
            int v = 128;
            v = P(-1, y);
            return v;
        });
        break;
    }
    case 2: {
        int v = 128;
        const bool l = available & HasLeft, t = available & HasTop;
        if (l && t) v = (P(0, -1) + P(1, -1) + P(2, -1) + P(3, -1) + P(-1, 0) + P(-1, 1) + P(-1, 2) + P(-1, 3) + 4) >> 3;
        else if (l) v = (P(-1, 0) + P(-1, 1) + P(-1, 2) + P(-1, 3) + 2) >> 2;
        else if (t) v = (P(0, -1) + P(1, -1) + P(2, -1) + P(3, -1) + 2) >> 2;
        for (int y = 0; y < 4; ++y) std::memset(dst + y * stride, v, 4);
        break;
    }
    case 3: {
        fill4(dst, stride, [&](int x, int y) {
            int v = 128;
            if (x == 3 && y == 3) v = (P(6, -1) + 3 * P(7, -1) + 2) >> 2;
            else v = (P(x + y, -1) + 2 * P(x + y + 1, -1) + P(x + y + 2, -1) + 2) >> 2;
            return v;
        });
        break;
    }
    case 4: {
        fill4(dst, stride, [&](int x, int y) {
            int v = 128;
            if (x > y) v = (P(x - y - 2, -1) + 2 * P(x - y - 1, -1) + P(x - y, -1) + 2) >> 2;
            else if (x < y) v = (P(-1, y - x - 2) + 2 * P(-1, y - x - 1) + P(-1, y - x) + 2) >> 2;
            else v = (P(0, -1) + 2 * P(-1, -1) + P(-1, 0) + 2) >> 2;
            return v;
        });
        break;
    }
    case 5: {
        fill4(dst, stride, [&](int x, int y) {
            int v = 128;
            const int z = 2 * x - y;
            if (z >= 0 && !(z & 1)) v = (P(x - (y >> 1) - 1, -1) + P(x - (y >> 1), -1) + 1) >> 1;
            else if (z >= 0) v = (P(x - (y >> 1) - 2, -1) + 2 * P(x - (y >> 1) - 1, -1) + P(x - (y >> 1), -1) + 2) >> 2;
            else if (z == -1) v = (P(-1, 0) + 2 * P(-1, -1) + P(0, -1) + 2) >> 2;
            else v = (P(-1, y - 1) + 2 * P(-1, y - 2) + P(-1, y - 3) + 2) >> 2;
            return v;
        });
        break;
    }
    case 6: {
        fill4(dst, stride, [&](int x, int y) {
            int v = 128;
            const int z = 2 * y - x;
            if (z >= 0 && !(z & 1)) v = (P(-1, y - (x >> 1) - 1) + P(-1, y - (x >> 1)) + 1) >> 1;
            else if (z >= 0) v = (P(-1, y - (x >> 1) - 2) + 2 * P(-1, y - (x >> 1) - 1) + P(-1, y - (x >> 1)) + 2) >> 2;
            else if (z == -1) v = (P(-1, 0) + 2 * P(-1, -1) + P(0, -1) + 2) >> 2;
            else v = (P(x - 1, -1) + 2 * P(x - 2, -1) + P(x - 3, -1) + 2) >> 2;
            return v;
        });
        break;
    }
    case 7: {
        fill4(dst, stride, [&](int x, int y) {
            int v = 128;
            if (!(y & 1)) v = (P(x + (y >> 1), -1) + P(x + (y >> 1) + 1, -1) + 1) >> 1;
            else v = (P(x + (y >> 1), -1) + 2 * P(x + (y >> 1) + 1, -1) + P(x + (y >> 1) + 2, -1) + 2) >> 2;
            return v;
        });
        break;
    }
    case 8: {
        fill4(dst, stride, [&](int x, int y) {
            int v = 128;
            const int z = x + 2 * y;
            if (z <= 4 && !(z & 1)) v = (P(-1, y + (x >> 1)) + P(-1, y + (x >> 1) + 1) + 1) >> 1;
            else if (z < 5) v = (P(-1, y + (x >> 1)) + 2 * P(-1, y + (x >> 1) + 1) + P(-1, y + (x >> 1) + 2) + 2) >> 2;
            else if (z == 5) v = (P(-1, 2) + 3 * P(-1, 3) + 2) >> 2;
            else v = P(-1, 3);
            return v;
        });
        break;
    }
    }
}

void intra8x8Filter(uint8_t* e, const uint8_t* topIn, const uint8_t* left, int topLeft, int available) {
    const bool hasTop = available & HasTop, hasLeft = available & HasLeft, hasTL = available & HasTopLeft;
    int top[16];
    if (hasTop) {
        for (int i = 0; i < 8; ++i) top[i] = topIn[i];
        for (int i = 8; i < 16; ++i) top[i] = (available & HasTopRight) ? topIn[i] : topIn[7];
        e[9] = uint8_t(hasTL ? (topLeft + 2 * top[0] + top[1] + 2) >> 2 : (3 * top[0] + top[1] + 2) >> 2);
        for (int x = 1; x < 15; ++x) e[9 + x] = uint8_t((top[x - 1] + 2 * top[x] + top[x + 1] + 2) >> 2);
        e[24] = uint8_t((top[14] + 3 * top[15] + 2) >> 2);
    }
    if (hasTL) {
        if (!hasTop || !hasLeft) {
            if (hasTop) e[8] = uint8_t((3 * topLeft + top[0] + 2) >> 2);
            else if (hasLeft) e[8] = uint8_t((3 * topLeft + left[0] + 2) >> 2);
            else e[8] = uint8_t(topLeft);
        } else {
            e[8] = uint8_t((top[0] + 2 * topLeft + left[0] + 2) >> 2);
        }
    }
    if (hasLeft) {
        e[0] = uint8_t(hasTL ? (topLeft + 2 * left[0] + left[1] + 2) >> 2 : (3 * left[0] + left[1] + 2) >> 2);
        for (int y = 1; y < 7; ++y) e[y] = uint8_t((left[y - 1] + 2 * left[y] + left[y + 1] + 2) >> 2);
        e[7] = uint8_t((left[6] + 3 * left[7] + 2) >> 2);
    }
}

void intra8x8Predict(uint8_t* dst, int stride, const uint8_t* e, int mode, int available) {
    auto P = [&](int x, int y) -> int {
        if (y < 0) return x < 0 ? e[8] : e[9 + x];
        return e[y];
    };
    switch (mode) {
    case 0: {
        fill8(dst, stride, [&](int x, int) {
            int v = 128;
            v = P(x, -1);
            return v;
        });
        break;
    }
    case 1: {
        fill8(dst, stride, [&](int, int y) {
            int v = 128;
            v = P(-1, y);
            return v;
        });
        break;
    }
    case 2: {
        const bool l = available & HasLeft, t = available & HasTop;
        int st = 0, sl = 0;
        for (int i = 0; i < 8; ++i) {
            if (t) st += P(i, -1);
            if (l) sl += P(-1, i);
        }
        int v = 128;
        if (l && t) v = (st + sl + 8) >> 4;
        else if (l) v = (sl + 4) >> 3;
        else if (t) v = (st + 4) >> 3;
        for (int y = 0; y < 8; ++y) std::memset(dst + y * stride, v, 8);
        break;
    }
    case 3: {
        fill8(dst, stride, [&](int x, int y) {
            int v = 128;
            if (x == 7 && y == 7) v = (P(14, -1) + 3 * P(15, -1) + 2) >> 2;
            else v = (P(x + y, -1) + 2 * P(x + y + 1, -1) + P(x + y + 2, -1) + 2) >> 2;
            return v;
        });
        break;
    }
    case 4: {
        fill8(dst, stride, [&](int x, int y) {
            int v = 128;
            if (x > y) v = (P(x - y - 2, -1) + 2 * P(x - y - 1, -1) + P(x - y, -1) + 2) >> 2;
            else if (x < y) v = (P(-1, y - x - 2) + 2 * P(-1, y - x - 1) + P(-1, y - x) + 2) >> 2;
            else v = (P(0, -1) + 2 * P(-1, -1) + P(-1, 0) + 2) >> 2;
            return v;
        });
        break;
    }
    case 5: {
        fill8(dst, stride, [&](int x, int y) {
            int v = 128;
            const int z = 2 * x - y;
            if (z >= 0 && !(z & 1)) v = (P(x - (y >> 1) - 1, -1) + P(x - (y >> 1), -1) + 1) >> 1;
            else if (z >= 0) v = (P(x - (y >> 1) - 2, -1) + 2 * P(x - (y >> 1) - 1, -1) + P(x - (y >> 1), -1) + 2) >> 2;
            else if (z == -1) v = (P(-1, 0) + 2 * P(-1, -1) + P(0, -1) + 2) >> 2;
            else v = (P(-1, y - 2 * x - 1) + 2 * P(-1, y - 2 * x - 2) + P(-1, y - 2 * x - 3) + 2) >> 2;
            return v;
        });
        break;
    }
    case 6: {
        fill8(dst, stride, [&](int x, int y) {
            int v = 128;
            const int z = 2 * y - x;
            if (z >= 0 && !(z & 1)) v = (P(-1, y - (x >> 1) - 1) + P(-1, y - (x >> 1)) + 1) >> 1;
            else if (z >= 0) v = (P(-1, y - (x >> 1) - 2) + 2 * P(-1, y - (x >> 1) - 1) + P(-1, y - (x >> 1)) + 2) >> 2;
            else if (z == -1) v = (P(-1, 0) + 2 * P(-1, -1) + P(0, -1) + 2) >> 2;
            else v = (P(x - 2 * y - 1, -1) + 2 * P(x - 2 * y - 2, -1) + P(x - 2 * y - 3, -1) + 2) >> 2;
            return v;
        });
        break;
    }
    case 7: {
        fill8(dst, stride, [&](int x, int y) {
            int v = 128;
            if (!(y & 1)) v = (P(x + (y >> 1), -1) + P(x + (y >> 1) + 1, -1) + 1) >> 1;
            else v = (P(x + (y >> 1), -1) + 2 * P(x + (y >> 1) + 1, -1) + P(x + (y >> 1) + 2, -1) + 2) >> 2;
            return v;
        });
        break;
    }
    case 8: {
        fill8(dst, stride, [&](int x, int y) {
            int v = 128;
            const int z = x + 2 * y;
            if (z <= 12 && !(z & 1)) v = (P(-1, y + (x >> 1)) + P(-1, y + (x >> 1) + 1) + 1) >> 1;
            else if (z < 13) v = (P(-1, y + (x >> 1)) + 2 * P(-1, y + (x >> 1) + 1) + P(-1, y + (x >> 1) + 2) + 2) >> 2;
            else if (z == 13) v = (P(-1, 6) + 3 * P(-1, 7) + 2) >> 2;
            else v = P(-1, 7);
            return v;
        });
        break;
    }
    }
}

void intra16Predict(uint8_t* dst, int stride, const uint8_t* top, const uint8_t* left, int topLeft, int mode, int available) {
    if (mode == 0) {
        for (int y = 0; y < 16; ++y) std::memcpy(dst + y * stride, top, 16);
    } else if (mode == 1) {
        for (int y = 0; y < 16; ++y) std::memset(dst + y * stride, left[y], 16);
    } else if (mode == 2) {
        int st = 0, sl = 0;
        for (int i = 0; i < 16; ++i) {
            st += top ? top[i] : 0;
            sl += left ? left[i] : 0;
        }
        const bool l = available & HasLeft, t = available & HasTop;
        const int v = l && t ? (st + sl + 16) >> 5 : l ? (sl + 8) >> 4 : t ? (st + 8) >> 4 : 128;
        for (int y = 0; y < 16; ++y) std::memset(dst + y * stride, v, 16);
    } else {
        int h = 0, v = 0;
        for (int i = 0; i < 8; ++i) {
            h += (i + 1) * (top[8 + i] - (6 - i >= 0 ? top[6 - i] : topLeft));
            v += (i + 1) * (left[8 + i] - (6 - i >= 0 ? left[6 - i] : topLeft));
        }
        const int a = 16 * (left[15] + top[15]);
        const int b = (5 * h + 32) >> 6;
        const int c = (5 * v + 32) >> 6;
        for (int y = 0; y < 16; ++y)
            for (int x = 0; x < 16; ++x) dst[y * stride + x] = clip1((a + b * (x - 7) + c * (y - 7) + 16) >> 5);
    }
}

void chromaPredict(uint8_t* dst, int stride, const uint8_t* top, const uint8_t* left, int topLeft, int mode, int available) {
    if (mode == 0) {
        const bool l = available & HasLeft, t = available & HasTop;
        for (int by = 0; by < 2; ++by) {
            for (int bx = 0; bx < 2; ++bx) {
                int st = 0, sl = 0;
                for (int i = 0; i < 4; ++i) {
                    if (t) st += top[bx * 4 + i];
                    if (l) sl += left[by * 4 + i];
                }
                int v = 128;
                if ((bx == 0 && by == 0) || (bx == 1 && by == 1)) v = l && t ? (st + sl + 4) >> 3 : l ? (sl + 2) >> 2 : t ? (st + 2) >> 2 : 128;
                else if (bx == 1) v = t ? (st + 2) >> 2 : l ? (sl + 2) >> 2 : 128;
                else v = l ? (sl + 2) >> 2 : t ? (st + 2) >> 2 : 128;
                for (int y = 0; y < 4; ++y) std::memset(dst + (by * 4 + y) * stride + bx * 4, v, 4);
            }
        }
    } else if (mode == 1) {
        for (int y = 0; y < 8; ++y) std::memset(dst + y * stride, left[y], 8);
    } else if (mode == 2) {
        for (int y = 0; y < 8; ++y) std::memcpy(dst + y * stride, top, 8);
    } else {
        int h = 0, v = 0;
        for (int i = 0; i < 4; ++i) {
            h += (i + 1) * (top[4 + i] - (2 - i >= 0 ? top[2 - i] : topLeft));
            v += (i + 1) * (left[4 + i] - (2 - i >= 0 ? left[2 - i] : topLeft));
        }
        const int a = 16 * (left[7] + top[7]);
        const int b = (34 * h + 32) >> 6;
        const int c = (34 * v + 32) >> 6;
        for (int y = 0; y < 8; ++y)
            for (int x = 0; x < 8; ++x) dst[y * stride + x] = clip1((a + b * (x - 3) + c * (y - 3) + 16) >> 5);
    }
}

void forward4x4(int16_t out[16], const uint8_t* src, int srcStride, const uint8_t* pred, int predStride) {
    int d[16];
    for (int y = 0; y < 4; ++y)
        for (int x = 0; x < 4; ++x) d[y * 4 + x] = src[y * srcStride + x] - pred[y * predStride + x];
    int t[16];
    for (int y = 0; y < 4; ++y) {
        const int* r = d + y * 4;
        const int s03 = r[0] + r[3], d03 = r[0] - r[3], s12 = r[1] + r[2], d12 = r[1] - r[2];
        t[y * 4 + 0] = s03 + s12;
        t[y * 4 + 1] = 2 * d03 + d12;
        t[y * 4 + 2] = s03 - s12;
        t[y * 4 + 3] = d03 - 2 * d12;
    }
    for (int x = 0; x < 4; ++x) {
        const int s03 = t[x] + t[12 + x], d03 = t[x] - t[12 + x], s12 = t[4 + x] + t[8 + x], d12 = t[4 + x] - t[8 + x];
        out[x] = int16_t(s03 + s12);
        out[4 + x] = int16_t(2 * d03 + d12);
        out[8 + x] = int16_t(s03 - s12);
        out[12 + x] = int16_t(d03 - 2 * d12);
    }
}

namespace {

int forward8Matrix[8][8];

void inverse8Line(const int* d, int* out) {
    const int e0 = d[0] + d[4];
    const int e1 = -d[3] + d[5] - d[7] - (d[7] >> 1);
    const int e2 = d[0] - d[4];
    const int e3 = d[1] + d[7] - d[3] - (d[3] >> 1);
    const int e4 = (d[2] >> 1) - d[6];
    const int e5 = -d[1] + d[7] + d[5] + (d[5] >> 1);
    const int e6 = d[2] + (d[6] >> 1);
    const int e7 = d[3] + d[5] + d[1] + (d[1] >> 1);
    const int f0 = e0 + e6, f1 = e1 + (e7 >> 2), f2 = e2 + e4, f3 = e3 + (e5 >> 2);
    const int f4 = e2 - e4, f5 = (e3 >> 2) - e5, f6 = e0 - e6, f7 = e7 - (e1 >> 2);
    out[0] = f0 + f7;
    out[1] = f2 + f5;
    out[2] = f4 + f3;
    out[3] = f6 + f1;
    out[4] = f6 - f1;
    out[5] = f4 - f3;
    out[6] = f2 - f5;
    out[7] = f0 - f7;
}

}

void buildQuantTables() {
    static const int v4[6][3] = {{10, 16, 13}, {11, 18, 14}, {13, 20, 16}, {14, 23, 18}, {16, 25, 20}, {18, 29, 23}};
    static const int v8[6][6] = {{20, 18, 32, 19, 25, 24}, {22, 19, 35, 21, 28, 26}, {26, 23, 42, 24, 33, 31},
                                 {28, 25, 45, 26, 35, 33}, {32, 28, 51, 30, 40, 38}, {36, 32, 58, 34, 46, 43}};
    static const double n4[4] = {4, 5, 4, 5};
    for (int k = 0; k < 8; ++k) {
        int unit[8] = {};
        unit[k] = 8;
        int basis[8];
        inverse8Line(unit, basis);
        for (int x = 0; x < 8; ++x) forward8Matrix[k][x] = basis[x];
    }
    double n8[8];
    for (int k = 0; k < 8; ++k) {
        double s = 0;
        for (int x = 0; x < 8; ++x) s += forward8Matrix[k][x] * (forward8Matrix[k][x] / 8.0);
        n8[k] = s;
    }
    for (int m = 0; m < 6; ++m) {
        for (int i = 0; i < 4; ++i) {
            for (int j = 0; j < 4; ++j) {
                const int v = (i % 2 == 0 && j % 2 == 0) ? v4[m][0] : (i % 2 == 1 && j % 2 == 1) ? v4[m][1] : v4[m][2];
                quantTables.v4[m][i * 4 + j] = v;
                quantTables.mf4[m][i * 4 + j] = int32_t(std::lround(double(1 << 21) / (v * n4[i] * n4[j])));
            }
        }
        for (int i = 0; i < 8; ++i) {
            for (int j = 0; j < 8; ++j) {
                int c;
                if (i % 4 == 0 && j % 4 == 0) c = 0;
                else if (i % 2 == 1 && j % 2 == 1) c = 1;
                else if (i % 4 == 2 && j % 4 == 2) c = 2;
                else if ((i % 4 == 0 && j % 2 == 1) || (i % 2 == 1 && j % 4 == 0)) c = 3;
                else if ((i % 4 == 0 && j % 4 == 2) || (i % 4 == 2 && j % 4 == 0)) c = 4;
                else c = 5;
                quantTables.v8[m][i * 8 + j] = v8[m][c];
                quantTables.mf8[m][i * 8 + j] = int32_t(std::lround(double(1 << 30) / (v8[m][c] * n8[i] * n8[j])));
            }
        }
    }
}

void forward8x8(int16_t out[64], const uint8_t* src, int srcStride, const uint8_t* pred, int predStride) {
    int d[64], t[64];
    for (int y = 0; y < 8; ++y)
        for (int x = 0; x < 8; ++x) d[y * 8 + x] = src[y * srcStride + x] - pred[y * predStride + x];
    for (int y = 0; y < 8; ++y)
        for (int k = 0; k < 8; ++k) {
            int s = 0;
            for (int x = 0; x < 8; ++x) s += forward8Matrix[k][x] * d[y * 8 + x];
            t[y * 8 + k] = s;
        }
    for (int x = 0; x < 8; ++x)
        for (int k = 0; k < 8; ++k) {
            int s = 0;
            for (int y = 0; y < 8; ++y) s += forward8Matrix[k][y] * t[y * 8 + x];
            out[k * 8 + x] = int16_t(s >= 0 ? (s + 32) >> 6 : -((32 - s) >> 6));
        }
}

void inverse4x4(uint8_t* dst, int stride, const int32_t d[16]) {
    int f[16];
    for (int i = 0; i < 4; ++i) {
        const int* r = d + i * 4;
        const int e0 = r[0] + r[2], e1 = r[0] - r[2], e2 = (r[1] >> 1) - r[3], e3 = r[1] + (r[3] >> 1);
        f[i * 4 + 0] = e0 + e3;
        f[i * 4 + 1] = e1 + e2;
        f[i * 4 + 2] = e1 - e2;
        f[i * 4 + 3] = e0 - e3;
    }
    for (int j = 0; j < 4; ++j) {
        const int g0 = f[j] + f[8 + j], g1 = f[j] - f[8 + j], g2 = (f[4 + j] >> 1) - f[12 + j], g3 = f[4 + j] + (f[12 + j] >> 1);
        const int h[4] = {g0 + g3, g1 + g2, g1 - g2, g0 - g3};
        for (int i = 0; i < 4; ++i) dst[i * stride + j] = clip1(dst[i * stride + j] + ((h[i] + 32) >> 6));
    }
}

void inverse8x8(uint8_t* dst, int stride, const int32_t d[64]) {
    int g[64];
    for (int i = 0; i < 8; ++i) inverse8Line(d + i * 8, g + i * 8);
    for (int j = 0; j < 8; ++j) {
        int col[8], m[8];
        for (int i = 0; i < 8; ++i) col[i] = g[i * 8 + j];
        inverse8Line(col, m);
        for (int i = 0; i < 8; ++i) dst[i * stride + j] = clip1(dst[i * stride + j] + ((m[i] + 32) >> 6));
    }
}

namespace {

template <int W, int H>
int sadScalar(const uint8_t* a, int as, const uint8_t* b, int bs) {
    int s = 0;
    for (int y = 0; y < H; ++y)
        for (int x = 0; x < W; ++x) s += std::abs(a[y * as + x] - b[y * bs + x]);
    return s;
}

int hadamard4(const uint8_t* a, int as, const uint8_t* b, int bs) {
    int d[16], t[16];
    for (int y = 0; y < 4; ++y)
        for (int x = 0; x < 4; ++x) d[y * 4 + x] = a[y * as + x] - b[y * bs + x];
    for (int y = 0; y < 4; ++y) {
        const int s01 = d[y * 4] + d[y * 4 + 1], d01 = d[y * 4] - d[y * 4 + 1];
        const int s23 = d[y * 4 + 2] + d[y * 4 + 3], d23 = d[y * 4 + 2] - d[y * 4 + 3];
        t[y * 4] = s01 + s23;
        t[y * 4 + 1] = s01 - s23;
        t[y * 4 + 2] = d01 + d23;
        t[y * 4 + 3] = d01 - d23;
    }
    int s = 0;
    for (int x = 0; x < 4; ++x) {
        const int s01 = t[x] + t[4 + x], d01 = t[x] - t[4 + x], s23 = t[8 + x] + t[12 + x], d23 = t[8 + x] - t[12 + x];
        s += std::abs(s01 + s23) + std::abs(s01 - s23) + std::abs(d01 + d23) + std::abs(d01 - d23);
    }
    return s;
}

template <int W, int H>
int satdScalar(const uint8_t* a, int as, const uint8_t* b, int bs) {
    int total = 0;
    for (int by = 0; by < H; by += 4)
        for (int bx = 0; bx < W; bx += 4) total += hadamard4(a + by * as + bx, as, b + by * bs + bx, bs);
    return total >> 1;
}

int sa8dScalar(const uint8_t* a, int as, const uint8_t* b, int bs) {
    int d[64];
    for (int y = 0; y < 8; ++y)
        for (int x = 0; x < 8; ++x) d[y * 8 + x] = a[y * as + x] - b[y * bs + x];
    for (int y = 0; y < 8; ++y) {
        int* r = d + y * 8;
        for (int step = 1; step < 8; step <<= 1)
            for (int i = 0; i < 8; i += step * 2)
                for (int j = i; j < i + step; ++j) {
                    const int u = r[j], v = r[j + step];
                    r[j] = u + v;
                    r[j + step] = u - v;
                }
    }
    int sum = 0;
    for (int x = 0; x < 8; ++x) {
        int c[8];
        for (int y = 0; y < 8; ++y) c[y] = d[y * 8 + x];
        for (int step = 1; step < 8; step <<= 1)
            for (int i = 0; i < 8; i += step * 2)
                for (int j = i; j < i + step; ++j) {
                    const int u = c[j], v = c[j + step];
                    c[j] = u + v;
                    c[j + step] = u - v;
                }
        for (int y = 0; y < 8; ++y) sum += std::abs(c[y]);
    }
    return (sum + 2) >> 2;
}

template <int W, int H>
int ssdScalar(const uint8_t* a, int as, const uint8_t* b, int bs) {
    int s = 0;
    for (int y = 0; y < H; ++y)
        for (int x = 0; x < W; ++x) {
            const int d = a[y * as + x] - b[y * bs + x];
            s += d * d;
        }
    return s;
}

void averageScalar(uint8_t* dst, int ds, const uint8_t* a, int as, const uint8_t* b, int bs, int w, int h) {
    for (int r = 0; r < h; ++r)
        for (int c = 0; c < w; ++c) dst[r * ds + c] = uint8_t((a[r * as + c] + b[r * bs + c] + 1) >> 1);
}

void halfRowScalar(const uint8_t* row, int stride, int x0, int x1, int16_t* scratch, uint8_t* H, uint8_t* V, uint8_t* C) {
    int16_t* t = scratch - (x0 - 2);
    for (int x = x0 - 2; x < x1 + 3; ++x) {
        const uint8_t* p = row + x;
        t[x] = int16_t(p[-2 * stride] - 5 * p[-stride] + 20 * p[0] + 20 * p[stride] - 5 * p[2 * stride] + p[3 * stride]);
    }
    for (int x = x0; x < x1; ++x) {
        const int b1 = row[x - 2] - 5 * row[x - 1] + 20 * row[x] + 20 * row[x + 1] - 5 * row[x + 2] + row[x + 3];
        H[x] = clip1((b1 + 16) >> 5);
        V[x] = clip1((t[x] + 16) >> 5);
        const int j1 = t[x - 2] - 5 * t[x - 1] + 20 * t[x] + 20 * t[x + 1] - 5 * t[x + 2] + t[x + 3];
        C[x] = clip1((j1 + 512) >> 10);
    }
}

int quantScalar(int16_t* levels, const int16_t* coef, const int32_t* mf, int bias, int shift, int count) {
    int nz = 0;
    for (int i = 0; i < count; ++i) {
        const int c = coef[i];
        const int a = ((c < 0 ? -c : c) * mf[i] + bias) >> shift;
        levels[i] = int16_t(c < 0 ? -a : a);
        nz |= a;
    }
    return nz != 0;
}

}

Kernels kernels;

void scalarKernels(Kernels& k) {
    k.sad[0] = sadScalar<16, 16>;
    k.sad[1] = sadScalar<16, 8>;
    k.sad[2] = sadScalar<8, 16>;
    k.sad[3] = sadScalar<8, 8>;
    k.sad[4] = sadScalar<4, 4>;
    k.satd[0] = satdScalar<16, 16>;
    k.satd[1] = satdScalar<16, 8>;
    k.satd[2] = satdScalar<8, 16>;
    k.satd[3] = satdScalar<8, 8>;
    k.satd[4] = satdScalar<4, 4>;
    k.sa8d = sa8dScalar;
    k.ssd[0] = ssdScalar<16, 16>;
    k.ssd[1] = ssdScalar<8, 8>;
    k.ssd[2] = ssdScalar<4, 4>;
    k.average = averageScalar;
    k.halfRow = halfRowScalar;
    k.quant = quantScalar;
}

void initKernels() {
    scalarKernels(kernels);
    initKernelsNeon(kernels);
    initKernelsX86(kernels);
}

int sizeIndex(int w, int h) {
    if (w == 16) return h == 16 ? 0 : h == 8 ? 1 : -1;
    if (w == 8) return h == 16 ? 2 : h == 8 ? 3 : -1;
    if (w == 4 && h == 4) return 4;
    return -1;
}

int sad(const uint8_t* a, int as, const uint8_t* b, int bs, int w, int h) {
    const int i = sizeIndex(w, h);
    if (i >= 0) return kernels.sad[i](a, as, b, bs);
    int s = 0;
    for (int y = 0; y < h; ++y)
        for (int x = 0; x < w; ++x) s += std::abs(a[y * as + x] - b[y * bs + x]);
    return s;
}

int satd(const uint8_t* a, int as, const uint8_t* b, int bs, int w, int h) {
    const int i = sizeIndex(w, h);
    if (i >= 0) return kernels.satd[i](a, as, b, bs);
    int total = 0;
    for (int by = 0; by < h; by += 4)
        for (int bx = 0; bx < w; bx += 4) total += hadamard4(a + by * as + bx, as, b + by * bs + bx, bs);
    return total >> 1;
}

int sa8d(const uint8_t* a, int as, const uint8_t* b, int bs) { return kernels.sa8d(a, as, b, bs); }

uint64_t ssd(const uint8_t* a, int as, const uint8_t* b, int bs, int w, int h) {
    if (w == 16 && h == 16) return uint64_t(kernels.ssd[0](a, as, b, bs));
    if (w == 8 && h == 8) return uint64_t(kernels.ssd[1](a, as, b, bs));
    uint64_t s = 0;
    for (int y = 0; y < h; ++y)
        for (int x = 0; x < w; ++x) {
            const int d = a[y * as + x] - b[y * bs + x];
            s += uint64_t(d * d);
        }
    return s;
}

void halfPlanes(const Plane& f, Plane* half, int fromRow, int toRow) {
    const int margin = f.pad - 4;
    const int x0 = -margin, x1 = f.width + margin;
    std::vector<int16_t> scratch(size_t(x1 - x0) + 16);
    for (int y = fromRow; y < toRow; ++y) kernels.halfRow(f.at(0, y), f.stride, x0, x1, scratch.data(), half[0].at(0, y), half[1].at(0, y), half[2].at(0, y));
}

void lumaMc(uint8_t* dst, int ds, const Plane& full, const Plane* half, int x, int y, int mvx, int mvy, int w, int h) {
    const int xi = x + (mvx >> 2), yi = y + (mvy >> 2);
    const int fx = mvx & 3, fy = mvy & 3;
    const Plane& F = full;
    const Plane& H = half[0];
    const Plane& V = half[1];
    const Plane& C = half[2];
    const uint8_t* a = nullptr;
    const uint8_t* b = nullptr;
    int as = 0, bs = 0;
    auto pick = [&](const uint8_t*& p, int& s, const Plane& pl, int dx, int dy) {
        p = pl.at(xi + dx, yi + dy);
        s = pl.stride;
    };
    switch (fy * 4 + fx) {
    case 0: pick(a, as, F, 0, 0); break;
    case 1: pick(a, as, F, 0, 0); pick(b, bs, H, 0, 0); break;
    case 2: pick(a, as, H, 0, 0); break;
    case 3: pick(a, as, F, 1, 0); pick(b, bs, H, 0, 0); break;
    case 4: pick(a, as, F, 0, 0); pick(b, bs, V, 0, 0); break;
    case 5: pick(a, as, H, 0, 0); pick(b, bs, V, 0, 0); break;
    case 6: pick(a, as, H, 0, 0); pick(b, bs, C, 0, 0); break;
    case 7: pick(a, as, H, 0, 0); pick(b, bs, V, 1, 0); break;
    case 8: pick(a, as, V, 0, 0); break;
    case 9: pick(a, as, V, 0, 0); pick(b, bs, C, 0, 0); break;
    case 10: pick(a, as, C, 0, 0); break;
    case 11: pick(a, as, C, 0, 0); pick(b, bs, V, 1, 0); break;
    case 12: pick(a, as, F, 0, 1); pick(b, bs, V, 0, 0); break;
    case 13: pick(a, as, V, 0, 0); pick(b, bs, H, 0, 1); break;
    case 14: pick(a, as, C, 0, 0); pick(b, bs, H, 0, 1); break;
    case 15: pick(a, as, V, 1, 0); pick(b, bs, H, 0, 1); break;
    }
    if (!b) {
        for (int r = 0; r < h; ++r) std::memcpy(dst + r * ds, a + r * as, size_t(w));
    } else {
        kernels.average(dst, ds, a, as, b, bs, w, h);
    }
}

void chromaMc(uint8_t* dst, int ds, const Plane& p, int x, int y, int mvx, int mvy, int w, int h) {
    const int xi = x + (mvx >> 3), yi = y + (mvy >> 3);
    const int fx = mvx & 7, fy = mvy & 7;
    const int wa = (8 - fx) * (8 - fy), wb = fx * (8 - fy), wc = (8 - fx) * fy, wd = fx * fy;
    for (int r = 0; r < h; ++r) {
        const uint8_t* s0 = p.at(xi, yi + r);
        const uint8_t* s1 = s0 + p.stride;
        for (int c = 0; c < w; ++c) dst[r * ds + c] = uint8_t((wa * s0[c] + wb * s0[c + 1] + wc * s1[c] + wd * s1[c + 1] + 32) >> 6);
    }
}

}
