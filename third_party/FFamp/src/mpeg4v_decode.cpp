#include "aac_config.h"
#include "mpv.h"
#include "soft_video.h"
#include <algorithm>
#include <cstdlib>
#include <cstring>

namespace absent {

namespace {

using mpv::Frame;
using mpv::kBad;
using mpv::Vlc;

const char* const kCoefCodes[102] = {"10", "1111", "010101", "0010111", "00011111", "000100101", "000100100", "0000100001", "0000100000", "00000000111", "00000000110", "00000100000", "110", "010100", "00011110", "0000001111", "00000100001", "000001010000", "1110", "00011101", "0000001110", "000001010001", "01101", "000100011", "0000001101", "01100", "000100010", "000001010010", "01011", "0000001100", "000001010011", "010011", "0000001011", "000001010100", "010010", "0000001010", "010001", "0000001001", "010000", "0000001000", "0010110", "000001010101", "0010101", "0010100", "00011100", "00011011", "000100001", "000100000", "000011111", "000011110", "000011101", "000011100", "000011011", "000011010", "00000100010", "00000100011", "000001010110", "000001010111", "0111", "000011001", "00000000101", "001111", "00000000100", "001110", "001101", "001100", "0010011", "0010010", "0010001", "0010000", "00011010", "00011001", "00011000", "00010111", "00010110", "00010101", "00010100", "00010011", "000011000", "000010111", "000010110", "000010101", "000010100", "000010011", "000010010", "000010001", "0000000111", "0000000110", "0000000101", "0000000100", "00000100100", "00000100101", "00000100110", "00000100111", "000001011000", "000001011001", "000001011010", "000001011011", "000001011100", "000001011101", "000001011110", "000001011111"};
const uint8_t kInterRun[102] = {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 1, 1, 2, 2, 2, 2, 3, 3, 3, 4, 4, 4, 5, 5, 5, 6, 6, 6, 7, 7, 8, 8, 9, 9, 10, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24, 25, 26, 0, 0, 0, 1, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24, 25, 26, 27, 28, 29, 30, 31, 32, 33, 34, 35, 36, 37, 38, 39, 40};
const uint8_t kInterLevel[102] = {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 1, 2, 3, 4, 5, 6, 1, 2, 3, 4, 1, 2, 3, 1, 2, 3, 1, 2, 3, 1, 2, 3, 1, 2, 1, 2, 1, 2, 1, 2, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 2, 3, 1, 2, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1};
const uint8_t kIntraLast[102] = {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0, 1, 1, 1, 1, 0, 1, 1, 0, 1, 1, 1, 0, 0, 0, 1, 1, 1, 1, 0, 1, 1, 1, 1, 1, 1, 1, 0, 1, 1, 1, 1, 1, 1, 1, 0, 1, 1, 1, 1, 1, 1, 1};
const uint8_t kIntraRun[102] = {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 1, 0, 4, 0, 2, 2, 1, 0, 3, 6, 0, 4, 3, 8, 4, 5, 1, 1, 2, 7, 1, 3, 0, 1, 1, 2, 3, 5, 6, 7, 1, 9, 2, 7, 0, 11, 0, 1, 0, 2, 5, 0, 5, 6, 3, 4, 9, 8, 9, 10, 0, 6, 7, 8, 12, 0, 1, 10, 11, 12, 13, 14, 13, 0, 1, 2, 3, 4, 15, 16, 14, 0, 5, 6, 17, 18, 19, 20};
const uint8_t kIntraLevel[102] = {1, 3, 6, 9, 10, 13, 14, 17, 18, 21, 22, 23, 2, 2, 11, 19, 24, 25, 1, 12, 20, 26, 4, 15, 7, 5, 2, 27, 1, 4, 9, 7, 4, 3, 8, 3, 1, 2, 1, 3, 3, 10, 2, 1, 4, 2, 16, 5, 6, 3, 3, 2, 2, 2, 8, 2, 5, 3, 1, 1, 6, 1, 7, 1, 1, 2, 1, 1, 1, 1, 1, 1, 1, 1, 3, 1, 1, 1, 1, 4, 2, 1, 1, 1, 1, 1, 1, 5, 3, 2, 2, 2, 1, 1, 1, 8, 2, 2, 1, 1, 1, 1};
const char* const kMvdCodes[65] = {"0000000000101", "0000000000111", "000000000101", "000000000111", "000000001001", "000000001011", "000000001101", "000000001111", "00000001001", "00000001011", "00000001101", "00000001111", "00000010001", "00000010011", "00000010101", "00000010111", "00000011001", "00000011011", "00000011101", "00000011111", "00000100001", "00000100011", "0000010011", "0000010101", "0000010111", "00000111", "00001001", "00001011", "0000111", "00011", "0011", "011", "1", "010", "0010", "00010", "0000110", "00001010", "00001000", "00000110", "0000010110", "0000010100", "0000010010", "00000100010", "00000100000", "00000011110", "00000011100", "00000011010", "00000011000", "00000010110", "00000010100", "00000010010", "00000010000", "00000001110", "00000001100", "00000001010", "00000001000", "000000001110", "000000001100", "000000001010", "000000001000", "000000000110", "000000000100", "0000000000110", "0000000000100"};
const char* const kIntraMcbpcCodes[9] = {"1", "001", "010", "011", "0001", "000001", "000010", "000011", "000000001"};
const int kIntraMcbpcValues[9] = {12, 13, 14, 15, 16, 17, 18, 19, 255};
const char* const kInterMcbpcCodes[21] = {"1", "0011", "0010", "000101", "011", "0000111", "0000110", "000000101", "010", "0000101", "0000100", "00000101", "00011", "00000100", "00000011", "0000011", "000100", "000000100", "000000011", "000000010", "000000001"};
const char* const kCbpyCodes[16] = {"0011", "00101", "00100", "1001", "00011", "0111", "000010", "1011", "00010", "000011", "0101", "1010", "0100", "1000", "0110", "11"};
const char* const kLumaDcCodes[13] = {"011", "11", "10", "010", "001", "0001", "00001", "000001", "0000001", "00000001", "000000001", "0000000001", "00000000001"};
const char* const kChromaDcCodes[13] = {"11", "10", "01", "001", "0001", "00001", "000001", "0000001", "00000001", "000000001", "0000000001", "00000000001", "000000000001"};
const char* const kBTypeCodes[4] = {"1", "01", "001", "0001"};
const char* const kWarpLengthCodes[15] = {"00", "010", "011", "100", "101", "110", "1110", "11110", "111110", "1111110", "11111110", "111111110", "1111111110", "11111111110", "111111111110"};
const uint8_t kZigzag[64] = {0, 1, 8, 16, 9, 2, 3, 10, 17, 24, 32, 25, 18, 11, 4, 5, 12, 19, 26, 33, 40, 48, 41, 34, 27, 20, 13, 6, 7, 14, 21, 28, 35, 42, 49, 56, 57, 50, 43, 36, 29, 22, 15, 23, 30, 37, 44, 51, 58, 59, 52, 45, 38, 31, 39, 46, 53, 60, 61, 54, 47, 55, 62, 63};
const uint8_t kAltHorizontal[64] = {0, 1, 2, 3, 8, 9, 16, 17, 10, 11, 4, 5, 6, 7, 15, 14, 13, 12, 19, 18, 24, 25, 32, 33, 26, 27, 20, 21, 22, 23, 28, 29, 30, 31, 34, 35, 40, 41, 48, 49, 42, 43, 36, 37, 38, 39, 44, 45, 46, 47, 50, 51, 56, 57, 58, 59, 52, 53, 54, 55, 60, 61, 62, 63};
const uint8_t kAltVertical[64] = {0, 8, 16, 24, 1, 9, 2, 10, 17, 25, 32, 40, 48, 56, 57, 49, 41, 33, 26, 18, 3, 11, 4, 12, 19, 27, 34, 42, 50, 58, 35, 43, 51, 59, 20, 28, 5, 13, 6, 14, 21, 29, 36, 44, 52, 60, 37, 45, 53, 61, 22, 30, 7, 15, 23, 31, 38, 46, 54, 62, 39, 47, 55, 63};
const uint8_t kDefaultIntra[64] = {8, 17, 18, 19, 21, 23, 25, 27, 17, 18, 19, 21, 23, 25, 27, 28, 20, 21, 22, 23, 24, 26, 28, 30, 21, 22, 23, 24, 26, 28, 30, 32, 22, 23, 24, 26, 28, 30, 32, 35, 23, 24, 26, 28, 30, 32, 35, 38, 25, 26, 28, 30, 32, 35, 38, 41, 27, 28, 30, 32, 35, 38, 41, 45};
const uint8_t kDefaultInter[64] = {16, 17, 18, 19, 20, 21, 22, 23, 17, 18, 19, 20, 21, 22, 23, 24, 18, 19, 20, 21, 22, 23, 24, 25, 19, 20, 21, 22, 23, 24, 26, 27, 20, 21, 22, 23, 25, 26, 27, 28, 21, 22, 23, 24, 26, 27, 28, 30, 22, 23, 24, 26, 27, 28, 30, 31, 23, 24, 25, 27, 28, 30, 31, 33};
const uint8_t kChromaRound[16] = {0, 0, 0, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 2, 2};
const int kDquant[4] = {-1, -2, 1, 2};
const int kDivxRound[8] = {0, 0, 1, 1, 0, 0, 0, 1};
const int kDcThreshold[8] = {32, 13, 15, 17, 19, 21, 23, 0};

struct Tables {
    Vlc coef, mvd, intraMcbpc, interMcbpc, cbpy, lumaDc, chromaDc, bType, warpLength;
    uint8_t maxLevel[2][2][64] = {};
    uint8_t maxRun[2][2][64] = {};

    Tables() {
        int values[102];
        for (int i = 0; i < 102; ++i) values[i] = i;
        const char* withEscape[103];
        for (int i = 0; i < 102; ++i) withEscape[i] = kCoefCodes[i];
        withEscape[102] = "0000011";
        values[101] = 101;
        int escapeValues[103];
        for (int i = 0; i < 103; ++i) escapeValues[i] = i;
        coef.build(withEscape, escapeValues, 103);
        for (int i = 0; i < 65; ++i) values[i] = i - 32;
        mvd.build(kMvdCodes, values, 65);
        intraMcbpc.build(kIntraMcbpcCodes, kIntraMcbpcValues, 9);
        for (int i = 0; i < 20; ++i) values[i] = i;
        values[20] = 255;
        interMcbpc.build(kInterMcbpcCodes, values, 21);
        for (int i = 0; i < 16; ++i) values[i] = i;
        cbpy.build(kCbpyCodes, values, 16);
        lumaDc.build(kLumaDcCodes, values, 13);
        chromaDc.build(kChromaDcCodes, values, 13);
        bType.build(kBTypeCodes, values, 4);
        warpLength.build(kWarpLengthCodes, values, 15);
        for (int intra = 0; intra < 2; ++intra) {
            for (int i = 0; i < 102; ++i) {
                const int last = intra ? kIntraLast[i] : i >= 58;
                const int run = intra ? kIntraRun[i] : kInterRun[i];
                const int level = intra ? kIntraLevel[i] : kInterLevel[i];
                maxLevel[intra][last][run] = uint8_t(std::max<int>(maxLevel[intra][last][run], level));
                maxRun[intra][last][level] = uint8_t(std::max<int>(maxRun[intra][last][level], run));
            }
        }
    }
};

const Tables& tables() {
    static const Tables made;
    return made;
}

enum : int { kI = 0, kP = 1, kB = 2, kS = 3 };
enum : uint8_t { kSkip = 0, kInter = 1, kIntra = 2, kGmc = 3 };

struct MbInfo {
    uint8_t kind = kSkip;
    uint8_t field = 0;
    uint8_t select = 0;
    uint8_t four = 0;
    int16_t mv[4][2] = {};
    int16_t fmv[2][2] = {};
};

struct PredBlock {
    int16_t dc = 1024;
    int16_t row[7] = {};
    int16_t col[7] = {};
};

struct Ref {
    Frame frame;
    std::vector<MbInfo> info;
    int64_t time = 0;
    bool valid = false;
};

struct Vol {
    bool valid = false;
    int verid = 1;
    int resolution = 1;
    int timeBits = 1;
    int width = 0;
    int height = 0;
    bool interlaced = false;
    int sprite = 0;
    int warpPoints = 0;
    int warpAccuracy = 0;
    int quantBits = 5;
    bool mpegQuant = false;
    uint8_t intraMatrix[64] = {};
    uint8_t interMatrix[64] = {};
    bool quarterPel = false;
    bool resync = true;
    bool partitioned = false;
    bool reversible = false;
    bool unsupported = false;
};

int divRound(int a, int b) { return a >= 0 ? (a + b / 2) / b : -((-a + b / 2) / b); }

int median(int a, int b, int c) { return std::max(std::min(a, b), std::min(std::max(a, b), c)); }

int chromaFromLuma(int v) { return (v >> 1) | (v & 1); }

int chromaFromSum(int sum) {
    const int a = std::abs(sum);
    const int v = (a >> 4) * 2 + kChromaRound[a & 15];
    return sum < 0 ? -v : v;
}

struct Mpeg4Decoder : SoftDecoder {
    Vol vol;
    std::vector<uint8_t> headers;
    int divxChroma = 0;
    bool xvid = false;
    int mbw = 0, mbh = 0, mbCount = 0, mbBits = 1;
    int edgeW = 0, edgeH = 0;
    Ref refs[3];
    int past = -1, future = -1;
    Frame bFrame;
    int64_t timeBase = 0, lastTimeBase = 0;
    std::vector<int32_t> sliceOf;
    std::vector<uint8_t> intraOf;
    std::vector<uint8_t> qpOf;
    std::vector<int16_t> mvGrid;
    std::vector<PredBlock> pred;
    int32_t slice = 0;
    std::vector<MbInfo> current;

    int type = kI, quant = 1, fcodeF = 1, fcodeB = 1, rounding = 0, dcThreshold = 32;
    bool topFirst = true, altScan = false;
    int64_t time = 0;
    int warp[3][2] = {};
    int trb = 0, trd = 1;
    int64_t gmcA = 0, gmcB = 0, gmcC = 0, gmcD = 0, gmcE = 0, gmcF = 0;
    int gmcShift = 0;
    int64_t gmcCa = 0, gmcCb = 0, gmcCc = 0, gmcCd = 0, gmcCe = 0, gmcCf = 0;
    int gmcCShift = 0;

    alignas(16) int16_t blocks[6][64] = {};
    alignas(16) uint8_t scratch[16 * 16 * 2];

    const char* name() const override { return "ffamp-mpeg4"; }

    void reset() override {
        for (Ref& r : refs) r.valid = false;
        past = future = -1;
        timeBase = lastTimeBase = 0;
    }

    void layout() {
        mbw = (vol.width + 15) / 16;
        mbh = (vol.height + 15) / 16;
        mbCount = mbw * mbh;
        edgeW = mbw * 16;
        edgeH = mbh * 16;
        mbBits = 1;
        while ((1 << mbBits) < mbCount) ++mbBits;
        sliceOf.assign(size_t(mbCount), -1);
        intraOf.assign(size_t(mbCount), 0);
        qpOf.assign(size_t(mbCount), 1);
        mvGrid.assign(size_t(mbCount) * 8, 0);
        pred.assign(size_t(mbCount) * 6, PredBlock());
        current.assign(size_t(mbCount), MbInfo());
        for (Ref& r : refs) {
            r.frame.shape(mbw * 16, mbh * 16, mbw * 8, mbh * 8);
            r.info.assign(size_t(mbCount), MbInfo());
            r.valid = false;
        }
        bFrame.shape(mbw * 16, mbh * 16, mbw * 8, mbh * 8);
        past = future = -1;
    }

    bool parseVol(BitReader& br) {
        Vol v;
        br.skip(1);
        br.skip(8);
        if (br.bit()) {
            v.verid = int(br.read(4));
            br.skip(3);
        }
        if (br.read(4) == 15) br.skip(16);
        if (br.bit()) {
            if (br.read(2) != 1) v.unsupported = true;
            br.skip(1);
            if (br.bit()) br.skip(79);
        }
        const int shape = int(br.read(2));
        if (shape != 0) v.unsupported = true;
        br.skip(1);
        v.resolution = int(br.read(16));
        if (v.resolution <= 0) return false;
        while ((1 << v.timeBits) < v.resolution) ++v.timeBits;
        br.skip(1);
        if (br.bit()) br.skip(v.timeBits);
        br.skip(1);
        v.width = int(br.read(13));
        br.skip(1);
        v.height = int(br.read(13));
        br.skip(1);
        if (v.width <= 0 || v.height <= 0 || v.width > 8192 || v.height > 8192) return false;
        v.interlaced = br.bit();
        br.skip(1);
        v.sprite = int(v.verid == 1 ? br.read(1) : br.read(2));
        if (v.sprite == 1 || v.sprite == 3) v.unsupported = true;
        if (v.sprite == 1 || v.sprite == 2) {
            if (v.sprite != 2) br.skip(56);
            v.warpPoints = int(br.read(6));
            v.warpAccuracy = int(br.read(2));
            if (br.bit()) v.unsupported = true;
            if (v.sprite != 2) br.skip(1);
            if (v.warpPoints > 3) v.unsupported = true;
        }
        if (br.bit()) {
            v.quantBits = int(br.read(4));
            if (br.read(4) != 8) v.unsupported = true;
            if (v.quantBits < 3 || v.quantBits > 9) return false;
        }
        v.mpegQuant = br.bit();
        memcpy(v.intraMatrix, kDefaultIntra, 64);
        memcpy(v.interMatrix, kDefaultInter, 64);
        if (v.mpegQuant) {
            for (uint8_t* matrix : {v.intraMatrix, v.interMatrix}) {
                if (!br.bit()) continue;
                int last = 0, i = 0;
                for (; i < 64; ++i) {
                    const int value = int(br.read(8));
                    if (!value) break;
                    matrix[kZigzag[i]] = uint8_t(last = value);
                }
                if (i == 0) return false;
                for (; i < 64; ++i) matrix[kZigzag[i]] = uint8_t(last);
            }
        }
        if (v.verid != 1) v.quarterPel = br.bit();
        if (!br.bit()) v.unsupported = true;
        v.resync = !br.bit();
        v.partitioned = br.bit();
        if (v.partitioned) v.reversible = br.bit();
        if (v.verid != 1) {
            if (br.bit()) v.unsupported = true;
            if (br.bit()) v.unsupported = true;
        }
        if (br.bit()) v.unsupported = true;
        if (br.left() < 0) return false;
        if (v.partitioned) v.unsupported = true;
        v.valid = true;
        const bool resized = !vol.valid || v.width != vol.width || v.height != vol.height;
        vol = v;
        if (resized) layout();
        return true;
    }

    void parseUserData(const uint8_t* p, size_t n) {
        const std::string text(reinterpret_cast<const char*>(p), std::min<size_t>(n, 64));
        if (text.compare(0, 4, "XviD") == 0) xvid = true;
        if (text.compare(0, 4, "DivX") != 0) return;
        const int version = atoi(text.c_str() + 4);
        const size_t at = text.find_first_of("Bb", 4);
        if (at == std::string::npos) return;
        const int build = atoi(text.c_str() + at + (text.compare(at, 5, "Build") == 0 ? 5 : 1));
        divxChroma = version >= 500 && build <= 1813 ? (version < 503 ? 1 : 2) : 0;
    }

    int readMv(BitReader& br, int fcode, int predicted, bool& ok) {
        const int code = tables().mvd.read(br);
        if (code == kBad) {
            ok = false;
            return 0;
        }
        const int r = fcode - 1;
        int diff = code;
        if (r && code) {
            const int residual = int(br.read(r));
            diff = ((std::abs(code) - 1) << r) + residual + 1;
            if (code < 0) diff = -diff;
        }
        const int low = -32 << r, high = (32 << r) - 1, range = 64 << r;
        int v = predicted + diff;
        if (v < low) v += range;
        else if (v > high) v -= range;
        return v;
    }

    bool sameSlice(int mbx, int mby) const { return mbx >= 0 && mby >= 0 && mbx < mbw && mby < mbh && sliceOf[size_t(mby * mbw + mbx)] == slice; }

    void predictMv(int mbx, int mby, int block, int out[2]) const {
        const int gx = 2 * mbx + (block & 1), gy = 2 * mby + (block >> 1);
        int cx[3], cy[3];
        switch (block) {
        case 0: cx[0] = gx - 1, cy[0] = gy, cx[1] = gx, cy[1] = gy - 1, cx[2] = gx + 2, cy[2] = gy - 1; break;
        case 1: cx[0] = gx - 1, cy[0] = gy, cx[1] = gx, cy[1] = gy - 1, cx[2] = gx + 1, cy[2] = gy - 1; break;
        case 2: cx[0] = gx - 1, cy[0] = gy, cx[1] = gx, cy[1] = gy - 1, cx[2] = gx + 1, cy[2] = gy - 1; break;
        default: cx[0] = gx - 1, cy[0] = gy, cx[1] = gx - 1, cy[1] = gy - 1, cx[2] = gx, cy[2] = gy - 1; break;
        }
        int vx[3], vy[3];
        bool valid[3];
        int count = 0;
        for (int i = 0; i < 3; ++i) {
            valid[i] = sameSlice(cx[i] >> 1, cy[i] >> 1);
            if (valid[i]) {
                const int16_t* m = &mvGrid[(size_t(cy[i]) * size_t(2 * mbw) + size_t(cx[i])) * 2];
                vx[i] = m[0];
                vy[i] = m[1];
                ++count;
            } else {
                vx[i] = vy[i] = 0;
            }
        }
        if (count == 1) {
            for (int i = 0; i < 3; ++i) {
                if (valid[i]) {
                    out[0] = vx[i];
                    out[1] = vy[i];
                    return;
                }
            }
        }
        out[0] = median(vx[0], vx[1], vx[2]);
        out[1] = median(vy[0], vy[1], vy[2]);
    }

    void storeMv(int mbx, int mby, const int16_t mv[4][2]) {
        for (int b = 0; b < 4; ++b) {
            int16_t* m = &mvGrid[(size_t(2 * mby + (b >> 1)) * size_t(2 * mbw) + size_t(2 * mbx + (b & 1))) * 2];
            m[0] = mv[b][0];
            m[1] = mv[b][1];
        }
    }

    bool readCoefficients(BitReader& br, int16_t* out, int start, const uint8_t* scan, bool intra, int& count, uint8_t* where) {
        const Tables& t = tables();
        const uint8_t* runs = intra ? kIntraRun : kInterRun;
        const uint8_t* levels = intra ? kIntraLevel : kInterLevel;
        auto lastOf = [intra](int i) { return intra ? int(kIntraLast[i]) : int(i >= 58); };
        int pos = start;
        for (;;) {
            int index = t.coef.read(br);
            if (index == kBad) return false;
            int last, run, level;
            if (index == 102) {
                if (!br.bit()) {
                    index = t.coef.read(br);
                    if (index == kBad || index == 102) return false;
                    last = lastOf(index);
                    run = runs[index];
                    level = levels[index] + t.maxLevel[intra][last][run];
                    if (br.bit()) level = -level;
                } else if (!br.bit()) {
                    index = t.coef.read(br);
                    if (index == kBad || index == 102) return false;
                    last = lastOf(index);
                    level = levels[index];
                    run = runs[index] + t.maxRun[intra][last][level] + 1;
                    if (br.bit()) level = -level;
                } else {
                    last = int(br.read(1));
                    run = int(br.read(6));
                    br.skip(1);
                    level = int(br.read(12));
                    if (level >= 2048) level -= 4096;
                    br.skip(1);
                    if (!level) return false;
                }
            } else {
                last = lastOf(index);
                run = runs[index];
                level = levels[index];
                if (br.bit()) level = -level;
            }
            pos += run;
            if (pos > 63) return false;
            const int at = scan[pos];
            out[at] = int16_t(level);
            where[count++] = uint8_t(at);
            ++pos;
            if (last) return br.left() >= 0;
        }
    }

    static int dcScaler(int qp, bool luma) {
        if (qp < 5) return 8;
        if (luma) return qp < 9 ? 2 * qp : qp < 25 ? qp + 8 : 2 * qp - 16;
        return qp < 25 ? (qp + 13) / 2 : qp - 6;
    }

    PredBlock* predAt(int plane, int bx, int by) {
        if (plane == 0) return &pred[size_t(by) * size_t(2 * mbw) + size_t(bx)];
        return &pred[size_t(mbCount) * 4 + size_t(plane - 1) * size_t(mbCount) + size_t(by) * size_t(mbw) + size_t(bx)];
    }

    size_t mbOf(int plane, int bx, int by) const { return plane ? size_t(by * mbw + bx) : size_t((by >> 1) * mbw + (bx >> 1)); }

    const PredBlock* neighbor(int plane, int bx, int by) {
        const int mbx = plane ? bx : bx >> 1, mby = plane ? by : by >> 1;
        if (!sameSlice(mbx, mby) || !intraOf[size_t(mby * mbw + mbx)]) return nullptr;
        return predAt(plane, bx, by);
    }

    bool intraBlock(BitReader& br, int b, int mbx, int mby, bool coded, bool acPred, int qp, bool dcVlc, int16_t* out) {
        const int plane = b < 4 ? 0 : b - 3;
        const int bx = plane ? mbx : 2 * mbx + (b & 1), by = plane ? mby : 2 * mby + (b >> 1);
        const PredBlock* a = neighbor(plane, bx - 1, by);
        const PredBlock* c = neighbor(plane, bx, by - 1);
        const PredBlock* d = neighbor(plane, bx - 1, by - 1);
        const int fa = a ? a->dc : 1024, fb = d ? d->dc : 1024, fc = c ? c->dc : 1024;
        const bool fromAbove = std::abs(fa - fb) < std::abs(fb - fc);
        const int scaler = dcScaler(qp, plane == 0);
        int16_t qf[64] = {};
        uint8_t where[64];
        int count = 0;
        int start = 0;
        if (dcVlc) {
            const int size = (plane ? tables().chromaDc : tables().lumaDc).read(br);
            if (size == kBad) return false;
            int diff = 0;
            if (size) {
                diff = int(br.read(size));
                if (!(diff >> (size - 1))) diff -= (1 << size) - 1;
                if (size > 8) br.skip(1);
            }
            qf[0] = int16_t(diff);
            start = 1;
        }
        const uint8_t* scan = altScan ? kAltVertical : !acPred ? kZigzag : fromAbove ? kAltHorizontal : kAltVertical;
        if (coded && !readCoefficients(br, qf, start, scan, true, count, where)) return false;
        qf[0] = int16_t(qf[0] + divRound(fromAbove ? fc : fa, scaler));
        PredBlock* self = predAt(plane, bx, by);
        if (acPred) {
            const PredBlock* from = fromAbove ? c : a;
            if (from) {
                const int fromQp = qpOf[mbOf(plane, fromAbove ? bx : bx - 1, fromAbove ? by - 1 : by)];
                for (int i = 0; i < 7; ++i) {
                    const int value = fromAbove ? from->row[i] : from->col[i];
                    const int scaled = fromQp == qp ? value : divRound(value * fromQp, qp);
                    const int at = fromAbove ? i + 1 : (i + 1) * 8;
                    qf[at] = int16_t(qf[at] + scaled);
                }
            }
        }
        int dc = qf[0] * scaler;
        dc = std::clamp(dc, -2048, 2047);
        self->dc = int16_t(dc);
        for (int i = 0; i < 7; ++i) {
            self->row[i] = qf[i + 1];
            self->col[i] = qf[(i + 1) * 8];
        }
        out[0] = int16_t(dc);
        for (int i = 1; i < 64; ++i) {
            const int q = qf[i];
            if (!q) continue;
            int f;
            if (vol.mpegQuant) {
                f = (q * vol.intraMatrix[i] * qp * 2) / 16;
            } else {
                f = (2 * std::abs(q) + 1) * qp - ((qp & 1) ^ 1);
                if (q < 0) f = -f;
            }
            f = std::clamp(f, -2048, 2047);
            out[i] = int16_t(f);
        }
        return true;
    }

    bool interBlock(BitReader& br, int qp, int16_t* out, bool& dcOnly) {
        int16_t qf[64] = {};
        uint8_t where[64];
        int count = 0;
        if (!readCoefficients(br, qf, 0, altScan ? kAltVertical : kZigzag, false, count, where)) return false;
        int sum = 0;
        for (int k = 0; k < count; ++k) {
            const int i = where[k];
            const int q = qf[i];
            int f;
            if (vol.mpegQuant) {
                f = ((2 * q + (q > 0 ? 1 : -1)) * vol.interMatrix[i] * qp) / 16;
            } else {
                f = (2 * std::abs(q) + 1) * qp - ((qp & 1) ^ 1);
                if (q < 0) f = -f;
            }
            f = std::clamp(f, -2048, 2047);
            out[i] = int16_t(f);
            sum += f;
        }
        if (vol.mpegQuant && !(sum & 1)) out[63] = int16_t(out[63] ^ 1);
        dcOnly = true;
        for (int i = 1; i < 64 && dcOnly; ++i) dcOnly = !out[i];
        return true;
    }

    void blockPlace(Frame& f, int mbx, int mby, int b, bool fieldDct, uint8_t*& dst, ptrdiff_t& stride) const {
        if (b >= 4) {
            stride = f.stride[b - 3];
            dst = f.plane[b - 3] + mby * 8 * stride + mbx * 8;
            return;
        }
        const ptrdiff_t s = f.stride[0];
        uint8_t* origin = f.plane[0] + mby * 16 * s + mbx * 16 + (b & 1) * 8;
        if (fieldDct) {
            stride = 2 * s;
            dst = origin + (b >> 1) * s;
        } else {
            stride = s;
            dst = origin + (b >> 1) * 8 * s;
        }
    }

    bool intraMb(BitReader& br, Frame& f, int mbx, int mby, int cbp, bool acPred, int qp, bool dcVlc, bool fieldDct) {
        for (int b = 0; b < 6; ++b) {
            if (!intraBlock(br, b, mbx, mby, cbp & (32 >> b), acPred, qp, dcVlc, blocks[b])) return false;
            uint8_t* dst;
            ptrdiff_t stride;
            blockPlace(f, mbx, mby, b, fieldDct, dst, stride);
            mpv::idctPut(blocks[b], dst, stride);
        }
        return true;
    }

    bool residual(BitReader& br, Frame& f, int mbx, int mby, int cbp, int qp, bool fieldDct) {
        for (int b = 0; b < 6; ++b) {
            if (!(cbp & (32 >> b))) continue;
            bool dcOnly = false;
            if (!interBlock(br, qp, blocks[b], dcOnly)) return false;
            uint8_t* dst;
            ptrdiff_t stride;
            blockPlace(f, mbx, mby, b, fieldDct, dst, stride);
            if (dcOnly) mpv::idctDcAdd(blocks[b], dst, stride);
            else mpv::idctAdd(blocks[b], dst, stride);
        }
        return true;
    }

    static void motion(uint8_t* dst, ptrdiff_t ds, const uint8_t* plane, ptrdiff_t stride, int planeW, int planeH, int x, int y, int w, int h, int mvx, int mvy, bool quarter, int round) {
        const int shift = quarter ? 2 : 1, mask = quarter ? 3 : 1;
        const int ix = std::clamp(x + (mvx >> shift), -(w + 1), planeW - 1);
        const int iy = std::clamp(y + (mvy >> shift), -(h + 1), planeH - 1);
        const uint8_t* src = plane + iy * stride + ix;
        if (quarter) mpv::quarterPel(dst, ds, src, stride, w, h, mvx & mask, mvy & mask, round);
        else mpv::halfPel(dst, ds, src, stride, w, h, mvx & mask, mvy & mask, round);
    }

    int chromaVector(int v) const {
        if (!vol.quarterPel) return chromaFromLuma(v);
        const int quirk = xvid ? 0 : divxChroma;
        if (quirk == 1) return chromaFromLuma((v >> 1) | (v & 1));
        if (quirk == 2) return chromaFromLuma((v >> 1) + kDivxRound[v & 7]);
        return chromaFromLuma(v / 2);
    }

    int chromaVector4(const int16_t mv[4][2], int c) const {
        int sum = 0;
        for (int b = 0; b < 4; ++b) sum += !vol.quarterPel ? mv[b][c] : mv[b][c] / 2;
        return chromaFromSum(sum);
    }

    void predictFrame(uint8_t* const dst[3], const ptrdiff_t ds[3], const Frame& ref, int mbx, int mby, const int16_t mv[4][2], bool four, int round) const {
        const int lw = edgeW, lh = edgeH, cw = edgeW / 2, ch = edgeH / 2;
        if (four) {
            for (int b = 0; b < 4; ++b)
                motion(dst[0] + (b >> 1) * 8 * ds[0] + (b & 1) * 8, ds[0], ref.plane[0], ref.stride[0], lw, lh, mbx * 16 + (b & 1) * 8, mby * 16 + (b >> 1) * 8, 8, 8, mv[b][0], mv[b][1], vol.quarterPel, round);
        } else {
            motion(dst[0], ds[0], ref.plane[0], ref.stride[0], lw, lh, mbx * 16, mby * 16, 16, 16, mv[0][0], mv[0][1], vol.quarterPel, round);
        }
        const int cx = four ? chromaVector4(mv, 0) : chromaVector(mv[0][0]);
        const int cy = four ? chromaVector4(mv, 1) : chromaVector(mv[0][1]);
        for (int p = 1; p < 3; ++p) motion(dst[p], ds[p], ref.plane[p], ref.stride[p], cw, ch, mbx * 8, mby * 8, 8, 8, cx, cy, false, round);
    }

    void predictField(uint8_t* const dst[3], const ptrdiff_t ds[3], const Frame& ref, int mbx, int mby, int field, int select, int mvx, int mvy, int round) const {
        const int lw = edgeW, lh = edgeH / 2, cw = edgeW / 2, ch = edgeH / 4;
        if (vol.quarterPel) {
            for (int half = 0; half < 2; ++half)
                motion(dst[0] + field * ds[0] + half * 8, 2 * ds[0], ref.plane[0] + select * ref.stride[0], 2 * ref.stride[0], lw, lh, mbx * 16 + half * 8, mby * 8, 8, 8, mvx, mvy, true, round);
        } else {
            motion(dst[0] + field * ds[0], 2 * ds[0], ref.plane[0] + select * ref.stride[0], 2 * ref.stride[0], lw, lh, mbx * 16, mby * 8, 16, 8, mvx, mvy, false, round);
        }
        const int cx = chromaFromLuma(vol.quarterPel ? mvx / 2 : mvx), cy = chromaFromLuma(vol.quarterPel ? mvy >> 1 : mvy);
        for (int p = 1; p < 3; ++p)
            motion(dst[p] + field * ds[p], 2 * ds[p], ref.plane[p] + select * ref.stride[p], 2 * ref.stride[p], cw, ch, mbx * 8, mby * 4, 8, 4, cx, cy, false, round);
    }

    void mbPointers(Frame& f, int mbx, int mby, uint8_t* dst[3], ptrdiff_t ds[3]) const {
        for (int p = 0; p < 3; ++p) {
            ds[p] = f.stride[p];
            dst[p] = f.plane[p] + (mby * (p ? 8 : 16)) * ds[p] + mbx * (p ? 8 : 16);
        }
    }

    void setupGmc() {
        const int s = 2 << vol.warpAccuracy;
        int du[3] = {}, dv[3] = {};
        for (int i = 0; i < vol.warpPoints; ++i) {
            du[i] = warp[i][0];
            dv[i] = warp[i][1];
        }
        const int64_t W = vol.width, H = vol.height;
        const int64_t i0 = int64_t(s / 2) * du[0], j0 = int64_t(s / 2) * dv[0];
        const int64_t i1 = int64_t(s / 2) * (2 * W + du[1] + du[0]), j1 = int64_t(s / 2) * (dv[1] + dv[0]);
        const int64_t i2 = int64_t(s / 2) * (du[2] + du[0]), j2 = int64_t(s / 2) * (2 * H + dv[2] + dv[0]);
        int alpha = 0, beta = 0;
        while ((int64_t(1) << alpha) < W) ++alpha;
        while ((int64_t(1) << beta) < H) ++beta;
        const int64_t Wp = int64_t(1) << alpha, Hp = int64_t(1) << beta;
        const int64_t r = 16 / s;
        auto rdiv = [](int64_t a, int64_t b) { return a >= 0 ? (a + b / 2) / b : -((-a + b / 2) / b); };
        const int64_t i1v = 16 * Wp + rdiv((W - Wp) * (r * i0) + Wp * (r * i1 - 16 * W), W);
        const int64_t j1v = rdiv((W - Wp) * (r * j0) + Wp * (r * j1), W);
        const int64_t i2v = rdiv((H - Hp) * (r * i0) + Hp * (r * i2), H);
        const int64_t j2v = 16 * Hp + rdiv((H - Hp) * (r * j0) + Hp * (r * j2 - 16 * H), H);
        const int points = vol.warpPoints;
        if (points <= 1) {
            gmcA = s, gmcB = 0, gmcC = i0, gmcD = 0, gmcE = s, gmcF = j0;
            gmcShift = 0;
            gmcCa = s, gmcCb = 0, gmcCc = (i0 >> 1) | (i0 & 1), gmcCd = 0, gmcCe = s, gmcCf = (j0 >> 1) | (j0 & 1);
            gmcCShift = 0;
        } else if (points == 2) {
            const int64_t a = -r * i0 + i1v, b = r * j0 - j1v, d = -r * j0 + j1v;
            gmcA = a, gmcB = b, gmcC = i0 * Wp * r, gmcD = d, gmcE = a, gmcF = j0 * Wp * r;
            gmcShift = alpha + 4 - vol.warpAccuracy - 1;
            gmcCa = 4 * a, gmcCb = 4 * b, gmcCc = a + b + 2 * Wp * r * i0 - 16 * Wp, gmcCd = 4 * d, gmcCe = 4 * a, gmcCf = d + a + 2 * Wp * r * j0 - 16 * Wp;
            gmcCShift = gmcShift + 2;
        } else {
            const int64_t a = (-r * i0 + i1v) * Hp, b = (-r * i0 + i2v) * Wp, d = (-r * j0 + j1v) * Hp, e = (-r * j0 + j2v) * Wp;
            gmcA = a, gmcB = b, gmcC = i0 * Wp * Hp * r, gmcD = d, gmcE = e, gmcF = j0 * Wp * Hp * r;
            gmcShift = alpha + beta + 4 - vol.warpAccuracy - 1;
            gmcCa = 4 * a, gmcCb = 4 * b, gmcCc = a + b + 2 * Wp * Hp * r * i0 - 16 * Wp * Hp, gmcCd = 4 * d, gmcCe = 4 * e, gmcCf = d + e + 2 * Wp * Hp * r * j0 - 16 * Wp * Hp;
            gmcCShift = gmcShift + 2;
        }
    }

    void gmcPlane(uint8_t* dst, ptrdiff_t ds, const uint8_t* src, ptrdiff_t ss, int planeW, int planeH, int x0, int y0, int size, int64_t a, int64_t b, int64_t c, int64_t d, int64_t e, int64_t f, int shift, int s, int round) const {
        const int rho = 1 + vol.warpAccuracy;
        for (int j = 0; j < size; ++j) {
            for (int i = 0; i < size; ++i) {
                const int64_t x = x0 + i, y = y0 + j;
                int64_t fx = a * x + b * y + c, fy = d * x + e * y + f;
                if (shift > 0) {
                    fx = (fx + (int64_t(1) << (shift - 1))) >> shift;
                    fy = (fy + (int64_t(1) << (shift - 1))) >> shift;
                }
                const int64_t ix = fx >> rho, iy = fy >> rho;
                const int rx = int(fx & (s - 1)), ry = int(fy & (s - 1));
                const int xa = int(std::clamp<int64_t>(ix, 0, planeW - 1)), xb = int(std::clamp<int64_t>(ix + 1, 0, planeW - 1));
                const int ya = int(std::clamp<int64_t>(iy, 0, planeH - 1)), yb = int(std::clamp<int64_t>(iy + 1, 0, planeH - 1));
                const int p00 = src[ya * ss + xa], p01 = src[ya * ss + xb], p10 = src[yb * ss + xa], p11 = src[yb * ss + xb];
                const int v = (s - ry) * ((s - rx) * p00 + rx * p01) + ry * ((s - rx) * p10 + rx * p11);
                dst[j * ds + i] = uint8_t((v + (s * s / 2) - round) >> (2 * rho));
            }
        }
    }

    void predictGmc(uint8_t* const dst[3], const ptrdiff_t ds[3], const Frame& ref, int mbx, int mby) const {
        const int s = 2 << vol.warpAccuracy;
        gmcPlane(dst[0], ds[0], ref.plane[0], ref.stride[0], edgeW, edgeH, mbx * 16, mby * 16, 16, gmcA, gmcB, gmcC, gmcD, gmcE, gmcF, gmcShift, s, rounding);
        for (int p = 1; p < 3; ++p)
            gmcPlane(dst[p], ds[p], ref.plane[p], ref.stride[p], edgeW / 2, edgeH / 2, mbx * 8, mby * 8, 8, gmcCa, gmcCb, gmcCc, gmcCd, gmcCe, gmcCf, gmcCShift, s, rounding);
    }

    void gmcVector(int mbx, int mby, int16_t out[2]) const {
        const int s = 2 << vol.warpAccuracy;
        const int unit = vol.quarterPel ? 4 : 2;
        int64_t sum[2] = {};
        for (int j = 0; j < 16; ++j) {
            for (int i = 0; i < 16; ++i) {
                const int64_t x = mbx * 16 + i, y = mby * 16 + j;
                int64_t fx = gmcA * x + gmcB * y + gmcC, fy = gmcD * x + gmcE * y + gmcF;
                if (gmcShift > 0) {
                    fx = (fx + (int64_t(1) << (gmcShift - 1))) >> gmcShift;
                    fy = (fy + (int64_t(1) << (gmcShift - 1))) >> gmcShift;
                }
                sum[0] += fx - s * x;
                sum[1] += fy - s * y;
            }
        }
        const int high = (32 << (fcodeF - 1)) - 1, low = -32 << (fcodeF - 1);
        for (int c = 0; c < 2; ++c) {
            const int64_t v = sum[c] * unit;
            const int64_t d = 256 * int64_t(s);
            const int64_t q = v >= 0 ? (v + d / 2) / d : -((-v + d / 2) / d);
            out[c] = int16_t(std::clamp<int64_t>(q, low, high));
        }
    }

    bool readWarp(BitReader& br) {
        for (int i = 0; i < vol.warpPoints; ++i) {
            for (int c = 0; c < 2; ++c) {
                const int length = tables().warpLength.read(br);
                if (length == kBad) return false;
                int value = 0;
                if (length) {
                    value = int(br.read(length));
                    if (!(value >> (length - 1))) value -= (1 << length) - 1;
                }
                br.skip(1);
                warp[i][c] = value;
            }
        }
        return true;
    }

    bool resyncAhead(BitReader& br, int markerBits) const {
        const int64_t at = br.position();
        const int stuff = 8 - int(at & 7);
        if (br.peek(stuff) != (1u << (stuff - 1)) - 1) return false;
        BitReader probe = br;
        probe.skip(stuff);
        return probe.left() >= markerBits && probe.peek(markerBits) == 1;
    }

    int markerLength() const {
        if (type == kI) return 17;
        if (type == kB) return std::max({fcodeF, fcodeB, 2}) + 16;
        return fcodeF + 16;
    }

    bool packetHeader(BitReader& br, int& mb, int& qp) {
        const int64_t at = br.position();
        br.skip(8 - int(at & 7));
        br.skip(markerLength());
        mb = int(br.read(mbBits));
        if (mb >= mbCount) return false;
        qp = int(br.read(vol.quantBits));
        if (!qp) return false;
        if (br.bit()) {
            while (br.bit() && br.left() > 0) {}
            br.skip(1);
            br.skip(vol.timeBits);
            br.skip(1);
            br.skip(2);
            dcThreshold = kDcThreshold[br.read(3)];
            if (type == kS && vol.warpPoints && !readWarp(br)) return false;
            if (type != kI) br.skip(3);
            if (type == kB) br.skip(3);
        }
        ++slice;
        return br.left() > 0;
    }

    void conceal(Frame& f, int from, int to) {
        const Frame* ref = future >= 0 && type != kI ? &refs[future].frame : nullptr;
        for (int mb = from; mb < to; ++mb) {
            const int mbx = mb % mbw, mby = mb / mbw;
            uint8_t* dst[3];
            ptrdiff_t ds[3];
            mbPointers(f, mbx, mby, dst, ds);
            for (int p = 0; p < 3; ++p) {
                const int n = p ? 8 : 16;
                if (ref) mpv::copyBlock(dst[p], ds[p], ref->plane[p] + (mby * n) * ref->stride[p] + mbx * n, ref->stride[p], n, n);
                else
                    for (int y = 0; y < n; ++y) memset(dst[p] + y * ds[p], 128, size_t(n));
            }
            current[size_t(mb)] = MbInfo();
        }
    }

    bool decodeIP(BitReader& br, Frame& f) {
        const Tables& t = tables();
        const Frame* ref = type == kI ? nullptr : &refs[future].frame;
        int qp = quant;
        ++slice;
        int mb = 0;
        while (mb < mbCount) {
            if (vol.resync && mb > 0 && resyncAhead(br, markerLength())) {
                int at = 0;
                if (!packetHeader(br, at, qp) || at < mb) {
                    conceal(f, mb, mbCount);
                    return true;
                }
                conceal(f, mb, at);
                mb = at;
            }
            const int mbx = mb % mbw, mby = mb / mbw;
            const size_t index = size_t(mb);
            sliceOf[index] = slice;
            intraOf[index] = 0;
            MbInfo& info = current[index];
            info = MbInfo();
            uint8_t* dst[3];
            ptrdiff_t ds[3];
            mbPointers(f, mbx, mby, dst, ds);
            bool ok = true;
            if (type != kI && br.bit()) {
                qpOf[index] = uint8_t(qp);
                if (type == kS) {
                    info.kind = kGmc;
                    predictGmc(dst, ds, *ref, mbx, mby);
                    int16_t v[2];
                    gmcVector(mbx, mby, v);
                    for (auto& m : info.mv) m[0] = v[0], m[1] = v[1];
                } else {
                    info.kind = kSkip;
                    for (int p = 0; p < 3; ++p) {
                        const int n = p ? 8 : 16;
                        mpv::copyBlock(dst[p], ds[p], ref->plane[p] + (mby * n) * ref->stride[p] + mbx * n, ref->stride[p], n, n);
                    }
                }
                storeMv(mbx, mby, info.mv);
                ++mb;
                continue;
            }
            int mcbpc;
            do {
                mcbpc = (type == kI ? t.intraMcbpc : t.interMcbpc).read(br);
            } while (mcbpc == 255 && br.left() > 0);
            if (mcbpc == kBad || mcbpc == 255) ok = false;
            const int mbType = mcbpc >> 2;
            const bool intra = mbType >= 3;
            bool mcsel = false;
            if (ok && type == kS && mbType <= 1) mcsel = br.bit();
            const bool acPred = ok && intra && br.bit();
            int cbpy = ok ? t.cbpy.read(br) : kBad;
            if (cbpy == kBad) ok = false;
            if (!ok) {
                conceal(f, mb, mbCount);
                return true;
            }
            if (!intra) cbpy = 15 - cbpy;
            const int cbp = cbpy << 2 | (mcbpc & 3);
            const int before = qp;
            if (mbType == 1 || mbType == 4) qp = std::clamp(qp + kDquant[br.read(2)], 1, (1 << vol.quantBits) - 1);
            qpOf[index] = uint8_t(qp);
            bool fieldDct = false, fieldPred = false;
            int select = 0;
            if (vol.interlaced) {
                if (intra || cbp) fieldDct = br.bit();
                if (!intra && !mcsel && mbType != 2) {
                    fieldPred = br.bit();
                    if (fieldPred) select = int(br.read(2));
                }
            }
            if (intra) {
                intraOf[index] = 1;
                info.kind = kIntra;
                storeMv(mbx, mby, info.mv);
                if (!intraMb(br, f, mbx, mby, cbp, acPred, qp, before < dcThreshold, fieldDct)) {
                    conceal(f, mb + 1, mbCount);
                    return true;
                }
                ++mb;
                continue;
            }
            const int round = rounding;
            if (mcsel) {
                info.kind = kGmc;
                predictGmc(dst, ds, *ref, mbx, mby);
                int16_t v[2];
                gmcVector(mbx, mby, v);
                for (auto& m : info.mv) m[0] = v[0], m[1] = v[1];
                storeMv(mbx, mby, info.mv);
            } else if (fieldPred) {
                info.kind = kInter;
                info.field = 1;
                info.select = uint8_t(select);
                int p[2];
                predictMv(mbx, mby, 0, p);
                for (int fld = 0; fld < 2; ++fld) {
                    info.fmv[fld][0] = int16_t(readMv(br, fcodeF, p[0], ok));
                    info.fmv[fld][1] = int16_t(readMv(br, fcodeF, p[1] / 2, ok));
                }
                const int ax = info.fmv[0][0] + info.fmv[1][0];
                const int ay = info.fmv[0][1] + info.fmv[1][1];
                const int sx = (ax >> 1) | (ax & 1), sy = ay;
                for (auto& m : info.mv) m[0] = int16_t(sx), m[1] = int16_t(sy);
                storeMv(mbx, mby, info.mv);
                for (int fld = 0; fld < 2; ++fld) predictField(dst, ds, *ref, mbx, mby, fld, (select >> (1 - fld)) & 1, info.fmv[fld][0], info.fmv[fld][1], round);
            } else {
                info.kind = kInter;
                const bool four = mbType == 2;
                info.four = four;
                for (int b = 0; b < (four ? 4 : 1); ++b) {
                    int p[2];
                    predictMv(mbx, mby, b, p);
                    info.mv[b][0] = int16_t(readMv(br, fcodeF, p[0], ok));
                    info.mv[b][1] = int16_t(readMv(br, fcodeF, p[1], ok));
                    if (!four)
                        for (int k = 1; k < 4; ++k) info.mv[k][0] = info.mv[0][0], info.mv[k][1] = info.mv[0][1];
                    storeMv(mbx, mby, info.mv);
                }
                predictFrame(dst, ds, *ref, mbx, mby, info.mv, four, round);
            }
            if (!ok || !residual(br, f, mbx, mby, cbp, qp, fieldDct)) {
                conceal(f, mb + 1, mbCount);
                return true;
            }
            ++mb;
        }
        return true;
    }

    void directVectors(const MbInfo& col, int dx, int dy, int16_t fwd[4][2], int16_t bwd[4][2]) const {
        for (int b = 0; b < 4; ++b) {
            const int cv[2] = {col.kind == kIntra ? 0 : col.mv[b][0], col.kind == kIntra ? 0 : col.mv[b][1]};
            const int d[2] = {dx, dy};
            for (int c = 0; c < 2; ++c) {
                fwd[b][c] = int16_t(cv[c] * trb / trd + d[c]);
                bwd[b][c] = int16_t(d[c] ? fwd[b][c] - cv[c] : cv[c] * (trb - trd) / trd);
            }
        }
    }

    bool decodeB(BitReader& br, Frame& f) {
        const Tables& t = tables();
        const Ref& back = refs[past];
        const Ref& fore = refs[future];
        int qp = quant;
        ++slice;
        int pf[2][2] = {}, pb[2][2] = {};
        int mb = 0;
        uint8_t* tmp[3] = {scratch, scratch + 256, scratch + 320};
        const ptrdiff_t ts[3] = {16, 8, 8};
        while (mb < mbCount) {
            const int mbx = mb % mbw, mby = mb / mbw;
            const MbInfo& col = fore.info[size_t(mb)];
            uint8_t* dst[3];
            ptrdiff_t ds[3];
            mbPointers(f, mbx, mby, dst, ds);
            sliceOf[size_t(mb)] = slice;
            if (mbx == 0) {
                memset(pf, 0, sizeof pf);
                memset(pb, 0, sizeof pb);
            }
            if (col.kind == kSkip) {
                int16_t zero[4][2] = {};
                predictFrame(dst, ds, back.frame, mbx, mby, zero, false, 0);
                ++mb;
                continue;
            }
            while (vol.resync && mb > 0 && resyncAhead(br, markerLength())) {
                int at = 0;
                bool fits = packetHeader(br, at, qp) && at <= mb;
                for (int k = at; fits && k < mb; ++k) fits = fore.info[size_t(k)].kind == kSkip;
                if (!fits) {
                    conceal(f, mb, mbCount);
                    return true;
                }
                memset(pf, 0, sizeof pf);
                memset(pb, 0, sizeof pb);
            }
            int mbType = 0, cbp = 0;
            bool ok = true;
            const bool plain = br.bit();
            if (!plain) {
                const bool withCbp = !br.bit();
                mbType = t.bType.read(br);
                if (mbType == kBad) ok = false;
                if (ok && withCbp) cbp = int(br.read(6));
                if (ok && mbType != 0 && cbp) {
                    if (br.bit()) qp = std::clamp(qp + (br.bit() ? 2 : -2), 1, (1 << vol.quantBits) - 1);
                }
            }
            if (!ok) {
                conceal(f, mb, mbCount);
                return true;
            }
            bool fieldDct = false, fieldPred = false;
            int select = 0;
            if (vol.interlaced) {
                if (cbp) fieldDct = br.bit();
                if (mbType != 0) {
                    fieldPred = br.bit();
                    if (fieldPred) {
                        if (mbType != 2) select |= int(br.read(2));
                        if (mbType != 3) select |= int(br.read(2)) << 2;
                    }
                }
            }
            if (mbType == 0) {
                const int dx = plain ? 0 : readMv(br, 1, 0, ok), dy = plain ? 0 : readMv(br, 1, 0, ok);
                if (col.field) {
                    for (int fld = 0; fld < 2; ++fld) {
                        const int sel = (col.select >> (1 - fld)) & 1;
                        const int bias = (fld == sel) ? 0 : (fld == 0) == topFirst ? -1 : 1;
                        const int trdf = 2 * trd + bias;
                        const int trbf = 2 * trb + bias;
                        const int cv[2] = {col.fmv[fld][0], col.fmv[fld][1]};
                        int fw[2], bw[2];
                        const int d[2] = {dx, dy};
                        for (int c = 0; c < 2; ++c) {
                            fw[c] = trdf ? cv[c] * trbf / trdf + d[c] : d[c];
                            bw[c] = d[c] ? fw[c] - cv[c] : trdf ? cv[c] * (trbf - trdf) / trdf : 0;
                        }
                        predictField(dst, ds, back.frame, mbx, mby, fld, sel, fw[0], fw[1], 0);
                        predictField(tmp, ts, fore.frame, mbx, mby, fld, fld, bw[0], bw[1], 0);
                    }
                } else {
                    int16_t fwd[4][2], bwd[4][2];
                    directVectors(col, dx, dy, fwd, bwd);
                    const bool four = vol.quarterPel || col.four;
                    predictFrame(dst, ds, back.frame, mbx, mby, fwd, four, 0);
                    predictFrame(tmp, ts, fore.frame, mbx, mby, bwd, four, 0);
                }
                for (int p = 0; p < 3; ++p) mpv::average(dst[p], ds[p], tmp[p], ts[p], p ? 8 : 16, p ? 8 : 16);
            } else {
                const bool forward = mbType == 1 || mbType == 3, backward = mbType == 1 || mbType == 2;
                uint8_t* const* fdst = dst;
                const ptrdiff_t* fds = ds;
                uint8_t* const* bdst = forward ? tmp : dst;
                const ptrdiff_t* bds = forward ? ts : ds;
                if (fieldPred) {
                    for (int dir = 0; dir < 2; ++dir) {
                        if (dir == 0 ? !forward : !backward) continue;
                        int (&pred)[2][2] = dir == 0 ? pf : pb;
                        const int fcode = dir == 0 ? fcodeF : fcodeB;
                        int v[2][2];
                        for (int fld = 0; fld < 2; ++fld) {
                            v[fld][0] = readMv(br, fcode, pred[fld][0], ok);
                            v[fld][1] = readMv(br, fcode, pred[fld][1] / 2, ok);
                        }
                        for (int fld = 0; fld < 2; ++fld) {
                            pred[fld][0] = v[fld][0];
                            pred[fld][1] = v[fld][1] * 2;
                            const int sel = (select >> ((dir == 0 ? 1 : 3) - fld)) & 1;
                            predictField(dir == 0 ? fdst : bdst, dir == 0 ? fds : bds, dir == 0 ? back.frame : fore.frame, mbx, mby, fld, sel, v[fld][0], v[fld][1], 0);
                        }
                    }
                } else {
                    for (int dir = 0; dir < 2; ++dir) {
                        if (dir == 0 ? !forward : !backward) continue;
                        int (&pred)[2][2] = dir == 0 ? pf : pb;
                        const int fcode = dir == 0 ? fcodeF : fcodeB;
                        int16_t v[4][2];
                        v[0][0] = int16_t(readMv(br, fcode, pred[0][0], ok));
                        v[0][1] = int16_t(readMv(br, fcode, pred[0][1], ok));
                        for (int k = 1; k < 4; ++k) v[k][0] = v[0][0], v[k][1] = v[0][1];
                        pred[0][0] = pred[1][0] = v[0][0];
                        pred[0][1] = pred[1][1] = v[0][1];
                        predictFrame(dir == 0 ? fdst : bdst, dir == 0 ? fds : bds, dir == 0 ? back.frame : fore.frame, mbx, mby, v, false, 0);
                    }
                }
                if (forward && backward)
                    for (int p = 0; p < 3; ++p) mpv::average(dst[p], ds[p], tmp[p], ts[p], p ? 8 : 16, p ? 8 : 16);
            }
            if (!ok || !residual(br, f, mbx, mby, cbp, qp, fieldDct)) {
                conceal(f, mb + 1, mbCount);
                return true;
            }
            ++mb;
        }
        return true;
    }

    void emit(const Frame& f, int64_t stamp, const PictureSink& sink) const {
        Picture p;
        p.stamp = stamp;
        p.width = vol.width;
        p.height = vol.height;
        p.chromaWidth = (vol.width + 1) / 2;
        p.chromaHeight = (vol.height + 1) / 2;
        for (int i = 0; i < 3; ++i) {
            p.plane[i] = f.plane[i];
            p.stride[i] = size_t(f.stride[i]);
        }
        sink(p);
    }

    int freeRef() const {
        for (int i = 0; i < 3; ++i)
            if (i != past && i != future) return i;
        return 0;
    }

    bool decodeVop(BitReader& br, int64_t stamp, const PictureSink* sink) {
        if (!vol.valid || vol.unsupported) return false;
        type = int(br.read(2));
        int64_t seconds = 0;
        while (br.bit() && br.left() > 0) ++seconds;
        br.skip(1);
        const int64_t increment = br.read(vol.timeBits);
        br.skip(1);
        if (type == kB) {
            time = (lastTimeBase + seconds) * vol.resolution + increment;
        } else {
            lastTimeBase = timeBase;
            timeBase += seconds;
            time = timeBase * vol.resolution + increment;
        }
        if (!br.bit()) {
            if (sink && future >= 0) emit(refs[future].frame, stamp, *sink);
            return true;
        }
        if (type == kS && vol.sprite != 2) return false;
        rounding = (type == kP || type == kS) ? int(br.read(1)) : 0;
        dcThreshold = kDcThreshold[br.read(3)];
        if (vol.interlaced) {
            topFirst = br.bit();
            altScan = br.bit();
        } else {
            topFirst = true;
            altScan = false;
        }
        if (type == kS && vol.warpPoints && !readWarp(br)) return false;
        quant = int(br.read(vol.quantBits));
        if (!quant) return false;
        fcodeF = type != kI ? int(br.read(3)) : 1;
        fcodeB = type == kB ? int(br.read(3)) : 1;
        if (!fcodeF || !fcodeB || br.left() < 0) return false;
        if (type == kB) {
            if (past < 0 || future < 0) return true;
            trb = int(time - refs[past].time);
            trd = int(refs[future].time - refs[past].time);
            if (trd <= 0 || trb < 0 || trb > trd) {
                trd = 2;
                trb = 1;
            }
            if (!decodeB(br, bFrame)) return false;
            if (sink) emit(bFrame, stamp, *sink);
            return true;
        }
        if (type != kI && future < 0) {
            const int made = freeRef();
            Frame& g = refs[made].frame;
            memset(g.memory.data(), 128, g.memory.size());
            refs[made].info.assign(size_t(mbCount), MbInfo());
            refs[made].valid = true;
            refs[made].time = time;
            future = made;
        }
        if (type == kS) setupGmc();
        const int target = freeRef();
        Ref& out = refs[target];
        if (!decodeIP(br, out.frame)) return false;
        out.frame.extend(edgeW, edgeH, edgeW / 2, edgeH / 2);
        out.info.swap(current);
        out.time = time;
        out.valid = true;
        past = future;
        future = target;
        if (sink) emit(out.frame, stamp, *sink);
        return true;
    }

    bool feed(const uint8_t* data, size_t size, int64_t stamp, const PictureSink* sink) {
        bool ok = true;
        size_t at = 0;
        auto next = [&](size_t from) {
            for (size_t i = from; i + 3 <= size; ++i)
                if (data[i] == 0 && data[i + 1] == 0 && data[i + 2] == 1) return i;
            return size;
        };
        at = next(0);
        while (at + 4 <= size) {
            const uint8_t code = data[at + 3];
            const size_t body = at + 4;
            size_t end = next(body);
            BitReader br(data + body, size - body);
            if (code >= 0x20 && code <= 0x2F) {
                if (!parseVol(br)) ok = false;
            } else if (code == 0xB2) {
                parseUserData(data + body, end - body);
            } else if (code == 0xB3) {
                const int hours = int(br.read(5)), minutes = int(br.read(6));
                br.skip(1);
                const int secs = int(br.read(6));
                timeBase = int64_t(hours) * 3600 + minutes * 60 + secs;
            } else if (code == 0xB6) {
                if (!decodeVop(br, stamp, sink)) ok = false;
            }
            at = end;
        }
        return ok;
    }

    bool decode(const uint8_t* data, size_t size, int64_t stamp, const PictureSink& sink) override {
        if (!vol.valid && !headers.empty()) {
            feed(headers.data(), headers.size(), 0, nullptr);
            if (!vol.valid) return false;
        }
        return feed(data, size, stamp, &sink);
    }
};

}

std::unique_ptr<SoftDecoder> openMpeg4Video(const std::vector<uint8_t>& esds, int width, int height) {
    if (width <= 0 || height <= 0 || width > 8192 || height > 8192) return nullptr;
    tables();
    std::unique_ptr<Mpeg4Decoder> decoder(new Mpeg4Decoder);
    ElementaryStream stream;
    if (parseElementaryStream(View{esds.data(), esds.size()}, stream) && stream.specific.p) decoder->headers.assign(stream.specific.p, stream.specific.p + stream.specific.n);
    if (!decoder->headers.empty()) decoder->feed(decoder->headers.data(), decoder->headers.size(), 0, nullptr);
    return decoder;
}

}
