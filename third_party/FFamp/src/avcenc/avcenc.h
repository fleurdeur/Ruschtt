#pragma once
#include "absent/media.h"
#include <atomic>
#include <condition_variable>
#include <cstdint>
#include <cstring>
#include <functional>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

namespace absent::avc {

extern const int8_t cabacInit[4][460][2];
extern const uint8_t rangeLps[64][4];
extern const uint8_t nextLps[64];
extern const uint8_t nextMps[64];
extern const uint8_t sig8x8Frame[63];
extern const uint8_t last8x8[63];
extern const uint8_t alphaTable[52];
extern const uint8_t betaTable[52];
extern const uint8_t tc0Table[52][3];
extern const uint8_t chromaQp[52];
extern const uint8_t zigzag4x4[16];
extern const uint8_t zigzag8x8[64];

template <class T>
inline T clip3(T lo, T hi, T v) { return v < lo ? lo : v > hi ? hi : v; }
inline uint8_t clip1(int v) { return uint8_t(v < 0 ? 0 : v > 255 ? 255 : v); }

constexpr int blockX[16] = {0, 4, 0, 4, 8, 12, 8, 12, 0, 4, 0, 4, 8, 12, 8, 12};
constexpr int blockY[16] = {0, 0, 4, 4, 0, 0, 4, 4, 8, 8, 12, 12, 8, 8, 12, 12};
constexpr int blockRaster[16] = {0, 1, 4, 5, 2, 3, 6, 7, 8, 9, 12, 13, 10, 11, 14, 15};

struct Plane {
    std::vector<uint8_t> data;
    uint8_t* origin = nullptr;
    int stride = 0;
    int width = 0;
    int height = 0;
    int pad = 0;
    void make(int w, int h, int padding);
    uint8_t* at(int x, int y) const { return origin + intptr_t(y) * stride + x; }
    void extendRows(int from, int to);
};

enum MbKind : uint8_t { MbI4x4, MbI8x8, MbI16x16, MbPL016x16, MbP16x8, MbP8x16, MbP8x8, MbPSkip, MbB };

struct MbState {
    uint8_t kind = MbPSkip;
    uint8_t cbp = 0;
    uint8_t chromaMode = 0;
    uint8_t intra16Mode = 0;
    bool transform8 = false;
    bool intra = false;
    bool skip = false;
    int8_t qp = 0;
    int8_t qpDelta = 0;
    uint8_t dcFlags = 0;
    int8_t ref[4] = {0, 0, 0, 0};
    int8_t intraModes[16] = {};
    uint8_t nz[16] = {};
    uint8_t nzChroma[2][4] = {};
    int16_t mv[16][2] = {};
    uint8_t mvd[16][2] = {};
};

struct Frame {
    Plane luma, cb, cr;
    Plane half[3];
    std::vector<MbState> mbs;
    int frameNum = 0;
    int poc = 0;
    int64_t pts = 0;
    std::atomic<int> readyRows{0};
    std::mutex lock;
    std::condition_variable moved;
    void make(int mbWidth, int mbHeight);
    void publish(int rows);
    void waitRows(int rows);
};

struct Source {
    Plane luma, cb, cr;
    int64_t pts = 0;
    int64_t index = 0;
    void make(int mbWidth, int mbHeight);
};

struct Cabac {
    uint8_t state[460] = {};
    uint32_t low = 0;
    uint32_t range = 510;
    int queue = -9;
    std::vector<uint8_t>* out = nullptr;
    void start(int initKind, int qp, std::vector<uint8_t>* bytes);
    void put();
    void decision(int ctx, int bin) {
        uint8_t s = state[ctx];
        uint32_t lps = rangeLps[s >> 1][(range >> 6) & 3];
        range -= lps;
        if (bin != (s & 1)) {
            low += range;
            range = lps;
            state[ctx] = uint8_t((nextLps[s >> 1] << 1) | ((s >> 1) == 0 ? 1 - (s & 1) : (s & 1)));
        } else {
            state[ctx] = uint8_t((nextMps[s >> 1] << 1) | (s & 1));
        }
        renorm();
    }
    void renorm() {
        int shift = __builtin_clz(range) - 23;
        range <<= shift;
        low <<= shift;
        queue += shift;
        if (queue >= 0) put();
    }
    void bypass(int bin) {
        low <<= 1;
        if (bin) low += range;
        if (++queue >= 0) put();
    }
    void bypassBits(uint32_t value, int count) {
        while (count-- > 0) bypass((value >> count) & 1);
    }
    void terminate(int bin) {
        range -= 2;
        if (bin) {
            low += range;
            range = 2;
        }
        renorm();
    }
    void finish();
};

struct CabacCost {
    uint8_t state[460] = {};
    uint32_t bits = 0;
    void decision(int ctx, int bin);
    void bypass(int) { bits += 256; }
    void bypassBits(uint32_t, int count) { bits += 256u * uint32_t(count); }
    void terminate(int bin) { bits += bin ? 7 * 256 : 2; }
};

extern uint16_t entropyBits[128][2];

struct BitWriter {
    std::vector<uint8_t> bytes;
    uint64_t acc = 0;
    int count = 0;
    void put(uint32_t value, int bits);
    void ue(uint32_t value);
    void se(int32_t value);
    void trailing();
    void alignOnes();
};

std::vector<uint8_t> nalUnit(int refIdc, int type, const std::vector<uint8_t>& rbsp);

struct Config {
    int width = 0;
    int height = 0;
    uint32_t timescale = 90000;
    double fps = 30;
    int bitrate = 0;
    int qp = 26;
    int keyInterval = 30;
    bool bframes = false;
    int threads = 1;
    int speed = 1;
    double treeStrength = 2.0;
    Color color{true};
    std::function<void(const Plane&, const Plane&, const Plane&)> recon;
    std::function<void(const std::string&)> log;
};

struct Params {
    int mbWidth = 0;
    int mbHeight = 0;
    int level = 40;
    int frameNumBits = 4;
    int maxVmv = 512;
    int vmvLimit = 0;
    bool transform8 = true;
};

struct Level {
    int idc;
    int mbps;
    int fs;
    int dpb;
    int br;
    int cpb;
    int vmv;
};

const Level& pickLevel(int mbWidth, int mbHeight, double fps, int bitrate, int refs);

struct MbCoding;

class Encoder {
public:
    Encoder();
    ~Encoder();
    bool open(const Config& config, std::string* error);
    bool encode(const uint8_t* const planes[3], const size_t strides[3], int64_t pts, const std::function<void(Packet&&)>& sink);
    bool finish(const std::function<void(Packet&&)>& sink);
    std::vector<uint8_t> avcConfig() const;
    std::string stats() const;
    struct Impl;

private:
    std::unique_ptr<Impl> impl;
};

void intra4x4Predict(uint8_t* dst, int stride, const uint8_t* top, const uint8_t* left, int topLeft, int mode, int available);
void intra8x8Filter(uint8_t* edge, const uint8_t* top, const uint8_t* left, int topLeft, int available);
void intra8x8Predict(uint8_t* dst, int stride, const uint8_t* edge, int mode, int available);
void intra16Predict(uint8_t* dst, int stride, const uint8_t* top, const uint8_t* left, int topLeft, int mode, int available);
void chromaPredict(uint8_t* dst, int stride, const uint8_t* top, const uint8_t* left, int topLeft, int mode, int available);

enum Available { HasLeft = 1, HasTop = 2, HasTopRight = 4, HasTopLeft = 8 };

void forward4x4(int16_t out[16], const uint8_t* src, int srcStride, const uint8_t* pred, int predStride);
void forward8x8(int16_t out[64], const uint8_t* src, int srcStride, const uint8_t* pred, int predStride);
void inverse4x4(uint8_t* dst, int stride, const int32_t coef[16]);
void inverse8x8(uint8_t* dst, int stride, const int32_t coef[64]);

struct QuantTables {
    int32_t mf4[6][16];
    int32_t mf8[6][64];
    int32_t v4[6][16];
    int32_t v8[6][64];
};
extern QuantTables quantTables;
void buildQuantTables();

using PixelMetric = int (*)(const uint8_t* a, int as, const uint8_t* b, int bs);

struct Kernels {
    PixelMetric sad[5] = {};
    PixelMetric satd[5] = {};
    PixelMetric sa8d = nullptr;
    PixelMetric ssd[3] = {};
    void (*average)(uint8_t* dst, int ds, const uint8_t* a, int as, const uint8_t* b, int bs, int w, int h) = nullptr;
    void (*halfRow)(const uint8_t* row, int stride, int x0, int x1, int16_t* scratch, uint8_t* h, uint8_t* v, uint8_t* c) = nullptr;
    int (*quant)(int16_t* levels, const int16_t* coef, const int32_t* mf, int bias, int shift, int count) = nullptr;
};

extern Kernels kernels;
void initKernels();
void initKernelsNeon(Kernels& k);
void initKernelsX86(Kernels& k);
void scalarKernels(Kernels& k);

int sizeIndex(int w, int h);
int sad(const uint8_t* a, int as, const uint8_t* b, int bs, int w, int h);
int satd(const uint8_t* a, int as, const uint8_t* b, int bs, int w, int h);
int sa8d(const uint8_t* a, int as, const uint8_t* b, int bs);
uint64_t ssd(const uint8_t* a, int as, const uint8_t* b, int bs, int w, int h);

void halfPlanes(const Plane& full, Plane* half, int fromRow, int toRow);
void lumaMc(uint8_t* dst, int ds, const Plane& full, const Plane* half, int x, int y, int mvx, int mvy, int w, int h);
void chromaMc(uint8_t* dst, int ds, const Plane& plane, int x, int y, int mvx, int mvy, int w, int h);

void deblockRow(Frame& frame, int row, int mbWidth, int alphaOffset, int betaOffset);

}
