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

struct Code {
    const char* bits;
    int value;
};

const Code kAddress[35] = {{"1", 1}, {"011", 2}, {"010", 3}, {"0011", 4}, {"0010", 5}, {"00011", 6}, {"00010", 7}, {"0000111", 8}, {"0000110", 9}, {"00001011", 10}, {"00001010", 11}, {"00001001", 12}, {"00001000", 13}, {"00000111", 14}, {"00000110", 15}, {"0000010111", 16}, {"0000010110", 17}, {"0000010101", 18}, {"0000010100", 19}, {"0000010011", 20}, {"0000010010", 21}, {"00000100011", 22}, {"00000100010", 23}, {"00000100001", 24}, {"00000100000", 25}, {"00000011111", 26}, {"00000011110", 27}, {"00000011101", 28}, {"00000011100", 29}, {"00000011011", 30}, {"00000011010", 31}, {"00000011001", 32}, {"00000011000", 33}, {"00000001111", 34}, {"00000001000", 35}};

enum : int { kQuant = 1, kForward = 2, kBackward = 4, kPattern = 8, kIntra = 16 };

const Code kTypeI[2] = {{"1", kIntra}, {"01", kIntra | kQuant}};
const Code kTypeP[7] = {{"1", kForward | kPattern}, {"01", kPattern}, {"001", kForward}, {"00011", kIntra}, {"00010", kForward | kPattern | kQuant}, {"00001", kPattern | kQuant}, {"000001", kIntra | kQuant}};
const Code kTypeB[11] = {{"10", kForward | kBackward}, {"11", kForward | kBackward | kPattern}, {"010", kBackward}, {"011", kBackward | kPattern}, {"0010", kForward}, {"0011", kForward | kPattern}, {"00011", kIntra}, {"00010", kForward | kBackward | kPattern | kQuant}, {"000011", kForward | kPattern | kQuant}, {"000010", kBackward | kPattern | kQuant}, {"000001", kIntra | kQuant}};

const Code kPatterns[64] = {{"111", 60}, {"1101", 4}, {"1100", 8}, {"1011", 16}, {"1010", 32}, {"10011", 12}, {"10010", 48}, {"10001", 20}, {"10000", 40}, {"01111", 28}, {"01110", 44}, {"01101", 52}, {"01100", 56}, {"01011", 1}, {"01010", 61}, {"01001", 2}, {"01000", 62}, {"001111", 24}, {"001110", 36}, {"001101", 3}, {"001100", 63}, {"0010111", 5}, {"0010110", 9}, {"0010101", 17}, {"0010100", 33}, {"0010011", 6}, {"0010010", 10}, {"0010001", 18}, {"0010000", 34}, {"00011111", 7}, {"00011110", 11}, {"00011101", 19}, {"00011100", 35}, {"00011011", 13}, {"00011010", 49}, {"00011001", 21}, {"00011000", 41}, {"00010111", 14}, {"00010110", 50}, {"00010101", 22}, {"00010100", 42}, {"00010011", 15}, {"00010010", 51}, {"00010001", 23}, {"00010000", 43}, {"00001111", 25}, {"00001110", 37}, {"00001101", 26}, {"00001100", 38}, {"00001011", 29}, {"00001010", 45}, {"00001001", 53}, {"00001000", 57}, {"00000111", 30}, {"00000110", 46}, {"00000101", 54}, {"00000100", 58}, {"000000111", 31}, {"000000110", 47}, {"000000101", 55}, {"000000100", 59}, {"000000011", 27}, {"000000010", 39}, {"000000001", 0}};

const Code kMotion[17] = {{"1", 0}, {"01", 1}, {"001", 2}, {"0001", 3}, {"000011", 4}, {"0000101", 5}, {"0000100", 6}, {"0000011", 7}, {"000001011", 8}, {"000001010", 9}, {"000001001", 10}, {"0000010001", 11}, {"0000010000", 12}, {"0000001111", 13}, {"0000001110", 14}, {"0000001101", 15}, {"0000001100", 16}};

const Code kLumaDc[12] = {{"100", 0}, {"00", 1}, {"01", 2}, {"101", 3}, {"110", 4}, {"1110", 5}, {"11110", 6}, {"111110", 7}, {"1111110", 8}, {"11111110", 9}, {"111111110", 10}, {"111111111", 11}};
const Code kChromaDc[12] = {{"00", 0}, {"01", 1}, {"10", 2}, {"110", 3}, {"1110", 4}, {"11110", 5}, {"111110", 6}, {"1111110", 7}, {"11111110", 8}, {"111111110", 9}, {"1111111110", 10}, {"1111111111", 11}};

struct Coef {
    const char* bits;
    int run, level;
};

const Coef kTableZero[] = {{"011", 1, 1}, {"0100", 0, 2}, {"0101", 2, 1}, {"00101", 0, 3}, {"00111", 3, 1}, {"00110", 4, 1}, {"000110", 1, 2}, {"000111", 5, 1}, {"000101", 6, 1}, {"000100", 7, 1}, {"0000110", 0, 4}, {"0000100", 2, 2}, {"0000111", 8, 1}, {"0000101", 9, 1}, {"00100110", 0, 5}, {"00100001", 0, 6}, {"00100101", 1, 3}, {"00100100", 3, 2}, {"00100111", 10, 1}, {"00100011", 11, 1}, {"00100010", 12, 1}, {"00100000", 13, 1}, {"0000001010", 0, 7}, {"0000001100", 1, 4}, {"0000001011", 2, 3}, {"0000001111", 4, 2}, {"0000001001", 5, 2}, {"0000001110", 14, 1}, {"0000001101", 15, 1}, {"0000001000", 16, 1}, {"000000011101", 0, 8}, {"000000011000", 0, 9}, {"000000010011", 0, 10}, {"000000010000", 0, 11}, {"000000011011", 1, 5}, {"000000010100", 2, 4}, {"000000011100", 3, 3}, {"000000010010", 4, 3}, {"000000011110", 6, 2}, {"000000010101", 7, 2}, {"000000010001", 8, 2}, {"000000011111", 17, 1}, {"000000011010", 18, 1}, {"000000011001", 19, 1}, {"000000010111", 20, 1}, {"000000010110", 21, 1}, {"0000000011010", 0, 12}, {"0000000011001", 0, 13}, {"0000000011000", 0, 14}, {"0000000010111", 0, 15}, {"0000000010110", 1, 6}, {"0000000010101", 1, 7}, {"0000000010100", 2, 5}, {"0000000010011", 3, 4}, {"0000000010010", 5, 3}, {"0000000010001", 9, 2}, {"0000000010000", 10, 2}, {"0000000011111", 22, 1}, {"0000000011110", 23, 1}, {"0000000011101", 24, 1}, {"0000000011100", 25, 1}, {"0000000011011", 26, 1}, {"00000000011111", 0, 16}, {"00000000011110", 0, 17}, {"00000000011101", 0, 18}, {"00000000011100", 0, 19}, {"00000000011011", 0, 20}, {"00000000011010", 0, 21}, {"00000000011001", 0, 22}, {"00000000011000", 0, 23}, {"00000000010111", 0, 24}, {"00000000010110", 0, 25}, {"00000000010101", 0, 26}, {"00000000010100", 0, 27}, {"00000000010011", 0, 28}, {"00000000010010", 0, 29}, {"00000000010001", 0, 30}, {"00000000010000", 0, 31}, {"000000000011000", 0, 32}, {"000000000010111", 0, 33}, {"000000000010110", 0, 34}, {"000000000010101", 0, 35}, {"000000000010100", 0, 36}, {"000000000010011", 0, 37}, {"000000000010010", 0, 38}, {"000000000010001", 0, 39}, {"000000000010000", 0, 40}, {"000000000011111", 1, 8}, {"000000000011110", 1, 9}, {"000000000011101", 1, 10}, {"000000000011100", 1, 11}, {"000000000011011", 1, 12}, {"000000000011010", 1, 13}, {"000000000011001", 1, 14}, {"0000000000010011", 1, 15}, {"0000000000010010", 1, 16}, {"0000000000010001", 1, 17}, {"0000000000010000", 1, 18}, {"0000000000010100", 6, 3}, {"0000000000011010", 11, 2}, {"0000000000011001", 12, 2}, {"0000000000011000", 13, 2}, {"0000000000010111", 14, 2}, {"0000000000010110", 15, 2}, {"0000000000010101", 16, 2}, {"0000000000011111", 27, 1}, {"0000000000011110", 28, 1}, {"0000000000011101", 29, 1}, {"0000000000011100", 30, 1}, {"0000000000011011", 31, 1}};

const Coef kTableOneShort[] = {{"10", 0, 1}, {"010", 1, 1}, {"110", 0, 2}, {"00101", 2, 1}, {"0111", 0, 3}, {"00111", 3, 1}, {"000110", 4, 1}, {"00110", 1, 2}, {"000111", 5, 1}, {"0000110", 6, 1}, {"0000100", 7, 1}, {"11100", 0, 4}, {"0000111", 2, 2}, {"0000101", 8, 1}, {"1111000", 9, 1}, {"11101", 0, 5}, {"000101", 0, 6}, {"1111001", 1, 3}, {"00100110", 3, 2}, {"1111010", 10, 1}, {"00100001", 11, 1}, {"00100101", 12, 1}, {"00100100", 13, 1}, {"000100", 0, 7}, {"00100111", 1, 4}, {"11111100", 2, 3}, {"11111101", 4, 2}, {"000000100", 5, 2}, {"000000101", 14, 1}, {"000000111", 15, 1}, {"0000001101", 16, 1}, {"1111011", 0, 8}, {"1111100", 0, 9}, {"00100011", 0, 10}, {"00100010", 0, 11}, {"00100000", 1, 5}, {"0000001100", 2, 4}, {"11111010", 0, 12}, {"11111011", 0, 13}, {"11111110", 0, 14}, {"11111111", 0, 15}, {"000000011100", 3, 3}, {"000000010010", 4, 3}, {"000000011110", 6, 2}, {"000000010101", 7, 2}, {"000000010001", 8, 2}, {"000000011111", 17, 1}, {"000000011010", 18, 1}};

const uint8_t kZigzag[64] = {0, 1, 8, 16, 9, 2, 3, 10, 17, 24, 32, 25, 18, 11, 4, 5, 12, 19, 26, 33, 40, 48, 41, 34, 27, 20, 13, 6, 7, 14, 21, 28, 35, 42, 49, 56, 57, 50, 43, 36, 29, 22, 15, 23, 30, 37, 44, 51, 58, 59, 52, 45, 38, 31, 39, 46, 53, 60, 61, 54, 47, 55, 62, 63};
const uint8_t kAlternate[64] = {0, 8, 16, 24, 1, 9, 2, 10, 17, 25, 32, 40, 48, 56, 57, 49, 41, 33, 26, 18, 3, 11, 4, 12, 19, 27, 34, 42, 50, 58, 35, 43, 51, 59, 20, 28, 5, 13, 6, 14, 21, 29, 36, 44, 52, 60, 37, 45, 53, 61, 22, 30, 7, 15, 23, 31, 38, 46, 54, 62, 39, 47, 55, 63};
const uint8_t kDefaultIntra[64] = {8, 16, 19, 22, 26, 27, 29, 34, 16, 16, 22, 24, 27, 29, 34, 37, 19, 22, 26, 27, 29, 34, 34, 38, 22, 22, 26, 27, 29, 34, 37, 40, 22, 26, 27, 29, 32, 35, 40, 48, 26, 27, 29, 32, 35, 40, 48, 58, 26, 27, 29, 34, 38, 46, 56, 69, 27, 29, 35, 38, 46, 56, 69, 83};
const uint8_t kNonLinear[32] = {0, 1, 2, 3, 4, 5, 6, 7, 8, 10, 12, 14, 16, 18, 20, 22, 24, 28, 32, 36, 40, 44, 48, 52, 56, 64, 72, 80, 88, 96, 104, 112};

constexpr int kEnd = 1 << 14;
constexpr int kEscape = 1 << 15;

Vlc build(const Code* codes, int count) {
    std::vector<const char*> bits(static_cast<size_t>(count));
    std::vector<int> values(static_cast<size_t>(count));
    for (int i = 0; i < count; ++i) bits[size_t(i)] = codes[i].bits, values[size_t(i)] = codes[i].value;
    Vlc v;
    v.build(bits.data(), values.data(), count);
    return v;
}

Vlc buildCoefficients(bool one) {
    std::vector<const char*> bits;
    std::vector<int> values;
    auto add = [&](const char* code, int value) {
        bits.push_back(code);
        values.push_back(value);
    };
    add(one ? "0110" : "10", kEnd);
    add("000001", kEscape);
    if (!one) add("11", 1);
    for (const Coef& c : kTableZero) {
        bool replaced = false;
        if (one)
            for (const Coef& s : kTableOneShort) replaced = replaced || (s.run == c.run && s.level == c.level);
        if (!replaced) add(c.bits, c.run << 8 | c.level);
    }
    if (one)
        for (const Coef& s : kTableOneShort) add(s.bits, s.run << 8 | s.level);
    Vlc v;
    v.build(bits.data(), values.data(), int(bits.size()));
    return v;
}

struct Tables {
    Vlc address = build(kAddress, 35);
    Vlc typeI = build(kTypeI, 2);
    Vlc typeP = build(kTypeP, 7);
    Vlc typeB = build(kTypeB, 11);
    Vlc pattern = build(kPatterns, 64);
    Vlc motion = build(kMotion, 17);
    Vlc lumaDc = build(kLumaDc, 12);
    Vlc chromaDc = build(kChromaDc, 12);
    Vlc zero = buildCoefficients(false);
    Vlc one = buildCoefficients(true);
};

const Tables& tables() {
    static const Tables made;
    return made;
}

struct Sequence {
    bool valid = false;
    bool mpeg2 = false;
    int width = 0;
    int height = 0;
    int chroma = 1;
    bool progressive = true;
    uint8_t intra[64] = {}, inter[64] = {}, chromaIntra[64] = {}, chromaInter[64] = {};
    Color color;
};

struct Motion {
    int flags = 0;
    int type = 2;
    int vector[2][2][2] = {};
    int select[2][2] = {};
    int dual[2] = {};
};

struct MpegDecoder : SoftDecoder {
    Sequence seq;
    int mbw = 0, mbh = 0;
    Frame frames[3];
    int past = -1, future = -1;
    Frame bFrame;
    bool closedGop = false;

    int type = 1, structure = 3, dcPrecision = 0;
    int fcode[2][2] = {{1, 1}, {1, 1}};
    bool fullPel[2] = {};
    bool topFirst = true, framePredFrameDct = true, concealment = false, nonLinear = false, intraVlc = false, alternate = false;
    bool secondField = false;
    int pendingTarget = -1;
    int64_t pendingStamp = 0;
    bool pendingB = false;
    int target = -1;

    int pmv[2][2][2] = {};
    int dcPred[3] = {};
    int qscale = 1;
    Motion last;
    alignas(16) int16_t block[64] = {};
    alignas(16) uint8_t scratch[16 * 16 * 3 * 2];

    const char* name() const override { return "ffamp-mpeg2"; }

    void reset() override {
        past = future = -1;
        pendingTarget = -1;
        secondField = false;
    }

    int chromaW() const { return seq.chroma == 3 ? 16 : 8; }
    int chromaH() const { return seq.chroma == 1 ? 8 : 16; }

    void layout() {
        mbw = (seq.width + 15) / 16;
        mbh = seq.progressive ? (seq.height + 15) / 16 : 2 * ((seq.height + 31) / 32);
        const int cw = mbw * chromaW(), ch = mbh * chromaH();
        for (Frame& f : frames) f.shape(mbw * 16, mbh * 16, cw, ch);
        bFrame.shape(mbw * 16, mbh * 16, cw, ch);
        past = future = -1;
        pendingTarget = -1;
        secondField = false;
    }

    static void loadMatrix(BitReader& br, uint8_t* matrix) {
        for (int i = 0; i < 64; ++i) matrix[kZigzag[i]] = uint8_t(std::max<uint32_t>(1, br.read(8)));
    }

    bool parseSequence(BitReader& br) {
        Sequence s = seq;
        s.width = int(br.read(12));
        s.height = int(br.read(12));
        br.skip(4);
        br.skip(4);
        br.skip(18);
        br.skip(1);
        br.skip(10);
        br.skip(1);
        if (br.bit()) loadMatrix(br, s.intra);
        else memcpy(s.intra, kDefaultIntra, 64);
        if (br.bit()) loadMatrix(br, s.inter);
        else memset(s.inter, 16, 64);
        memcpy(s.chromaIntra, s.intra, 64);
        memcpy(s.chromaInter, s.inter, 64);
        if (br.left() < 0 || s.width <= 0 || s.height <= 0 || s.width > 8192 || s.height > 8192) return false;
        s.mpeg2 = false;
        s.chroma = 1;
        s.progressive = true;
        s.valid = true;
        pendingSequence = s;
        return true;
    }

    Sequence pendingSequence;

    void parseExtension(BitReader& br) {
        const int id = int(br.read(4));
        if (id == 1) {
            Sequence& s = pendingSequence;
            br.skip(8);
            s.progressive = br.bit();
            s.chroma = int(br.read(2));
            if (s.chroma == 0) s.chroma = 1;
            s.width |= int(br.read(2)) << 12;
            s.height |= int(br.read(2)) << 12;
            s.mpeg2 = true;
            if (s.width > 8192 || s.height > 8192) s.valid = false;
        } else if (id == 2) {
            Sequence& s = pendingSequence;
            br.skip(3);
            if (br.bit()) {
                const int primaries = int(br.read(8)), transfer = int(br.read(8)), matrix = int(br.read(8));
                auto told = [](int v) { return v != 0 && v != 2; };
                if (told(primaries) || told(transfer) || told(matrix)) {
                    s.color.known = true;
                    s.color.primaries = primaries;
                    s.color.transfer = transfer;
                    s.color.matrix = matrix;
                }
            }
        } else if (id == 3) {
            Sequence& s = seq.valid ? seq : pendingSequence;
            if (br.bit()) {
                loadMatrix(br, s.intra);
                memcpy(s.chromaIntra, s.intra, 64);
            }
            if (br.bit()) {
                loadMatrix(br, s.inter);
                memcpy(s.chromaInter, s.inter, 64);
            }
            if (br.bit()) loadMatrix(br, s.chromaIntra);
            if (br.bit()) loadMatrix(br, s.chromaInter);
            if (&s == &seq) pendingSequence = seq;
        } else if (id == 8) {
            fcode[0][0] = int(br.read(4));
            fcode[0][1] = int(br.read(4));
            fcode[1][0] = int(br.read(4));
            fcode[1][1] = int(br.read(4));
            dcPrecision = int(br.read(2));
            structure = int(br.read(2));
            topFirst = br.bit();
            framePredFrameDct = br.bit();
            concealment = br.bit();
            nonLinear = br.bit();
            intraVlc = br.bit();
            alternate = br.bit();
            if (!structure) structure = 3;
        }
    }

    void commitSequence() {
        if (!pendingSequence.valid) return;
        const bool changed = !seq.valid || pendingSequence.width != seq.width || pendingSequence.height != seq.height || pendingSequence.chroma != seq.chroma || pendingSequence.progressive != seq.progressive;
        seq = pendingSequence;
        if (changed) layout();
    }

    int readMotion(BitReader& br, int f, int predicted, bool& ok) {
        const int code = tables().motion.read(br);
        if (code == kBad) {
            ok = false;
            return 0;
        }
        const int r = f - 1;
        int delta = code;
        if (code) {
            const bool negative = br.bit();
            delta = r ? ((code - 1) << r) + int(br.read(r)) + 1 : code;
            if (negative) delta = -delta;
        }
        const int low = -16 << r, high = (16 << r) - 1, range = 32 << r;
        int v = predicted + delta;
        if (v < low) v += range;
        else if (v > high) v -= range;
        return v;
    }

    int readDual(BitReader& br) {
        if (!br.bit()) return 0;
        return br.bit() ? -1 : 1;
    }

    bool readVectors(BitReader& br, int s, Motion& m, bool& ok) {
        const bool frame = structure == 3;
        const int count = frame ? (m.type == 1 ? 2 : 1) : (m.type == 2 ? 2 : 1);
        const bool fieldFormat = frame ? m.type != 2 : true;
        const bool dual = m.type == 3;
        const int fx = seq.mpeg2 ? fcode[s][0] : fcode[s][0], fy = seq.mpeg2 ? fcode[s][1] : fcode[s][0];
        for (int r = 0; r < count; ++r) {
            if (fieldFormat && !dual) m.select[r][s] = int(br.read(1));
            const int halfV = frame && fieldFormat;
            const int x = readMotion(br, fx, pmv[r][s][0], ok);
            if (dual) m.dual[0] = readDual(br);
            const int y = readMotion(br, fy, halfV ? pmv[r][s][1] >> 1 : pmv[r][s][1], ok);
            if (dual) m.dual[1] = readDual(br);
            m.vector[r][s][0] = x;
            m.vector[r][s][1] = y;
            pmv[r][s][0] = x;
            pmv[r][s][1] = halfV ? y * 2 : y;
        }
        if (count == 1) {
            pmv[1][s][0] = pmv[0][s][0];
            pmv[1][s][1] = pmv[0][s][1];
        }
        return ok;
    }

    bool intraBlock(BitReader& br, int component, int16_t* out) {
        const Tables& t = tables();
        const int size = (component ? t.chromaDc : t.lumaDc).read(br);
        if (size == kBad) return false;
        int diff = 0;
        if (size) {
            diff = int(br.read(size));
            if (!(diff >> (size - 1))) diff -= (1 << size) - 1;
        }
        dcPred[component] += diff;
        const int shift = seq.mpeg2 ? 3 - dcPrecision : 3;
        out[0] = int16_t(dcPred[component] << shift);
        const uint8_t* scan = alternate ? kAlternate : kZigzag;
        const uint8_t* matrix = component ? seq.chromaIntra : seq.intra;
        const Vlc& table = seq.mpeg2 && intraVlc ? t.one : t.zero;
        int sum = out[0];
        for (int pos = 1;;) {
            const int v = table.read(br);
            if (v == kBad) return false;
            if (v == kEnd) break;
            int run, level;
            if (v == kEscape) {
                run = int(br.read(6));
                if (seq.mpeg2) {
                    level = int(br.read(12));
                    if (level >= 2048) level -= 4096;
                    if (!level || level == -2048) return false;
                } else {
                    level = int(br.read(8));
                    if (level == 0) level = int(br.read(8));
                    else if (level == 128) level = int(br.read(8)) - 256;
                    else if (level > 128) level -= 256;
                    if (!level) return false;
                }
            } else {
                run = v >> 8;
                level = v & 0xFF;
                if (br.bit()) level = -level;
            }
            pos += run;
            if (pos > 63) return false;
            const int at = scan[pos++];
            int f = (level * matrix[at] * qscale * 2) / 32;
            if (!seq.mpeg2 && !(f & 1)) f -= f > 0 ? 1 : f < 0 ? -1 : 0;
            f = std::clamp(f, -2048, 2047);
            out[at] = int16_t(f);
            sum += f;
        }
        if (seq.mpeg2 && !(sum & 1)) out[63] = int16_t(out[63] ^ 1);
        return br.left() >= 0;
    }

    bool interBlock(BitReader& br, int component, int16_t* out, bool& dcOnly) {
        const Tables& t = tables();
        const uint8_t* scan = alternate ? kAlternate : kZigzag;
        const uint8_t* matrix = component ? seq.chromaInter : seq.inter;
        int sum = 0;
        dcOnly = true;
        for (int pos = 0;;) {
            int run, level;
            if (pos == 0 && br.peek(1)) {
                br.skip(1);
                run = 0;
                level = br.bit() ? -1 : 1;
            } else {
                const int v = t.zero.read(br);
                if (v == kBad) return false;
                if (v == kEnd) break;
                if (v == kEscape) {
                    run = int(br.read(6));
                    if (seq.mpeg2) {
                        level = int(br.read(12));
                        if (level >= 2048) level -= 4096;
                        if (!level || level == -2048) return false;
                    } else {
                        level = int(br.read(8));
                        if (level == 0) level = int(br.read(8));
                        else if (level == 128) level = int(br.read(8)) - 256;
                        else if (level > 128) level -= 256;
                        if (!level) return false;
                    }
                } else {
                    run = v >> 8;
                    level = v & 0xFF;
                    if (br.bit()) level = -level;
                }
            }
            pos += run;
            if (pos > 63) return false;
            const int at = scan[pos++];
            int f = ((2 * level + (level > 0 ? 1 : -1)) * matrix[at] * qscale) / 32;
            if (!seq.mpeg2 && !(f & 1)) f -= f > 0 ? 1 : f < 0 ? -1 : 0;
            f = std::clamp(f, -2048, 2047);
            out[at] = int16_t(f);
            sum += f;
            if (at) dcOnly = false;
        }
        if (seq.mpeg2 && !(sum & 1)) {
            out[63] = int16_t(out[63] ^ 1);
            dcOnly = false;
        }
        return br.left() >= 0;
    }

    void blockPlace(Frame& f, int mbx, int mby, int b, bool fieldDct, uint8_t*& dst, ptrdiff_t& stride) const {
        const bool fieldPicture = structure != 3;
        const int fieldOffset = structure == 2 ? 1 : 0;
        if (b < 4) {
            const ptrdiff_t s = f.stride[0];
            uint8_t* origin;
            if (fieldPicture) {
                origin = f.plane[0] + (mby * 32 + fieldOffset) * s + mbx * 16 + (b & 1) * 8;
                stride = 2 * s;
                dst = origin + (b >> 1) * 8 * stride;
            } else {
                origin = f.plane[0] + mby * 16 * s + mbx * 16 + (b & 1) * 8;
                stride = fieldDct ? 2 * s : s;
                dst = origin + (b >> 1) * (fieldDct ? s : 8 * s);
            }
            return;
        }
        const int plane = (b - 4) % 2 + 1;
        const int index = (b - 4) / 2;
        const ptrdiff_t s = f.stride[plane];
        const int cw = chromaW(), ch = chromaH();
        const int bx = cw == 16 ? (index >> 1) * 8 : 0;
        const int by = ch == 16 ? (index & 1) : 0;
        if (fieldPicture) {
            stride = 2 * s;
            dst = f.plane[plane] + (mby * ch * 2 + fieldOffset) * s + mbx * cw + bx + by * 8 * stride;
        } else if (fieldDct && ch == 16) {
            stride = 2 * s;
            dst = f.plane[plane] + mby * ch * s + mbx * cw + bx + by * s;
        } else {
            stride = s;
            dst = f.plane[plane] + (mby * ch + by * 8) * s + mbx * cw + bx;
        }
    }

    int blockCount() const { return seq.chroma == 1 ? 6 : seq.chroma == 2 ? 8 : 12; }

    static void motion(uint8_t* dst, ptrdiff_t ds, const uint8_t* plane, ptrdiff_t stride, int planeW, int planeH, int x, int y, int w, int h, int mvx, int mvy) {
        const int ix = std::clamp(x + (mvx >> 1), -(w + 1), planeW - 1);
        const int iy = std::clamp(y + (mvy >> 1), -(h + 1), planeH - 1);
        mpv::halfPel(dst, ds, plane + iy * stride + ix, stride, w, h, mvx & 1, mvy & 1, 0);
    }

    void predict(uint8_t* const dst[3], const ptrdiff_t ds[3], const Frame& ref, int refField, int dstField, int mbx, int yLuma, int rows, int mvx, int mvy, bool fieldRef, bool fieldDst) const {
        const int cw = chromaW(), ch = chromaH();
        const int planeH = fieldRef ? mbh * 8 : mbh * 16;
        const ptrdiff_t ys = fieldRef ? 2 : 1;
        const ptrdiff_t ds0 = fieldDst ? 2 * ds[0] : ds[0];
        motion(dst[0] + dstField * ds[0], ds0, ref.plane[0] + refField * ref.stride[0], ys * ref.stride[0], mbw * 16, planeH, mbx * 16, yLuma, 16, rows, mvx, mvy);
        const int cx = cw == 16 ? mvx : mvx / 2;
        const int cy = ch == 16 ? mvy : mvy / 2;
        const int crows = ch == 16 ? rows : rows / 2;
        const int cy0 = ch == 16 ? yLuma : yLuma / 2;
        const int cplaneH = fieldRef ? mbh * ch / 2 : mbh * ch;
        for (int p = 1; p < 3; ++p) {
            const ptrdiff_t dsp = fieldDst ? 2 * ds[p] : ds[p];
            motion(dst[p] + dstField * ds[p], dsp, ref.plane[p] + refField * ref.stride[p], ys * ref.stride[p], mbw * cw, cplaneH, mbx * cw, cy0, cw, crows, cx, cy);
        }
    }

    const Frame* fieldSource(int s, int parity) {
        if (s == 1) return future >= 0 ? &frames[future] : nullptr;
        if (type == 2 && secondField && parity != (structure == 1 ? 0 : 1)) return &frames[target];
        const int ref = type == 3 ? past : future;
        return ref >= 0 ? &frames[ref] : nullptr;
    }

    void dualVectors(int mx, int my, int m, int e, int dx, int dy, int& ox, int& oy) const {
        ox = ((mx * m + (mx > 0)) >> 1) + dx;
        oy = ((my * m + (my > 0)) >> 1) + e + dy;
    }

    bool formPrediction(int mbx, int mby, const Motion& m, uint8_t* const dst[3], const ptrdiff_t ds[3]) {
        uint8_t* tmp[3] = {scratch, scratch + 256, scratch + 512};
        const ptrdiff_t ts[3] = {16, ptrdiff_t(chromaW()), ptrdiff_t(chromaW())};
        bool first = true;
        auto target = [&](uint8_t* const*& d, const ptrdiff_t*& s) {
            if (first) {
                d = dst;
                s = ds;
            } else {
                d = tmp;
                s = ts;
            }
        };
        for (int s = 0; s < 2; ++s) {
            if (!(m.flags & (s ? kBackward : kForward))) continue;
            uint8_t* const* d;
            const ptrdiff_t* dsz;
            target(d, dsz);
            const int shift = (!seq.mpeg2 && fullPel[s]) ? 1 : 0;
            if (structure == 3) {
                const Frame* ref = s ? (future >= 0 ? &frames[future] : nullptr) : (type == 3 ? (past >= 0 ? &frames[past] : nullptr) : (future >= 0 ? &frames[future] : nullptr));
                if (!ref) return false;
                if (m.type == 2) {
                    predict(d, dsz, *ref, 0, 0, mbx, mby * 16, 16, m.vector[0][s][0] << shift, m.vector[0][s][1] << shift, false, false);
                } else if (m.type == 1) {
                    for (int fld = 0; fld < 2; ++fld) predict(d, dsz, *ref, m.select[fld][s], fld, mbx, mby * 8, 8, m.vector[fld][s][0], m.vector[fld][s][1], true, true);
                } else {
                    const int mx = m.vector[0][s][0], my = m.vector[0][s][1];
                    uint8_t* o[3] = {scratch + 1024, scratch + 1280, scratch + 1536};
                    const ptrdiff_t os[3] = {16, ptrdiff_t(chromaW()), ptrdiff_t(chromaW())};
                    for (int fld = 0; fld < 2; ++fld) predict(d, dsz, *ref, fld, fld, mbx, mby * 8, 8, mx, my, true, true);
                    int ox, oy;
                    dualVectors(mx, my, topFirst ? 1 : 3, -1, m.dual[0], m.dual[1], ox, oy);
                    predict(o, os, *ref, 1, 0, mbx, mby * 8, 8, ox, oy, true, true);
                    dualVectors(mx, my, topFirst ? 3 : 1, 1, m.dual[0], m.dual[1], ox, oy);
                    predict(o, os, *ref, 0, 1, mbx, mby * 8, 8, ox, oy, true, true);
                    for (int p = 0; p < 3; ++p) mpv::average(d[p], dsz[p], o[p], os[p], p ? chromaW() : 16, p ? chromaH() : 16);
                }
            } else {
                const int parity = structure == 1 ? 0 : 1;
                if (m.type == 3) {
                    const int mx = m.vector[0][s][0], my = m.vector[0][s][1];
                    const Frame* same = fieldSource(s, parity);
                    const Frame* other = fieldSource(s, 1 - parity);
                    if (!same || !other) return false;
                    uint8_t* o[3] = {scratch + 1024, scratch + 1280, scratch + 1536};
                    const ptrdiff_t os[3] = {16, ptrdiff_t(chromaW()), ptrdiff_t(chromaW())};
                    predict(d, dsz, *same, parity, 0, mbx, mby * 16, 16, mx, my, true, false);
                    int ox, oy;
                    dualVectors(mx, my, 1, parity ? 1 : -1, m.dual[0], m.dual[1], ox, oy);
                    predict(o, os, *other, 1 - parity, 0, mbx, mby * 16, 16, ox, oy, true, false);
                    for (int p = 0; p < 3; ++p) mpv::average(d[p], dsz[p], o[p], os[p], p ? chromaW() : 16, p ? chromaH() : 16);
                } else {
                    const int parts = m.type == 2 ? 2 : 1;
                    for (int r = 0; r < parts; ++r) {
                        const Frame* ref = fieldSource(s, m.select[r][s]);
                        if (!ref) return false;
                        const int rows = parts == 2 ? 8 : 16;
                        uint8_t* part[3];
                        for (int p = 0; p < 3; ++p) part[p] = d[p] + r * (p ? (chromaH() == 16 ? 8 : 4) : 8) * dsz[p];
                        predict(part, dsz, *ref, m.select[r][s], 0, mbx, mby * 16 + r * 8, rows, m.vector[r][s][0], m.vector[r][s][1], true, false);
                    }
                }
            }
            if (!first)
                for (int p = 0; p < 3; ++p) mpv::average(dst[p], ds[p], tmp[p], ts[p], p ? chromaW() : 16, p ? chromaH() : 16);
            first = false;
        }
        return true;
    }

    void mbPointers(Frame& f, int mbx, int mby, uint8_t* dst[3], ptrdiff_t ds[3]) const {
        const bool fieldPicture = structure != 3;
        const int offset = structure == 2 ? 1 : 0;
        for (int p = 0; p < 3; ++p) {
            const int w = p ? chromaW() : 16, h = p ? chromaH() : 16;
            ds[p] = fieldPicture ? 2 * f.stride[p] : f.stride[p];
            dst[p] = f.plane[p] + (fieldPicture ? (mby * h * 2 + offset) * f.stride[p] : mby * h * f.stride[p]) + mbx * w;
        }
    }

    void resetDc() { dcPred[0] = dcPred[1] = dcPred[2] = 1 << (seq.mpeg2 ? 7 + dcPrecision : 7); }

    bool macroblock(BitReader& br, Frame& f, int mbx, int mby) {
        const Tables& t = tables();
        Motion m;
        const int kind = (type == 1 ? t.typeI : type == 2 ? t.typeP : t.typeB).read(br);
        if (kind == kBad) return false;
        m.flags = kind;
        const bool intra = kind & kIntra;
        m.type = structure == 3 ? 2 : 1;
        if (kind & (kForward | kBackward)) {
            if (structure == 3) {
                if (!framePredFrameDct && seq.mpeg2) m.type = int(br.read(2));
            } else {
                m.type = int(br.read(2));
            }
            if (!m.type) return false;
        }
        bool fieldDct = false;
        if (structure == 3 && !framePredFrameDct && seq.mpeg2 && (intra || (kind & kPattern))) fieldDct = br.bit();
        if (kind & kQuant) {
            const int code = int(br.read(5));
            if (!code) return false;
            qscale = seq.mpeg2 && nonLinear ? kNonLinear[code] : 2 * code;
        }
        bool ok = true;
        if (intra) {
            if (seq.mpeg2 && concealment) {
                Motion c;
                c.type = structure == 3 ? 2 : 1;
                readVectors(br, 0, c, ok);
                br.skip(1);
            } else {
                memset(pmv, 0, sizeof pmv);
            }
            if (!ok) return false;
            uint8_t* dst[3];
            ptrdiff_t ds[3];
            mbPointers(f, mbx, mby, dst, ds);
            const int n = blockCount();
            for (int b = 0; b < n; ++b) {
                const int component = b < 4 ? 0 : (b - 4) % 2 + 1;
                if (!intraBlock(br, component, block)) return false;
                uint8_t* out;
                ptrdiff_t stride;
                blockPlace(f, mbx, mby, b, fieldDct, out, stride);
                mpv::idctPut(block, out, stride);
            }
            last = Motion();
            last.flags = kIntra;
            return true;
        }
        resetDc();
        if (kind & kForward) readVectors(br, 0, m, ok);
        if (kind & kBackward) readVectors(br, 1, m, ok);
        if (!ok) return false;
        if (type == 2 && !(kind & kForward)) {
            memset(pmv, 0, sizeof pmv);
            m.flags |= kForward;
            m.type = structure == 3 ? 2 : 1;
            m.select[0][0] = structure == 2 ? 1 : 0;
        }
        int cbp = 0;
        if (kind & kPattern) {
            cbp = t.pattern.read(br);
            if (cbp == kBad) return false;
            if (seq.chroma == 2) cbp = cbp << 2 | int(br.read(2));
            else if (seq.chroma == 3) cbp = cbp << 6 | int(br.read(6));
        }
        uint8_t* dst[3];
        ptrdiff_t ds[3];
        mbPointers(f, mbx, mby, dst, ds);
        if (!formPrediction(mbx, mby, m, dst, ds)) return false;
        last = m;
        const int n = blockCount();
        for (int b = 0; b < n; ++b) {
            if (!(cbp & (1 << (n - 1 - b)))) continue;
            const int component = b < 4 ? 0 : (b - 4) % 2 + 1;
            bool dcOnly = false;
            if (!interBlock(br, component, block, dcOnly)) return false;
            uint8_t* out;
            ptrdiff_t stride;
            blockPlace(f, mbx, mby, b, fieldDct, out, stride);
            if (dcOnly) mpv::idctDcAdd(block, out, stride);
            else mpv::idctAdd(block, out, stride);
        }
        return true;
    }

    bool skipped(Frame& f, int mbx, int mby) {
        uint8_t* dst[3];
        ptrdiff_t ds[3];
        mbPointers(f, mbx, mby, dst, ds);
        resetDc();
        Motion m;
        if (type == 2) {
            memset(pmv, 0, sizeof pmv);
            m.flags = kForward;
            m.type = structure == 3 ? 2 : 1;
            m.select[0][0] = structure == 2 ? 1 : 0;
        } else {
            if (last.flags & kIntra) return false;
            m.flags = last.flags & (kForward | kBackward);
            m.type = structure == 3 ? 2 : 1;
            for (int d = 0; d < 2; ++d) {
                m.vector[0][d][0] = pmv[0][d][0];
                m.vector[0][d][1] = pmv[0][d][1];
                m.select[0][d] = structure == 2 ? 1 : 0;
            }
        }
        return formPrediction(mbx, mby, m, dst, ds);
    }

    void conceal(Frame& f, int from, int to) {
        const Frame* ref = type != 1 && future >= 0 ? &frames[future] : nullptr;
        for (int mb = from; mb < to; ++mb) {
            const int mbx = mb % mbw, mby = mb / mbw;
            uint8_t* dst[3];
            ptrdiff_t ds[3];
            mbPointers(f, mbx, mby, dst, ds);
            for (int p = 0; p < 3; ++p) {
                const int w = p ? chromaW() : 16, h = p ? chromaH() : 16;
                for (int y = 0; y < h; ++y) {
                    uint8_t* row = dst[p] + y * ds[p];
                    if (ref) memcpy(row, ref->plane[p] + (row - f.plane[p]), size_t(w));
                    else memset(row, 128, size_t(w));
                }
            }
        }
    }

    bool atSliceEnd(BitReader& br) const { return br.left() <= 0 || br.peek(23) == 0; }

    void slice(BitReader& br, Frame& f, int code, std::vector<uint8_t>& done) {
        const Tables& t = tables();
        const int rows = structure == 3 ? mbh : mbh / 2;
        int row = code - 1;
        if (seq.height > 2800) row += int(br.read(3)) << 7;
        if (row >= rows) return;
        const int scale = int(br.read(5));
        if (!scale) return;
        qscale = seq.mpeg2 && nonLinear ? kNonLinear[scale] : 2 * scale;
        if (br.bit()) {
            br.skip(8);
            while (br.bit() && br.left() > 0) br.skip(8);
        }
        resetDc();
        memset(pmv, 0, sizeof pmv);
        int mb = row * mbw - 1;
        const int count = rows * mbw;
        bool first = true;
        for (;;) {
            int increment = 0;
            for (;;) {
                const int v = t.address.read(br);
                if (v == kBad) return;
                if (v == 34) continue;
                if (v == 35) {
                    increment += 33;
                    continue;
                }
                increment += v;
                break;
            }
            if (!first) {
                for (int k = 1; k < increment; ++k) {
                    const int at = mb + k;
                    if (at >= count) return;
                    if (!skipped(f, at % mbw, at / mbw)) return;
                    done[size_t(at)] = 1;
                }
            }
            mb += increment;
            if (mb >= count || mb < 0) return;
            if (!macroblock(br, f, mb % mbw, mb / mbw)) return;
            done[size_t(mb)] = 1;
            first = false;
            if (atSliceEnd(br)) return;
        }
    }

    void emit(const Frame& f, int64_t stamp, const PictureSink& sink) const {
        Picture p;
        p.stamp = stamp;
        p.width = seq.width;
        p.height = seq.height;
        p.chromaWidth = seq.chroma == 3 ? seq.width : (seq.width + 1) / 2;
        p.chromaHeight = seq.chroma == 1 ? (seq.height + 1) / 2 : seq.height;
        p.color = seq.color;
        for (int i = 0; i < 3; ++i) {
            p.plane[i] = f.plane[i];
            p.stride[i] = size_t(f.stride[i]);
        }
        sink(p);
    }

    int freeFrame() const {
        for (int i = 0; i < 3; ++i)
            if (i != past && i != future) return i;
        return 0;
    }

    void finishPicture(const PictureSink* sink) {
        if (pendingTarget < 0) return;
        Frame& f = pendingB ? bFrame : frames[pendingTarget];
        if (!pendingB) {
            f.extend(mbw * 16, mbh * 16, mbw * chromaW(), mbh * chromaH());
            past = future;
            future = pendingTarget;
        }
        if (sink) emit(f, pendingStamp, *sink);
        pendingTarget = -1;
        secondField = false;
    }

    bool picture(BitReader& br, const uint8_t* data, size_t size, size_t& at, int64_t stamp, const PictureSink* sink) {
        br.skip(10);
        type = int(br.read(3));
        br.skip(16);
        fullPel[0] = fullPel[1] = false;
        if (type == 2 || type == 3) {
            fullPel[0] = br.bit();
            fcode[0][0] = fcode[0][1] = int(br.read(3));
        }
        if (type == 3) {
            fullPel[1] = br.bit();
            fcode[1][0] = fcode[1][1] = int(br.read(3));
        }
        structure = 3;
        topFirst = true;
        framePredFrameDct = true;
        concealment = nonLinear = intraVlc = alternate = false;
        dcPrecision = 0;
        size_t next = findStart(data, size, at + 4);
        while (next + 4 <= size && data[next + 3] == 0xB5) {
            BitReader ext(data + next + 4, size - next - 4);
            parseExtension(ext);
            next = findStart(data, size, next + 4);
        }
        if (type < 1 || type > 3) {
            at = next;
            return true;
        }
        if (seq.mpeg2 && (!fcode[0][0] || !fcode[0][1] || ((type == 3) && (!fcode[1][0] || !fcode[1][1])))) return false;
        if (!seq.mpeg2 && (!fcode[0][0] || (type == 3 && !fcode[1][0]))) return false;
        const bool fieldPicture = structure != 3;
        if (fieldPicture && pendingTarget >= 0 && secondField) {
        } else {
            finishPicture(sink);
        }
        if (type != 1 && future < 0) {
            const int made = freeFrame();
            memset(frames[made].memory.data(), 128, frames[made].memory.size());
            future = made;
        }
        bool orphan = false;
        if (type == 3 && past < 0) {
            if (closedGop) past = future;
            else orphan = true;
        }
        if (pendingTarget < 0) {
            target = type == 3 ? -1 : freeFrame();
            pendingTarget = type == 3 ? 3 : target;
            pendingB = type == 3;
            pendingStamp = stamp;
            secondField = false;
        } else {
            secondField = true;
        }
        Frame& f = pendingB ? bFrame : frames[pendingTarget];
        if (orphan) {
            if (sink && (!fieldPicture || !secondField)) emit(frames[future], stamp, *sink);
            pendingTarget = -1;
            at = next;
            while (at + 4 <= size && data[at + 3] >= 0x01 && data[at + 3] <= 0xAF) at = findStart(data, size, at + 4);
            return true;
        }
        if (!pendingB) target = pendingTarget;
        const int rows = fieldPicture ? mbh / 2 : mbh;
        std::vector<uint8_t> done(size_t(rows * mbw), 0);
        at = next;
        while (at + 4 <= size && data[at + 3] >= 0x01 && data[at + 3] <= 0xAF) {
            const size_t end = findStart(data, size, at + 4);
            BitReader sb(data + at + 4, end - at - 4);
            slice(sb, f, data[at + 3], done);
            at = end;
        }
        for (int mb = 0; mb < rows * mbw;) {
            if (done[size_t(mb)]) {
                ++mb;
                continue;
            }
            int to = mb;
            while (to < rows * mbw && !done[size_t(to)]) ++to;
            conceal(f, mb, to);
            mb = to;
        }
        if (!fieldPicture || secondField) finishPicture(sink);
        else secondField = true;
        return true;
    }

    static size_t findStart(const uint8_t* data, size_t size, size_t from) {
        for (size_t i = from; i + 3 <= size; ++i)
            if (data[i] == 0 && data[i + 1] == 0 && data[i + 2] == 1) return i;
        return size;
    }

    bool feed(const uint8_t* data, size_t size, int64_t stamp, const PictureSink* sink) {
        bool ok = true;
        size_t at = findStart(data, size, 0);
        while (at + 4 <= size) {
            const uint8_t code = data[at + 3];
            BitReader br(data + at + 4, size - at - 4);
            if (code == 0xB3) {
                if (!parseSequence(br)) ok = false;
                at = findStart(data, size, at + 4);
                while (at + 4 <= size && data[at + 3] == 0xB5) {
                    BitReader ext(data + at + 4, size - at - 4);
                    parseExtension(ext);
                    at = findStart(data, size, at + 4);
                }
                finishPicture(sink);
                commitSequence();
                continue;
            }
            if (code == 0xB8) {
                br.skip(25);
                closedGop = br.bit();
                if (br.bit()) closedGop = false;
            } else if (code == 0xB5 && seq.valid) {
                parseExtension(br);
            } else if (code == 0x00 && seq.valid) {
                const size_t before = at;
                if (!picture(br, data, size, at, stamp, sink)) ok = false;
                if (at > before) continue;
            } else if (code == 0xB7) {
                finishPicture(sink);
            }
            at = findStart(data, size, at + 4);
        }
        return ok;
    }

    std::vector<uint8_t> headers;

    bool decode(const uint8_t* data, size_t size, int64_t stamp, const PictureSink& sink) override {
        if (!size) return true;
        if (!seq.valid && !headers.empty()) feed(headers.data(), headers.size(), 0, nullptr);
        return feed(data, size, stamp, &sink);
    }

    bool drain(const PictureSink& sink) override {
        finishPicture(&sink);
        return true;
    }
};

}

std::unique_ptr<SoftDecoder> openMpegVideo(const std::vector<uint8_t>& config, std::string* error) {
    tables();
    auto decoder = std::make_unique<MpegDecoder>();
    static const uint8_t sequence[] = {0, 0, 1, 0xB3};
    auto found = std::search(config.begin(), config.end(), std::begin(sequence), std::end(sequence));
    if (found != config.end()) {
        decoder->headers.assign(found, config.end());
        decoder->feed(decoder->headers.data(), decoder->headers.size(), 0, nullptr);
    }
    (void)error;
    return decoder;
}

}
