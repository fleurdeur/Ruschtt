#include "avcenc.h"
#include <cmath>

namespace absent::avc {

uint16_t entropyBits[128][2];

namespace {

struct EntropySetup {
    EntropySetup() {
        const double alpha = std::pow(0.01875 / 0.5, 1.0 / 63.0);
        for (int s = 0; s < 64; ++s) {
            double lps = 0.5 * std::pow(alpha, s);
            if (s == 63) lps = 0.5 * std::pow(alpha, 62);
            const double mpsBits = -std::log2(1.0 - lps) * 256.0;
            const double lpsBits = -std::log2(lps) * 256.0;
            for (int mps = 0; mps < 2; ++mps) {
                entropyBits[s * 2 + mps][mps] = uint16_t(std::lround(mpsBits));
                entropyBits[s * 2 + mps][1 - mps] = uint16_t(std::lround(lpsBits));
            }
        }
    }
} entropySetup;

}

void Cabac::start(int initKind, int qp, std::vector<uint8_t>* bytes) {
    const int q = clip3(0, 51, qp);
    for (int ctx = 0; ctx < 460; ++ctx) {
        const int m = cabacInit[initKind][ctx][0];
        const int n = cabacInit[initKind][ctx][1];
        const int pre = clip3(1, 126, ((m * q) >> 4) + n);
        state[ctx] = pre <= 63 ? uint8_t((63 - pre) << 1) : uint8_t(((pre - 64) << 1) | 1);
    }
    low = 0;
    range = 510;
    queue = -9;
    out = bytes;
}

void Cabac::put() {
    const uint32_t value = low >> (queue + 10);
    low &= (1u << (queue + 10)) - 1;
    queue -= 8;
    if (value & 0x100) {
        size_t i = out->size();
        while (i > 0 && (*out)[i - 1] == 0xFF) (*out)[--i] = 0;
        if (i > 0) ++(*out)[i - 1];
    }
    out->push_back(uint8_t(value));
}

void Cabac::finish() {
    const int count = queue + 11;
    uint32_t value = (low >> 7) | 1;
    if (value >> count) {
        size_t i = out->size();
        while (i > 0 && (*out)[i - 1] == 0xFF) (*out)[--i] = 0;
        if (i > 0) ++(*out)[i - 1];
        value &= (1u << count) - 1;
    }
    const int bytes = (count + 7) / 8;
    value <<= bytes * 8 - count;
    for (int b = bytes - 1; b >= 0; --b) out->push_back(uint8_t(value >> (8 * b)));
}

void CabacCost::decision(int ctx, int bin) {
    const uint8_t s = state[ctx];
    bits += entropyBits[s][bin];
    if (bin != (s & 1)) state[ctx] = uint8_t((nextLps[s >> 1] << 1) | ((s >> 1) == 0 ? 1 - (s & 1) : (s & 1)));
    else state[ctx] = uint8_t((nextMps[s >> 1] << 1) | (s & 1));
}

void BitWriter::put(uint32_t value, int bits) {
    for (int i = bits - 1; i >= 0; --i) {
        acc = (acc << 1) | ((value >> i) & 1);
        if (++count == 8) {
            bytes.push_back(uint8_t(acc));
            acc = 0;
            count = 0;
        }
    }
}

void BitWriter::ue(uint32_t value) {
    const uint64_t v = uint64_t(value) + 1;
    int length = 0;
    while ((v >> length) > 1) ++length;
    put(0, length);
    put(uint32_t(v), length + 1);
}

void BitWriter::se(int32_t value) { ue(value > 0 ? uint32_t(2 * value - 1) : uint32_t(-2 * int64_t(value))); }

void BitWriter::trailing() {
    put(1, 1);
    while (count) put(0, 1);
}

void BitWriter::alignOnes() {
    while (count) put(1, 1);
}

std::vector<uint8_t> nalUnit(int refIdc, int type, const std::vector<uint8_t>& rbsp) {
    std::vector<uint8_t> out;
    out.reserve(rbsp.size() + rbsp.size() / 64 + 8);
    out.push_back(uint8_t((refIdc << 5) | type));
    int zeros = 0;
    for (uint8_t b : rbsp) {
        if (zeros >= 2 && b <= 3) {
            out.push_back(3);
            zeros = 0;
        }
        out.push_back(b);
        zeros = b == 0 ? zeros + 1 : 0;
    }
    return out;
}

}
