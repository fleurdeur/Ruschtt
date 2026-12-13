#include "avcenc.h"
#if defined(__aarch64__) || defined(_M_ARM64)
#include <arm_neon.h>

namespace absent::avc {

namespace {

template <int H>
int sad16(const uint8_t* a, int as, const uint8_t* b, int bs) {
    uint16x8_t acc = vdupq_n_u16(0);
    for (int y = 0; y < H; ++y) acc = vpadalq_u8(acc, vabdq_u8(vld1q_u8(a + y * as), vld1q_u8(b + y * bs)));
    return int(vaddlvq_u16(acc));
}

template <int H>
int sad8(const uint8_t* a, int as, const uint8_t* b, int bs) {
    uint16x8_t acc = vdupq_n_u16(0);
    for (int y = 0; y < H; ++y) acc = vabal_u8(acc, vld1_u8(a + y * as), vld1_u8(b + y * bs));
    return int(vaddlvq_u16(acc));
}

int sad4(const uint8_t* a, int as, const uint8_t* b, int bs) {
    int s = 0;
    for (int y = 0; y < 4; ++y)
        for (int x = 0; x < 4; ++x) s += std::abs(a[y * as + x] - b[y * bs + x]);
    return s;
}

inline int16x8_t diff8(const uint8_t* a, const uint8_t* b) { return vreinterpretq_s16_u16(vsubl_u8(vld1_u8(a), vld1_u8(b))); }

inline uint16x8_t hadamard8x4(const uint8_t* a, int as, const uint8_t* b, int bs) {
    const int16x8_t d0 = diff8(a, b), d1 = diff8(a + as, b + bs), d2 = diff8(a + 2 * as, b + 2 * bs), d3 = diff8(a + 3 * as, b + 3 * bs);
    const int16x8_t s0 = vaddq_s16(d0, d1), s1 = vsubq_s16(d0, d1), s2 = vaddq_s16(d2, d3), s3 = vsubq_s16(d2, d3);
    const int16x8_t v0 = vaddq_s16(s0, s2), v1 = vsubq_s16(s0, s2), v2 = vaddq_s16(s1, s3), v3 = vsubq_s16(s1, s3);
    const int16x8x2_t t = vtrnq_s16(v0, v1);
    const int16x8x2_t u = vtrnq_s16(v2, v3);
    const int32x4x2_t w0 = vtrnq_s32(vreinterpretq_s32_s16(t.val[0]), vreinterpretq_s32_s16(u.val[0]));
    const int32x4x2_t w1 = vtrnq_s32(vreinterpretq_s32_s16(t.val[1]), vreinterpretq_s32_s16(u.val[1]));
    const int16x8_t c0 = vreinterpretq_s16_s32(w0.val[0]), c1 = vreinterpretq_s16_s32(w1.val[0]);
    const int16x8_t c2 = vreinterpretq_s16_s32(w0.val[1]), c3 = vreinterpretq_s16_s32(w1.val[1]);
    const int16x8_t e0 = vaddq_s16(c0, c1), e1 = vsubq_s16(c0, c1), e2 = vaddq_s16(c2, c3), e3 = vsubq_s16(c2, c3);
    const uint16x8_t m0 = vmaxq_u16(vreinterpretq_u16_s16(vabsq_s16(e0)), vreinterpretq_u16_s16(vabsq_s16(e2)));
    const uint16x8_t m1 = vmaxq_u16(vreinterpretq_u16_s16(vabsq_s16(e1)), vreinterpretq_u16_s16(vabsq_s16(e3)));
    return vaddq_u16(m0, m1);
}

template <int W, int H>
int satdN(const uint8_t* a, int as, const uint8_t* b, int bs) {
    uint32x4_t acc = vdupq_n_u32(0);
    for (int y = 0; y < H; y += 4)
        for (int x = 0; x < W; x += 8) acc = vpadalq_u16(acc, hadamard8x4(a + y * as + x, as, b + y * bs + x, bs));
    return int(vaddvq_u32(acc));
}

int satd4(const uint8_t* a, int as, const uint8_t* b, int bs) {
    uint8_t ta[32] = {}, tb[32] = {};
    for (int y = 0; y < 4; ++y)
        for (int x = 0; x < 4; ++x) {
            ta[y * 8 + x] = a[y * as + x];
            tb[y * 8 + x] = b[y * bs + x];
        }
    return int(vaddlvq_u16(hadamard8x4(ta, 8, tb, 8)));
}

inline void butterfly(int16x8_t& a, int16x8_t& b) {
    const int16x8_t s = vaddq_s16(a, b), d = vsubq_s16(a, b);
    a = s;
    b = d;
}

inline void transpose8(int16x8_t* r) {
    const int16x8x2_t a0 = vtrnq_s16(r[0], r[1]), a1 = vtrnq_s16(r[2], r[3]), a2 = vtrnq_s16(r[4], r[5]), a3 = vtrnq_s16(r[6], r[7]);
    const int32x4x2_t b0 = vtrnq_s32(vreinterpretq_s32_s16(a0.val[0]), vreinterpretq_s32_s16(a1.val[0]));
    const int32x4x2_t b1 = vtrnq_s32(vreinterpretq_s32_s16(a0.val[1]), vreinterpretq_s32_s16(a1.val[1]));
    const int32x4x2_t b2 = vtrnq_s32(vreinterpretq_s32_s16(a2.val[0]), vreinterpretq_s32_s16(a3.val[0]));
    const int32x4x2_t b3 = vtrnq_s32(vreinterpretq_s32_s16(a2.val[1]), vreinterpretq_s32_s16(a3.val[1]));
    r[0] = vreinterpretq_s16_s64(vtrn1q_s64(vreinterpretq_s64_s32(b0.val[0]), vreinterpretq_s64_s32(b2.val[0])));
    r[4] = vreinterpretq_s16_s64(vtrn2q_s64(vreinterpretq_s64_s32(b0.val[0]), vreinterpretq_s64_s32(b2.val[0])));
    r[1] = vreinterpretq_s16_s64(vtrn1q_s64(vreinterpretq_s64_s32(b1.val[0]), vreinterpretq_s64_s32(b3.val[0])));
    r[5] = vreinterpretq_s16_s64(vtrn2q_s64(vreinterpretq_s64_s32(b1.val[0]), vreinterpretq_s64_s32(b3.val[0])));
    r[2] = vreinterpretq_s16_s64(vtrn1q_s64(vreinterpretq_s64_s32(b0.val[1]), vreinterpretq_s64_s32(b2.val[1])));
    r[6] = vreinterpretq_s16_s64(vtrn2q_s64(vreinterpretq_s64_s32(b0.val[1]), vreinterpretq_s64_s32(b2.val[1])));
    r[3] = vreinterpretq_s16_s64(vtrn1q_s64(vreinterpretq_s64_s32(b1.val[1]), vreinterpretq_s64_s32(b3.val[1])));
    r[7] = vreinterpretq_s16_s64(vtrn2q_s64(vreinterpretq_s64_s32(b1.val[1]), vreinterpretq_s64_s32(b3.val[1])));
}

int sa8d8(const uint8_t* a, int as, const uint8_t* b, int bs) {
    int16x8_t r[8];
    for (int y = 0; y < 8; ++y) r[y] = diff8(a + y * as, b + y * bs);
    for (int step = 1; step < 8; step <<= 1)
        for (int i = 0; i < 8; i += step * 2)
            for (int j = i; j < i + step; ++j) butterfly(r[j], r[j + step]);
    transpose8(r);
    for (int step = 1; step < 4; step <<= 1)
        for (int i = 0; i < 8; i += step * 2)
            for (int j = i; j < i + step; ++j) butterfly(r[j], r[j + step]);
    uint32x4_t acc = vdupq_n_u32(0);
    for (int j = 0; j < 4; ++j) {
        const uint16x8_t m = vmaxq_u16(vreinterpretq_u16_s16(vabsq_s16(r[j])), vreinterpretq_u16_s16(vabsq_s16(r[j + 4])));
        acc = vpadalq_u16(acc, m);
    }
    return int((vaddvq_u32(acc) + 1) >> 1);
}

int ssd16(const uint8_t* a, int as, const uint8_t* b, int bs) {
    uint32x4_t acc = vdupq_n_u32(0);
    for (int y = 0; y < 16; ++y) {
        const uint8x16_t d = vabdq_u8(vld1q_u8(a + y * as), vld1q_u8(b + y * bs));
        acc = vpadalq_u16(acc, vmull_u8(vget_low_u8(d), vget_low_u8(d)));
        acc = vpadalq_u16(acc, vmull_high_u8(d, d));
    }
    return int(vaddvq_u32(acc));
}

int ssd8(const uint8_t* a, int as, const uint8_t* b, int bs) {
    uint32x4_t acc = vdupq_n_u32(0);
    for (int y = 0; y < 8; ++y) {
        const uint8x8_t d = vabd_u8(vld1_u8(a + y * as), vld1_u8(b + y * bs));
        acc = vpadalq_u16(acc, vmull_u8(d, d));
    }
    return int(vaddvq_u32(acc));
}

void average(uint8_t* dst, int ds, const uint8_t* a, int as, const uint8_t* b, int bs, int w, int h) {
    if (w == 16) {
        for (int r = 0; r < h; ++r) vst1q_u8(dst + r * ds, vrhaddq_u8(vld1q_u8(a + r * as), vld1q_u8(b + r * bs)));
    } else if (w == 8) {
        for (int r = 0; r < h; ++r) vst1_u8(dst + r * ds, vrhadd_u8(vld1_u8(a + r * as), vld1_u8(b + r * bs)));
    } else {
        for (int r = 0; r < h; ++r)
            for (int c = 0; c < w; ++c) dst[r * ds + c] = uint8_t((a[r * as + c] + b[r * bs + c] + 1) >> 1);
    }
}

inline int16x8_t tap6(uint8x8_t p0, uint8x8_t p1, uint8x8_t p2, uint8x8_t p3, uint8x8_t p4, uint8x8_t p5) {
    const int16x8_t outer = vreinterpretq_s16_u16(vaddl_u8(p0, p5));
    const int16x8_t mid = vreinterpretq_s16_u16(vaddl_u8(p1, p4));
    const int16x8_t inner = vreinterpretq_s16_u16(vaddl_u8(p2, p3));
    return vmlaq_n_s16(vmlsq_n_s16(outer, mid, 5), inner, 20);
}

void halfRow(const uint8_t* row, int stride, int x0, int x1, int16_t* scratch, uint8_t* H, uint8_t* V, uint8_t* C) {
    int16_t* t = scratch - (x0 - 2);
    int x = x0 - 2;
    for (; x + 8 <= x1 + 3; x += 8) {
        const uint8_t* p = row + x;
        vst1q_s16(t + x, tap6(vld1_u8(p - 2 * stride), vld1_u8(p - stride), vld1_u8(p), vld1_u8(p + stride), vld1_u8(p + 2 * stride), vld1_u8(p + 3 * stride)));
    }
    for (; x < x1 + 3; ++x) {
        const uint8_t* p = row + x;
        t[x] = int16_t(p[-2 * stride] - 5 * p[-stride] + 20 * p[0] + 20 * p[stride] - 5 * p[2 * stride] + p[3 * stride]);
    }
    x = x0;
    for (; x + 8 <= x1; x += 8) {
        const uint8_t* p = row + x;
        const int16x8_t b1 = tap6(vld1_u8(p - 2), vld1_u8(p - 1), vld1_u8(p), vld1_u8(p + 1), vld1_u8(p + 2), vld1_u8(p + 3));
        vst1_u8(H + x, vqrshrun_n_s16(b1, 5));
        vst1_u8(V + x, vqrshrun_n_s16(vld1q_s16(t + x), 5));
        const int16x8_t m2 = vld1q_s16(t + x - 2), m1 = vld1q_s16(t + x - 1), c0 = vld1q_s16(t + x), c1 = vld1q_s16(t + x + 1);
        const int16x8_t c2 = vld1q_s16(t + x + 2), c3 = vld1q_s16(t + x + 3);
        int32x4_t lo = vaddl_s16(vget_low_s16(m2), vget_low_s16(c3));
        int32x4_t hi = vaddl_high_s16(m2, c3);
        lo = vmlsl_n_s16(lo, vget_low_s16(m1), 5);
        hi = vmlsl_high_n_s16(hi, m1, 5);
        lo = vmlsl_n_s16(lo, vget_low_s16(c2), 5);
        hi = vmlsl_high_n_s16(hi, c2, 5);
        lo = vmlal_n_s16(lo, vget_low_s16(c0), 20);
        hi = vmlal_high_n_s16(hi, c0, 20);
        lo = vmlal_n_s16(lo, vget_low_s16(c1), 20);
        hi = vmlal_high_n_s16(hi, c1, 20);
        const uint16x8_t j = vcombine_u16(vqrshrun_n_s32(lo, 10), vqrshrun_n_s32(hi, 10));
        vst1_u8(C + x, vqmovn_u16(j));
    }
    for (; x < x1; ++x) {
        const int b1 = row[x - 2] - 5 * row[x - 1] + 20 * row[x] + 20 * row[x + 1] - 5 * row[x + 2] + row[x + 3];
        H[x] = clip1((b1 + 16) >> 5);
        V[x] = clip1((t[x] + 16) >> 5);
        const int j1 = t[x - 2] - 5 * t[x - 1] + 20 * t[x] + 20 * t[x + 1] - 5 * t[x + 2] + t[x + 3];
        C[x] = clip1((j1 + 512) >> 10);
    }
}

int quant(int16_t* levels, const int16_t* coef, const int32_t* mf, int bias, int shift, int count) {
    const int32x4_t b = vdupq_n_s32(bias);
    const int32x4_t s = vdupq_n_s32(-shift);
    uint16x8_t any = vdupq_n_u16(0);
    for (int i = 0; i < count; i += 8) {
        const int16x8_t c = vld1q_s16(coef + i);
        const int16x8_t a = vabsq_s16(c);
        int32x4_t lo = vmlaq_s32(b, vmovl_s16(vget_low_s16(a)), vld1q_s32(mf + i));
        int32x4_t hi = vmlaq_s32(b, vmovl_high_s16(a), vld1q_s32(mf + i + 4));
        lo = vshlq_s32(lo, s);
        hi = vshlq_s32(hi, s);
        const int16x8_t q = vcombine_s16(vmovn_s32(lo), vmovn_s32(hi));
        const int16x8_t sign = vshrq_n_s16(c, 15);
        vst1q_s16(levels + i, vsubq_s16(veorq_s16(q, sign), sign));
        any = vorrq_u16(any, vreinterpretq_u16_s16(q));
    }
    return vmaxvq_u16(any) != 0;
}

}

void initKernelsNeon(Kernels& k) {
    k.sad[0] = sad16<16>;
    k.sad[1] = sad16<8>;
    k.sad[2] = sad8<16>;
    k.sad[3] = sad8<8>;
    k.sad[4] = sad4;
    k.satd[0] = satdN<16, 16>;
    k.satd[1] = satdN<16, 8>;
    k.satd[2] = satdN<8, 16>;
    k.satd[3] = satdN<8, 8>;
    k.satd[4] = satd4;
    k.sa8d = sa8d8;
    k.ssd[0] = ssd16;
    k.ssd[1] = ssd8;
    k.average = average;
    k.halfRow = halfRow;
    k.quant = quant;
}

}
#else

namespace absent::avc {

void initKernelsNeon(Kernels&) {}

}
#endif
