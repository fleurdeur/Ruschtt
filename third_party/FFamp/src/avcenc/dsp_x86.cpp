#include "avcenc.h"
#if defined(__x86_64__) || defined(_M_X64)
#include <immintrin.h>
#if defined(_MSC_VER)
#include <intrin.h>
#else
#include <cpuid.h>
#endif

#if defined(__clang__) || defined(__GNUC__)
#define ABSENT_AVX2 __attribute__((target("avx2")))
#else
#define ABSENT_AVX2
#endif

namespace absent::avc {

namespace {

bool hasAvx2() {
    unsigned b = 0, c = 0;
#if defined(_MSC_VER)
    int r[4];
    __cpuid(r, 0);
    if (r[0] < 7) return false;
    __cpuid(r, 1);
    c = unsigned(r[2]);
    if (!(c & (1u << 27)) || !(c & (1u << 28))) return false;
    if ((_xgetbv(0) & 6) != 6) return false;
    __cpuidex(r, 7, 0);
    b = unsigned(r[1]);
#else
    unsigned a = 0, d = 0;
    if (__get_cpuid_max(0, nullptr) < 7) return false;
    __get_cpuid(1, &a, &b, &c, &d);
    if (!(c & (1u << 27)) || !(c & (1u << 28))) return false;
    unsigned lo = 0, hi = 0;
    __asm__ volatile("xgetbv" : "=a"(lo), "=d"(hi) : "c"(0));
    if ((lo & 6) != 6) return false;
    __get_cpuid_count(7, 0, &a, &b, &c, &d);
#endif
    return (b & (1u << 5)) != 0;
}

inline __m128i load8(const uint8_t* p) { return _mm_loadl_epi64(reinterpret_cast<const __m128i*>(p)); }
inline __m128i load16(const uint8_t* p) { return _mm_loadu_si128(reinterpret_cast<const __m128i*>(p)); }
inline int horizontal32(__m128i v) {
    v = _mm_add_epi32(v, _mm_shuffle_epi32(v, 0x4E));
    v = _mm_add_epi32(v, _mm_shuffle_epi32(v, 0xB1));
    return _mm_cvtsi128_si32(v);
}
inline __m128i abs16(__m128i v) { return _mm_max_epi16(v, _mm_sub_epi16(_mm_setzero_si128(), v)); }

template <int H>
int sad16(const uint8_t* a, int as, const uint8_t* b, int bs) {
    __m128i acc = _mm_setzero_si128();
    for (int y = 0; y < H; ++y) acc = _mm_add_epi64(acc, _mm_sad_epu8(load16(a + y * as), load16(b + y * bs)));
    return _mm_cvtsi128_si32(acc) + _mm_cvtsi128_si32(_mm_srli_si128(acc, 8));
}

template <int H>
int sad8(const uint8_t* a, int as, const uint8_t* b, int bs) {
    __m128i acc = _mm_setzero_si128();
    for (int y = 0; y < H; y += 2) {
        const __m128i x = _mm_unpacklo_epi64(load8(a + y * as), load8(a + (y + 1) * as));
        const __m128i z = _mm_unpacklo_epi64(load8(b + y * bs), load8(b + (y + 1) * bs));
        acc = _mm_add_epi64(acc, _mm_sad_epu8(x, z));
    }
    return _mm_cvtsi128_si32(acc) + _mm_cvtsi128_si32(_mm_srli_si128(acc, 8));
}

int sad4(const uint8_t* a, int as, const uint8_t* b, int bs) {
    alignas(16) uint8_t ta[16], tb[16];
    for (int y = 0; y < 4; ++y) {
        std::memcpy(ta + y * 4, a + y * as, 4);
        std::memcpy(tb + y * 4, b + y * bs, 4);
    }
    const __m128i s = _mm_sad_epu8(_mm_load_si128(reinterpret_cast<const __m128i*>(ta)), _mm_load_si128(reinterpret_cast<const __m128i*>(tb)));
    return _mm_cvtsi128_si32(s) + _mm_cvtsi128_si32(_mm_srli_si128(s, 8));
}

inline __m128i diff8(const uint8_t* a, const uint8_t* b) {
    const __m128i zero = _mm_setzero_si128();
    return _mm_sub_epi16(_mm_unpacklo_epi8(load8(a), zero), _mm_unpacklo_epi8(load8(b), zero));
}

inline __m128i hadamard8x4(const uint8_t* a, int as, const uint8_t* b, int bs) {
    const __m128i d0 = diff8(a, b), d1 = diff8(a + as, b + bs), d2 = diff8(a + 2 * as, b + 2 * bs), d3 = diff8(a + 3 * as, b + 3 * bs);
    const __m128i s0 = _mm_add_epi16(d0, d1), s1 = _mm_sub_epi16(d0, d1), s2 = _mm_add_epi16(d2, d3), s3 = _mm_sub_epi16(d2, d3);
    const __m128i v0 = _mm_add_epi16(s0, s2), v1 = _mm_sub_epi16(s0, s2), v2 = _mm_add_epi16(s1, s3), v3 = _mm_sub_epi16(s1, s3);
    const __m128i t0 = _mm_unpacklo_epi16(v0, v1), t1 = _mm_unpackhi_epi16(v0, v1);
    const __m128i t2 = _mm_unpacklo_epi16(v2, v3), t3 = _mm_unpackhi_epi16(v2, v3);
    const __m128i u0 = _mm_unpacklo_epi32(t0, t2), u1 = _mm_unpackhi_epi32(t0, t2);
    const __m128i u2 = _mm_unpacklo_epi32(t1, t3), u3 = _mm_unpackhi_epi32(t1, t3);
    const __m128i c0 = _mm_unpacklo_epi64(u0, u2), c1 = _mm_unpackhi_epi64(u0, u2);
    const __m128i c2 = _mm_unpacklo_epi64(u1, u3), c3 = _mm_unpackhi_epi64(u1, u3);
    const __m128i e0 = _mm_add_epi16(c0, c1), e1 = _mm_sub_epi16(c0, c1), e2 = _mm_add_epi16(c2, c3), e3 = _mm_sub_epi16(c2, c3);
    return _mm_add_epi16(_mm_max_epi16(abs16(e0), abs16(e2)), _mm_max_epi16(abs16(e1), abs16(e3)));
}

template <int W, int H>
int satdN(const uint8_t* a, int as, const uint8_t* b, int bs) {
    __m128i acc = _mm_setzero_si128();
    const __m128i ones = _mm_set1_epi16(1);
    for (int y = 0; y < H; y += 4)
        for (int x = 0; x < W; x += 8) acc = _mm_add_epi32(acc, _mm_madd_epi16(hadamard8x4(a + y * as + x, as, b + y * bs + x, bs), ones));
    return horizontal32(acc);
}

int satd4(const uint8_t* a, int as, const uint8_t* b, int bs) {
    uint8_t ta[32] = {}, tb[32] = {};
    for (int y = 0; y < 4; ++y) {
        std::memcpy(ta + y * 8, a + y * as, 4);
        std::memcpy(tb + y * 8, b + y * bs, 4);
    }
    return horizontal32(_mm_madd_epi16(hadamard8x4(ta, 8, tb, 8), _mm_set1_epi16(1)));
}

ABSENT_AVX2 inline __m256i diff16(const uint8_t* a, const uint8_t* b) {
    return _mm256_sub_epi16(_mm256_cvtepu8_epi16(load16(a)), _mm256_cvtepu8_epi16(load16(b)));
}

ABSENT_AVX2 inline __m256i abs16x(__m256i v) { return _mm256_abs_epi16(v); }

ABSENT_AVX2 inline __m256i hadamard16x4(const uint8_t* a, int as, const uint8_t* b, int bs) {
    const __m256i d0 = diff16(a, b), d1 = diff16(a + as, b + bs), d2 = diff16(a + 2 * as, b + 2 * bs), d3 = diff16(a + 3 * as, b + 3 * bs);
    const __m256i s0 = _mm256_add_epi16(d0, d1), s1 = _mm256_sub_epi16(d0, d1), s2 = _mm256_add_epi16(d2, d3), s3 = _mm256_sub_epi16(d2, d3);
    const __m256i v0 = _mm256_add_epi16(s0, s2), v1 = _mm256_sub_epi16(s0, s2), v2 = _mm256_add_epi16(s1, s3), v3 = _mm256_sub_epi16(s1, s3);
    const __m256i t0 = _mm256_unpacklo_epi16(v0, v1), t1 = _mm256_unpackhi_epi16(v0, v1);
    const __m256i t2 = _mm256_unpacklo_epi16(v2, v3), t3 = _mm256_unpackhi_epi16(v2, v3);
    const __m256i u0 = _mm256_unpacklo_epi32(t0, t2), u1 = _mm256_unpackhi_epi32(t0, t2);
    const __m256i u2 = _mm256_unpacklo_epi32(t1, t3), u3 = _mm256_unpackhi_epi32(t1, t3);
    const __m256i c0 = _mm256_unpacklo_epi64(u0, u2), c1 = _mm256_unpackhi_epi64(u0, u2);
    const __m256i c2 = _mm256_unpacklo_epi64(u1, u3), c3 = _mm256_unpackhi_epi64(u1, u3);
    const __m256i e0 = _mm256_add_epi16(c0, c1), e1 = _mm256_sub_epi16(c0, c1), e2 = _mm256_add_epi16(c2, c3), e3 = _mm256_sub_epi16(c2, c3);
    return _mm256_add_epi16(_mm256_max_epi16(abs16x(e0), abs16x(e2)), _mm256_max_epi16(abs16x(e1), abs16x(e3)));
}

template <int H>
ABSENT_AVX2 int satd16Avx2(const uint8_t* a, int as, const uint8_t* b, int bs) {
    __m256i acc = _mm256_setzero_si256();
    const __m256i ones = _mm256_set1_epi16(1);
    for (int y = 0; y < H; y += 4) acc = _mm256_add_epi32(acc, _mm256_madd_epi16(hadamard16x4(a + y * as, as, b + y * bs, bs), ones));
    const __m128i s = _mm_add_epi32(_mm256_castsi256_si128(acc), _mm256_extracti128_si256(acc, 1));
    return horizontal32(s);
}

inline void butterfly(__m128i& a, __m128i& b) {
    const __m128i s = _mm_add_epi16(a, b), d = _mm_sub_epi16(a, b);
    a = s;
    b = d;
}

inline void transpose8(__m128i* r) {
    const __m128i a0 = _mm_unpacklo_epi16(r[0], r[1]), a1 = _mm_unpackhi_epi16(r[0], r[1]);
    const __m128i a2 = _mm_unpacklo_epi16(r[2], r[3]), a3 = _mm_unpackhi_epi16(r[2], r[3]);
    const __m128i a4 = _mm_unpacklo_epi16(r[4], r[5]), a5 = _mm_unpackhi_epi16(r[4], r[5]);
    const __m128i a6 = _mm_unpacklo_epi16(r[6], r[7]), a7 = _mm_unpackhi_epi16(r[6], r[7]);
    const __m128i b0 = _mm_unpacklo_epi32(a0, a2), b1 = _mm_unpackhi_epi32(a0, a2);
    const __m128i b2 = _mm_unpacklo_epi32(a1, a3), b3 = _mm_unpackhi_epi32(a1, a3);
    const __m128i b4 = _mm_unpacklo_epi32(a4, a6), b5 = _mm_unpackhi_epi32(a4, a6);
    const __m128i b6 = _mm_unpacklo_epi32(a5, a7), b7 = _mm_unpackhi_epi32(a5, a7);
    r[0] = _mm_unpacklo_epi64(b0, b4);
    r[1] = _mm_unpackhi_epi64(b0, b4);
    r[2] = _mm_unpacklo_epi64(b1, b5);
    r[3] = _mm_unpackhi_epi64(b1, b5);
    r[4] = _mm_unpacklo_epi64(b2, b6);
    r[5] = _mm_unpackhi_epi64(b2, b6);
    r[6] = _mm_unpacklo_epi64(b3, b7);
    r[7] = _mm_unpackhi_epi64(b3, b7);
}

int sa8d8(const uint8_t* a, int as, const uint8_t* b, int bs) {
    __m128i r[8];
    for (int y = 0; y < 8; ++y) r[y] = diff8(a + y * as, b + y * bs);
    for (int step = 1; step < 8; step <<= 1)
        for (int i = 0; i < 8; i += step * 2)
            for (int j = i; j < i + step; ++j) butterfly(r[j], r[j + step]);
    transpose8(r);
    for (int step = 1; step < 4; step <<= 1)
        for (int i = 0; i < 8; i += step * 2)
            for (int j = i; j < i + step; ++j) butterfly(r[j], r[j + step]);
    __m128i acc = _mm_setzero_si128();
    const __m128i ones = _mm_set1_epi16(1);
    for (int j = 0; j < 4; ++j) acc = _mm_add_epi32(acc, _mm_madd_epi16(_mm_max_epi16(abs16(r[j]), abs16(r[j + 4])), ones));
    return (horizontal32(acc) + 1) >> 1;
}

int ssd16(const uint8_t* a, int as, const uint8_t* b, int bs) {
    const __m128i zero = _mm_setzero_si128();
    __m128i acc = _mm_setzero_si128();
    for (int y = 0; y < 16; ++y) {
        const __m128i x = load16(a + y * as), z = load16(b + y * bs);
        const __m128i lo = _mm_sub_epi16(_mm_unpacklo_epi8(x, zero), _mm_unpacklo_epi8(z, zero));
        const __m128i hi = _mm_sub_epi16(_mm_unpackhi_epi8(x, zero), _mm_unpackhi_epi8(z, zero));
        acc = _mm_add_epi32(acc, _mm_add_epi32(_mm_madd_epi16(lo, lo), _mm_madd_epi16(hi, hi)));
    }
    return horizontal32(acc);
}

int ssd8(const uint8_t* a, int as, const uint8_t* b, int bs) {
    __m128i acc = _mm_setzero_si128();
    for (int y = 0; y < 8; ++y) {
        const __m128i d = diff8(a + y * as, b + y * bs);
        acc = _mm_add_epi32(acc, _mm_madd_epi16(d, d));
    }
    return horizontal32(acc);
}

void average(uint8_t* dst, int ds, const uint8_t* a, int as, const uint8_t* b, int bs, int w, int h) {
    if (w == 16) {
        for (int r = 0; r < h; ++r) _mm_storeu_si128(reinterpret_cast<__m128i*>(dst + r * ds), _mm_avg_epu8(load16(a + r * as), load16(b + r * bs)));
    } else if (w == 8) {
        for (int r = 0; r < h; ++r) _mm_storel_epi64(reinterpret_cast<__m128i*>(dst + r * ds), _mm_avg_epu8(load8(a + r * as), load8(b + r * bs)));
    } else {
        for (int r = 0; r < h; ++r)
            for (int c = 0; c < w; ++c) dst[r * ds + c] = uint8_t((a[r * as + c] + b[r * bs + c] + 1) >> 1);
    }
}

inline __m128i tap6(__m128i p0, __m128i p1, __m128i p2, __m128i p3, __m128i p4, __m128i p5) {
    const __m128i outer = _mm_add_epi16(p0, p5), mid = _mm_add_epi16(p1, p4), inner = _mm_add_epi16(p2, p3);
    const __m128i mid5 = _mm_add_epi16(_mm_slli_epi16(mid, 2), mid);
    const __m128i inner20 = _mm_add_epi16(_mm_slli_epi16(inner, 4), _mm_slli_epi16(inner, 2));
    return _mm_add_epi16(_mm_sub_epi16(outer, mid5), inner20);
}

inline __m128i widen(const uint8_t* p) { return _mm_unpacklo_epi8(load8(p), _mm_setzero_si128()); }

inline __m128i to32lo(__m128i v) { return _mm_srai_epi32(_mm_unpacklo_epi16(v, v), 16); }
inline __m128i to32hi(__m128i v) { return _mm_srai_epi32(_mm_unpackhi_epi16(v, v), 16); }

inline __m128i tap6x32(__m128i s0, __m128i s1, __m128i s2) {
    const __m128i five = _mm_add_epi32(_mm_slli_epi32(s1, 2), s1);
    const __m128i twenty = _mm_add_epi32(_mm_slli_epi32(s2, 4), _mm_slli_epi32(s2, 2));
    return _mm_add_epi32(_mm_sub_epi32(s0, five), twenty);
}

void halfRow(const uint8_t* row, int stride, int x0, int x1, int16_t* scratch, uint8_t* H, uint8_t* V, uint8_t* C) {
    int16_t* t = scratch - (x0 - 2);
    int x = x0 - 2;
    for (; x + 8 <= x1 + 3; x += 8) {
        const uint8_t* p = row + x;
        _mm_storeu_si128(reinterpret_cast<__m128i*>(t + x), tap6(widen(p - 2 * stride), widen(p - stride), widen(p), widen(p + stride), widen(p + 2 * stride), widen(p + 3 * stride)));
    }
    for (; x < x1 + 3; ++x) {
        const uint8_t* p = row + x;
        t[x] = int16_t(p[-2 * stride] - 5 * p[-stride] + 20 * p[0] + 20 * p[stride] - 5 * p[2 * stride] + p[3 * stride]);
    }
    const __m128i r16 = _mm_set1_epi16(16);
    const __m128i r512 = _mm_set1_epi32(512);
    x = x0;
    for (; x + 8 <= x1; x += 8) {
        const uint8_t* p = row + x;
        const __m128i b1 = tap6(widen(p - 2), widen(p - 1), widen(p), widen(p + 1), widen(p + 2), widen(p + 3));
        _mm_storel_epi64(reinterpret_cast<__m128i*>(H + x), _mm_packus_epi16(_mm_srai_epi16(_mm_add_epi16(b1, r16), 5), _mm_setzero_si128()));
        const __m128i h1 = _mm_loadu_si128(reinterpret_cast<const __m128i*>(t + x));
        _mm_storel_epi64(reinterpret_cast<__m128i*>(V + x), _mm_packus_epi16(_mm_srai_epi16(_mm_add_epi16(h1, r16), 5), _mm_setzero_si128()));
        const __m128i m2 = _mm_loadu_si128(reinterpret_cast<const __m128i*>(t + x - 2));
        const __m128i m1 = _mm_loadu_si128(reinterpret_cast<const __m128i*>(t + x - 1));
        const __m128i c1 = _mm_loadu_si128(reinterpret_cast<const __m128i*>(t + x + 1));
        const __m128i c2 = _mm_loadu_si128(reinterpret_cast<const __m128i*>(t + x + 2));
        const __m128i c3 = _mm_loadu_si128(reinterpret_cast<const __m128i*>(t + x + 3));
        const __m128i lo = tap6x32(_mm_add_epi32(to32lo(m2), to32lo(c3)), _mm_add_epi32(to32lo(m1), to32lo(c2)), _mm_add_epi32(to32lo(h1), to32lo(c1)));
        const __m128i hi = tap6x32(_mm_add_epi32(to32hi(m2), to32hi(c3)), _mm_add_epi32(to32hi(m1), to32hi(c2)), _mm_add_epi32(to32hi(h1), to32hi(c1)));
        const __m128i j = _mm_packs_epi32(_mm_srai_epi32(_mm_add_epi32(lo, r512), 10), _mm_srai_epi32(_mm_add_epi32(hi, r512), 10));
        _mm_storel_epi64(reinterpret_cast<__m128i*>(C + x), _mm_packus_epi16(j, _mm_setzero_si128()));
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
    const __m128i b = _mm_set1_epi32(bias);
    const __m128i s = _mm_cvtsi32_si128(shift);
    __m128i any = _mm_setzero_si128();
    for (int i = 0; i < count; i += 8) {
        const __m128i c = _mm_loadu_si128(reinterpret_cast<const __m128i*>(coef + i));
        const __m128i a = abs16(c);
        const __m128i m = _mm_packs_epi32(_mm_loadu_si128(reinterpret_cast<const __m128i*>(mf + i)), _mm_loadu_si128(reinterpret_cast<const __m128i*>(mf + i + 4)));
        const __m128i pl = _mm_mullo_epi16(a, m), ph = _mm_mulhi_epu16(a, m);
        __m128i lo = _mm_add_epi32(_mm_unpacklo_epi16(pl, ph), b);
        __m128i hi = _mm_add_epi32(_mm_unpackhi_epi16(pl, ph), b);
        lo = _mm_sra_epi32(lo, s);
        hi = _mm_sra_epi32(hi, s);
        const __m128i q = _mm_packs_epi32(lo, hi);
        const __m128i sign = _mm_srai_epi16(c, 15);
        _mm_storeu_si128(reinterpret_cast<__m128i*>(levels + i), _mm_sub_epi16(_mm_xor_si128(q, sign), sign));
        any = _mm_or_si128(any, q);
    }
    return _mm_movemask_epi8(_mm_cmpeq_epi8(any, _mm_setzero_si128())) != 0xFFFF;
}

}

void initKernelsX86(Kernels& k) {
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
    if (hasAvx2()) {
        k.satd[0] = satd16Avx2<16>;
        k.satd[1] = satd16Avx2<8>;
    }
}

}
#else

namespace absent::avc {

void initKernelsX86(Kernels&) {}

}
#endif
