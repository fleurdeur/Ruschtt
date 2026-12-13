#include "macroblock.h"
#include <algorithm>
#include <cmath>
#include <cstdlib>

namespace absent::avc {

namespace {

constexpr int kMaxCost = 0x3FFFFFFF;

struct Lambdas {
    int sad[52];
    int64_t ssd[52];
    Lambdas() {
        for (int q = 0; q < 52; ++q) {
            const double l = 0.85 * std::pow(2.0, (q - 12) / 3.0);
            ssd[q] = int64_t(std::llround(l * 256.0));
            sad[q] = std::max(1, int(std::lround(std::sqrt(l) * 256.0)));
        }
    }
} lambdas;

int bitsSe(int v) {
    const unsigned u = v > 0 ? unsigned(2 * v - 1) : unsigned(-2 * v);
    int n = 0;
    while ((u + 1) >> (n + 1)) ++n;
    return 2 * n + 1;
}

struct IntraEdges {
    uint8_t top[24];
    uint8_t left[16];
    int topLeft = 0;
    int available = 0;
};

void gatherEdges(const Plane& p, int x, int y, int w, int h, int available, IntraEdges& e) {
    e.available = available;
    if (available & HasTop) {
        std::memcpy(e.top, p.at(x, y - 1), size_t(w));
        if (available & HasTopRight) std::memcpy(e.top + w, p.at(x + w, y - 1), size_t(w));
    }
    if (available & HasLeft)
        for (int i = 0; i < h; ++i) e.left[i] = p.at(x - 1, y + i)[0];
    if (available & HasTopLeft) e.topLeft = p.at(x - 1, y - 1)[0];
}

int cornerAvailability(int x, int y, int mbAvail) {
    int a = 0;
    if (x > 0 || (mbAvail & HasLeft)) a |= HasLeft;
    if (y > 0 || (mbAvail & HasTop)) a |= HasTop;
    if ((x > 0 && y > 0) || (x == 0 && y > 0 && (mbAvail & HasLeft)) || (y == 0 && x > 0 && (mbAvail & HasTop)) || (x == 0 && y == 0 && (mbAvail & HasTopLeft)))
        a |= HasTopLeft;
    return a;
}

int blockAvailability4(int b, int mbAvail) {
    int a = cornerAvailability(blockX[b], blockY[b], mbAvail);
    if (b == 3 || b == 7 || b == 11 || b == 13 || b == 15) return a;
    if (b == 5) return a | ((mbAvail & HasTopRight) ? HasTopRight : 0);
    if (blockY[b] == 0) return a | ((mbAvail & HasTop) ? HasTopRight : 0);
    return a | HasTopRight;
}

int blockAvailability8(int b8, int mbAvail) {
    int a = cornerAvailability((b8 & 1) * 8, (b8 >> 1) * 8, mbAvail);
    if (b8 == 0 && (mbAvail & HasTop)) a |= HasTopRight;
    if (b8 == 1 && (mbAvail & HasTopRight)) a |= HasTopRight;
    if (b8 == 2) a |= HasTopRight;
    return a;
}

bool modeAllowed(int mode, int a) {
    switch (mode) {
    case 0: case 3: case 7: return a & HasTop;
    case 1: case 8: return a & HasLeft;
    case 2: return true;
    default: return (a & HasTop) && (a & HasLeft) && (a & HasTopLeft);
    }
}

void zigzag4(int16_t* out, const int16_t* raster) {
    for (int i = 0; i < 16; ++i) out[i] = raster[zigzag4x4[i]];
}

int decimateScore(const int16_t* scan, int count) {
    static constexpr int runScore[16] = {3, 2, 2, 1, 1, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0};
    int score = 0;
    int run = 0;
    for (int i = 0; i < count; ++i) {
        if (!scan[i]) {
            ++run;
            continue;
        }
        if (std::abs(scan[i]) > 1) return 99;
        score += runScore[std::min(run, 15)];
        run = 0;
    }
    return score;
}

struct Mv {
    int x = 0;
    int y = 0;
};

void copyCoeffs(MbCoeffs& d, const MbCoeffs& s, const MbState& m) {
    if (m.skip) return;
    if (m.kind == MbI16x16) std::memcpy(d.lumaDc, s.lumaDc, sizeof(d.lumaDc));
    if (m.cbp & 15) {
        if (m.transform8) std::memcpy(d.luma8, s.luma8, sizeof(d.luma8));
        else std::memcpy(d.luma, s.luma, sizeof(d.luma));
    }
    if (m.cbp >> 4) {
        std::memcpy(d.chromaDc, s.chromaDc, sizeof(d.chromaDc));
        std::memcpy(d.chromaAc, s.chromaAc, sizeof(d.chromaAc));
    }
    if (!m.intra) std::memcpy(d.mvd, s.mvd, sizeof(d.mvd));
}

struct Snapshot {
    uint8_t luma[256];
    uint8_t chroma[2][64];
    MbState state;
    MbCoeffs coeffs;
    int64_t cost = INT64_MAX;
};

}

struct MbEncoder::Work {
    Params params;
    int speed = 1;
    FrameJob* job = nullptr;
    Frame* f = nullptr;
    MbState* m = nullptr;
    MbCoeffs* k = nullptr;
    const Cabac* cabac = nullptr;
    const SliceState* slice = nullptr;
    MbContext ctx;
    int mbAvail = 0;
    int mbx = 0, mby = 0;
    int qp = 26, qpc = 26;
    int lambda = 256;
    int64_t lambdaSsd = 256;
    const uint8_t* src = nullptr;
    const uint8_t* srcC[2] = {nullptr, nullptr};
    int ss = 0, cs = 0;
    uint8_t* dst = nullptr;
    uint8_t* dstC[2] = {nullptr, nullptr};
    int ds = 0, dcs = 0;
    uint8_t chromaPred[2][64];
    int chromaMode = -1;
    Snapshot best;
    Mv minMv, maxMv;

    void setup(FrameJob& j, int x, int y, int q);
    void save(Snapshot& s) const;
    void restore(const Snapshot& s);
    int64_t rdCost();
    void keepIfBetter();
    void resetState(int kind, bool intra);
    int codeChroma(bool intra);
    void chooseChroma();
    void applyChromaPred();
    int intra16Cost(int& mode);
    void encodeIntra16(int mode);
    int encodeIntra4x4();
    int encodeIntra8x8();
    int mvCost(int dx, int dy) const { return (lambda * (bitsSe(dx) + bitsSe(dy))) >> 8; }
    int search(int bx, int by, int bw, int bh, Mv mvp, const Mv* seeds, int seedCount, Mv& out);
    void predict(int bx, int by, int bw, int bh, Mv mv);
    void encodeInter(int kind, const Mv* mvs, bool t8);
    void encodeSkip(Mv mv);
    bool skipIsFree(Mv mv);
    void finish();
    void decide();
    void intraCandidates(int bestInter);
};

MbEncoder::MbEncoder(const Params& params, int speed) : w(new Work) {
    w->params = params;
    w->speed = speed;
}

MbEncoder::~MbEncoder() = default;

void MbEncoder::Work::setup(FrameJob& j, int x, int y, int q) {
    job = &j;
    f = j.recon;
    mbx = x;
    mby = y;
    const int mbWidth = params.mbWidth;
    m = &f->mbs[size_t(y) * size_t(mbWidth) + size_t(x)];
    ctx = MbContext{};
    ctx.mbx = x;
    ctx.mby = y;
    if (x > 0) ctx.left = m - 1;
    if (y > 0) {
        ctx.top = m - mbWidth;
        if (x > 0) ctx.topLeft = m - mbWidth - 1;
        if (x < mbWidth - 1) ctx.topRight = m - mbWidth + 1;
    }
    mbAvail = (ctx.left ? HasLeft : 0) | (ctx.top ? HasTop : 0) | (ctx.topRight ? HasTopRight : 0) | (ctx.topLeft ? HasTopLeft : 0);
    qp = q;
    qpc = chromaQp[q];
    lambda = lambdas.sad[q];
    lambdaSsd = lambdas.ssd[q];
    src = j.src->luma.at(x * 16, y * 16);
    ss = j.src->luma.stride;
    srcC[0] = j.src->cb.at(x * 8, y * 8);
    srcC[1] = j.src->cr.at(x * 8, y * 8);
    cs = j.src->cb.stride;
    dst = f->luma.at(x * 16, y * 16);
    dstC[0] = f->cb.at(x * 8, y * 8);
    dstC[1] = f->cr.at(x * 8, y * 8);
    ds = f->luma.stride;
    dcs = f->cb.stride;
    chromaMode = -1;
    best.cost = INT64_MAX;
    const int x0 = x * 16, y0 = y * 16;
    minMv.x = std::max(-24 - x0, -2048) * 4;
    maxMv.x = std::min(params.mbWidth * 16 + 8 - x0, 2047) * 4;
    minMv.y = std::max(-24 - y0, -params.maxVmv) * 4;
    maxMv.y = std::min(params.mbHeight * 16 + 8 - y0, params.maxVmv - 1) * 4;
    if (params.vmvLimit > 0) {
        minMv.y = std::max(minMv.y, -params.vmvLimit * 4);
        maxMv.y = std::min(maxMv.y, params.vmvLimit * 4);
    }
}

void MbEncoder::Work::save(Snapshot& s) const {
    for (int r = 0; r < 16; ++r) std::memcpy(s.luma + r * 16, dst + r * ds, 16);
    for (int p = 0; p < 2; ++p)
        for (int r = 0; r < 8; ++r) std::memcpy(s.chroma[p] + r * 8, dstC[p] + r * dcs, 8);
    s.state = *m;
    copyCoeffs(s.coeffs, *k, *m);
}

void MbEncoder::Work::restore(const Snapshot& s) {
    for (int r = 0; r < 16; ++r) std::memcpy(dst + r * ds, s.luma + r * 16, 16);
    for (int p = 0; p < 2; ++p)
        for (int r = 0; r < 8; ++r) std::memcpy(dstC[p] + r * dcs, s.chroma[p] + r * 8, 8);
    *m = s.state;
    copyCoeffs(*k, s.coeffs, s.state);
}

void MbEncoder::Work::resetState(int kind, bool intra) {
    const MbState keep = *m;
    *m = MbState{};
    m->kind = uint8_t(kind);
    m->intra = intra;
    m->qp = int8_t(qp);
    for (int i = 0; i < 16; ++i) m->intraModes[i] = 2;
    for (int i = 0; i < 4; ++i) m->ref[i] = intra ? -1 : 0;
    (void)keep;
}

void MbEncoder::Work::finish() {
    if (m->cbp == 0 && m->kind != MbI16x16) m->qp = int8_t(slice->lastQp);
    m->qpDelta = int8_t(m->qp - slice->lastQp);
}

int64_t MbEncoder::Work::rdCost() {
    finish();
    int64_t distortion = int64_t(ssd(src, ss, dst, ds, 16, 16)) + int64_t(ssd(srcC[0], cs, dstC[0], dcs, 8, 8)) + int64_t(ssd(srcC[1], cs, dstC[1], dcs, 8, 8));
    CabacCost c;
    std::memcpy(c.state, cabac->state, sizeof(c.state));
    SliceState s = *slice;
    writeMacroblock(c, ctx, *m, *k, job->pSlice, s, params.transform8);
    return distortion * 256 + ((lambdaSsd * int64_t(c.bits)) >> 8);
}

void MbEncoder::Work::keepIfBetter() {
    const int64_t cost = rdCost();
    if (cost < best.cost) {
        save(best);
        best.cost = cost;
    }
}

int MbEncoder::Work::codeChroma(bool intra) {
    int cbp = 0;
    int16_t dcLevels[2][4];
    int16_t ac[2][4][16];
    const int m6 = qpc % 6, shift = 16 + qpc / 6;
    const int mf = quantTables.mf4[m6][0];
    const int bias = (intra ? 11 : 5) << (shift - 5);
    for (int p = 0; p < 2; ++p) {
        int16_t coef[4][16];
        for (int b = 0; b < 4; ++b) forward4x4(coef[b], srcC[p] + (b >> 1) * 4 * cs + (b & 1) * 4, cs, dstC[p] + (b >> 1) * 4 * dcs + (b & 1) * 4, dcs);
        const int d0 = coef[0][0], d1 = coef[1][0], d2 = coef[2][0], d3 = coef[3][0];
        const int t[4] = {d0 + d1 + d2 + d3, d0 - d1 + d2 - d3, d0 + d1 - d2 - d3, d0 - d1 - d2 + d3};
        for (int i = 0; i < 4; ++i) {
            const int a = (std::abs(t[i]) * mf + bias) >> shift;
            dcLevels[p][i] = int16_t(t[i] < 0 ? -a : a);
            if (a) cbp = 1;
        }
        for (int b = 0; b < 4; ++b) {
            coef[b][0] = 0;
            quantize4x4(ac[p][b], coef[b], qpc, intra, 0);
            ac[p][b][0] = 0;
        }
    }
    if (!intra) {
        int score = 0;
        for (int p = 0; p < 2; ++p)
            for (int b = 0; b < 4; ++b) {
                int16_t scan[16];
                zigzag4(scan, ac[p][b]);
                score += decimateScore(scan + 1, 15);
            }
        if (score < 7) std::memset(ac, 0, sizeof(ac));
    }
    for (int p = 0; p < 2; ++p)
        for (int b = 0; b < 4; ++b)
            for (int i = 1; i < 16; ++i)
                if (ac[p][b][i]) cbp = 2;
    m->dcFlags &= 1;
    std::memset(m->nzChroma, 0, sizeof(m->nzChroma));
    const int scale = 16 * quantTables.v4[qpc % 6][0];
    for (int p = 0; p < 2; ++p) {
        const int c0 = dcLevels[p][0], c1 = dcLevels[p][1], c2 = dcLevels[p][2], c3 = dcLevels[p][3];
        const int f4[4] = {c0 + c1 + c2 + c3, c0 - c1 + c2 - c3, c0 + c1 - c2 - c3, c0 - c1 - c2 + c3};
        for (int i = 0; i < 4; ++i) k->chromaDc[p][i] = dcLevels[p][i];
        if (cbp && (c0 | c1 | c2 | c3)) m->dcFlags |= uint8_t(1 << (1 + p));
        for (int b = 0; b < 4; ++b) {
            int32_t dq[16];
            dequant4x4(dq, ac[p][b], qpc);
            dq[0] = ((f4[b] * scale) << (qpc / 6)) >> 5;
            int16_t scan[16];
            zigzag4(scan, ac[p][b]);
            bool any = false;
            for (int i = 1; i < 16; ++i) {
                k->chromaAc[p][b][i - 1] = scan[i];
                any |= scan[i] != 0;
            }
            if (cbp == 2 && any) m->nzChroma[p][b] = 1;
            if (dq[0] || any) inverse4x4(dstC[p] + (b >> 1) * 4 * dcs + (b & 1) * 4, dcs, dq);
        }
    }
    return cbp;
}

void MbEncoder::Work::chooseChroma() {
    if (chromaMode >= 0) return;
    IntraEdges e[2];
    for (int p = 0; p < 2; ++p) gatherEdges(p ? f->cr : f->cb, mbx * 8, mby * 8, 8, 8, mbAvail & ~HasTopRight, e[p]);
    int bestCost = kMaxCost;
    for (int mode = 0; mode < 4; ++mode) {
        if (mode == 1 && !(mbAvail & HasLeft)) continue;
        if (mode == 2 && !(mbAvail & HasTop)) continue;
        if (mode == 3 && (mbAvail & (HasLeft | HasTop | HasTopLeft)) != (HasLeft | HasTop | HasTopLeft)) continue;
        uint8_t pred[2][64];
        int cost = (lambda * (mode == 0 ? 1 : 3)) >> 8;
        for (int p = 0; p < 2; ++p) {
            chromaPredict(pred[p], 8, e[p].top, e[p].left, e[p].topLeft, mode, e[p].available);
            cost += satd(srcC[p], cs, pred[p], 8, 8, 8);
        }
        if (cost < bestCost) {
            bestCost = cost;
            chromaMode = mode;
            std::memcpy(chromaPred, pred, sizeof(pred));
        }
    }
}

void MbEncoder::Work::applyChromaPred() {
    chooseChroma();
    m->chromaMode = uint8_t(chromaMode);
    for (int p = 0; p < 2; ++p)
        for (int r = 0; r < 8; ++r) std::memcpy(dstC[p] + r * dcs, chromaPred[p] + r * 8, 8);
}

int MbEncoder::Work::intra16Cost(int& bestMode) {
    IntraEdges e;
    gatherEdges(f->luma, mbx * 16, mby * 16, 16, 16, mbAvail & ~HasTopRight, e);
    int bestCost = kMaxCost;
    bestMode = 2;
    for (int mode = 0; mode < 4; ++mode) {
        if (mode == 0 && !(mbAvail & HasTop)) continue;
        if (mode == 1 && !(mbAvail & HasLeft)) continue;
        if (mode == 3 && (mbAvail & (HasLeft | HasTop | HasTopLeft)) != (HasLeft | HasTop | HasTopLeft)) continue;
        uint8_t pred[256];
        intra16Predict(pred, 16, (mbAvail & HasTop) ? e.top : nullptr, (mbAvail & HasLeft) ? e.left : nullptr, e.topLeft, mode, mbAvail);
        const int cost = satd(src, ss, pred, 16, 16, 16) + ((lambda * 4) >> 8);
        if (cost < bestCost) {
            bestCost = cost;
            bestMode = mode;
        }
    }
    return bestCost;
}

void MbEncoder::Work::encodeIntra16(int mode) {
    resetState(MbI16x16, true);
    m->intra16Mode = uint8_t(mode);
    IntraEdges e;
    gatherEdges(f->luma, mbx * 16, mby * 16, 16, 16, mbAvail & ~HasTopRight, e);
    intra16Predict(dst, ds, (mbAvail & HasTop) ? e.top : nullptr, (mbAvail & HasLeft) ? e.left : nullptr, e.topLeft, mode, mbAvail);
    int16_t coef[16][16];
    for (int b = 0; b < 16; ++b) forward4x4(coef[b], src + blockY[b] * ss + blockX[b], ss, dst + blockY[b] * ds + blockX[b], ds);
    int dc[16];
    for (int b = 0; b < 16; ++b) dc[(blockY[b] >> 2) * 4 + (blockX[b] >> 2)] = coef[b][0];
    int t[16];
    for (int i = 0; i < 4; ++i) {
        const int* r = dc + i * 4;
        const int s01 = r[0] + r[1], d01 = r[0] - r[1], s23 = r[2] + r[3], d23 = r[2] - r[3];
        t[i * 4 + 0] = s01 + s23;
        t[i * 4 + 1] = s01 - s23;
        t[i * 4 + 2] = d01 - d23;
        t[i * 4 + 3] = d01 + d23;
    }
    int16_t dcRaster[16];
    const int shift = 16 + qp / 6;
    const int mf = quantTables.mf4[qp % 6][0];
    const int bias = 11 << (shift - 5);
    bool anyDc = false;
    for (int j = 0; j < 4; ++j) {
        const int s01 = t[j] + t[4 + j], d01 = t[j] - t[4 + j], s23 = t[8 + j] + t[12 + j], d23 = t[8 + j] - t[12 + j];
        const int y[4] = {s01 + s23, s01 - s23, d01 - d23, d01 + d23};
        for (int i = 0; i < 4; ++i) {
            const int v = y[i] / 2;
            const int a = (std::abs(v) * mf + bias) >> shift;
            dcRaster[i * 4 + j] = int16_t(v < 0 ? -a : a);
            anyDc |= a != 0;
        }
    }
    zigzag4(k->lumaDc, dcRaster);
    m->dcFlags = anyDc ? 1 : 0;
    int16_t ac[16][16];
    bool anyAc = false;
    for (int b = 0; b < 16; ++b) {
        coef[b][0] = 0;
        quantize4x4(ac[b], coef[b], qp, true, 0);
        ac[b][0] = 0;
        for (int i = 1; i < 16; ++i) anyAc |= ac[b][i] != 0;
    }
    int g[16], f4[16];
    for (int i = 0; i < 4; ++i) {
        const int c0 = dcRaster[i * 4], c1 = dcRaster[i * 4 + 1], c2 = dcRaster[i * 4 + 2], c3 = dcRaster[i * 4 + 3];
        g[i * 4 + 0] = c0 + c1 + c2 + c3;
        g[i * 4 + 1] = c0 + c1 - c2 - c3;
        g[i * 4 + 2] = c0 - c1 - c2 + c3;
        g[i * 4 + 3] = c0 - c1 + c2 - c3;
    }
    for (int j = 0; j < 4; ++j) {
        const int c0 = g[j], c1 = g[4 + j], c2 = g[8 + j], c3 = g[12 + j];
        f4[0 * 4 + j] = c0 + c1 + c2 + c3;
        f4[1 * 4 + j] = c0 + c1 - c2 - c3;
        f4[2 * 4 + j] = c0 - c1 - c2 + c3;
        f4[3 * 4 + j] = c0 - c1 + c2 - c3;
    }
    const int scale = 16 * quantTables.v4[qp % 6][0];
    for (int b = 0; b < 16; ++b) {
        const int raster = (blockY[b] >> 2) * 4 + (blockX[b] >> 2);
        int32_t dq[16];
        dequant4x4(dq, ac[b], qp);
        const int fv = f4[raster];
        dq[0] = qp >= 36 ? (fv * scale) << (qp / 6 - 6) : (fv * scale + (1 << (5 - qp / 6))) >> (6 - qp / 6);
        if (anyAc) {
            zigzag4(k->luma[b], ac[b]);
            bool any = false;
            for (int i = 1; i < 16; ++i) any |= k->luma[b][i] != 0;
            m->nz[raster] = any ? 1 : 0;
        }
        bool all = dq[0] != 0;
        for (int i = 1; i < 16 && !all; ++i) all = dq[i] != 0;
        if (all) inverse4x4(dst + blockY[b] * ds + blockX[b], ds, dq);
    }
    applyChromaPred();
    m->cbp = uint8_t((anyAc ? 15 : 0) | (codeChroma(true) << 4));
}

int MbEncoder::Work::encodeIntra4x4() {
    resetState(MbI4x4, true);
    int total = (lambda * 8) >> 8;
    int cbp = 0;
    for (int b = 0; b < 16; ++b) {
        const int a = blockAvailability4(b, mbAvail);
        IntraEdges e;
        gatherEdges(f->luma, mbx * 16 + blockX[b], mby * 16 + blockY[b], 4, 4, a, e);
        const int x4 = blockX[b] >> 2, y4 = blockY[b] >> 2;
        const int raster = y4 * 4 + x4;
        int modeA = -1, modeB = -1;
        if (x4 > 0) modeA = m->intraModes[raster - 1];
        else if (ctx.left) modeA = ctx.left->intraModes[raster + 3];
        if (y4 > 0) modeB = m->intraModes[raster - 4];
        else if (ctx.top) modeB = ctx.top->intraModes[raster + 12];
        const int predicted = (modeA < 0 || modeB < 0) ? 2 : std::min(modeA, modeB);
        uint8_t* d = dst + blockY[b] * ds + blockX[b];
        const uint8_t* s = src + blockY[b] * ss + blockX[b];
        int bestMode = 2, bestCost = kMaxCost;
        for (int mode = 0; mode < 9; ++mode) {
            if (!modeAllowed(mode, a)) continue;
            uint8_t pred[16];
            intra4x4Predict(pred, 4, e.top, e.left, e.topLeft, mode, a);
            const int c = satd(s, ss, pred, 4, 4, 4) + ((lambda * (mode == predicted ? 1 : 4)) >> 8);
            if (c < bestCost) {
                bestCost = c;
                bestMode = mode;
            }
        }
        m->intraModes[raster] = int8_t(bestMode);
        total += bestCost;
        intra4x4Predict(d, ds, e.top, e.left, e.topLeft, bestMode, a);
        int16_t coef[16], lev[16];
        forward4x4(coef, s, ss, d, ds);
        const int coded = quantize4x4(lev, coef, qp, true, 0);
        zigzag4(k->luma[b], lev);
        if (coded) {
            m->nz[raster] = 1;
            cbp |= 1 << (b >> 2);
            int32_t dq[16];
            dequant4x4(dq, lev, qp);
            inverse4x4(d, ds, dq);
        }
    }
    applyChromaPred();
    m->cbp = uint8_t(cbp | (codeChroma(true) << 4));
    return total;
}

int MbEncoder::Work::encodeIntra8x8() {
    resetState(MbI8x8, true);
    m->transform8 = true;
    int total = (lambda * 8) >> 8;
    int cbp = 0;
    for (int b8 = 0; b8 < 4; ++b8) {
        const int a = blockAvailability8(b8, mbAvail);
        const int ox = (b8 & 1) * 8, oy = (b8 >> 1) * 8;
        IntraEdges e;
        gatherEdges(f->luma, mbx * 16 + ox, mby * 16 + oy, 8, 8, a, e);
        uint8_t edge[33];
        intra8x8Filter(edge, e.top, e.left, e.topLeft, a);
        const int raster = (oy >> 2) * 4 + (ox >> 2);
        const int x4 = ox >> 2, y4 = oy >> 2;
        int modeA = -1, modeB = -1;
        if (x4 > 0) modeA = m->intraModes[raster - 1];
        else if (ctx.left) modeA = ctx.left->intraModes[raster + 3];
        if (y4 > 0) modeB = m->intraModes[raster - 4];
        else if (ctx.top) modeB = ctx.top->intraModes[raster + 12];
        const int predicted = (modeA < 0 || modeB < 0) ? 2 : std::min(modeA, modeB);
        uint8_t* d = dst + oy * ds + ox;
        const uint8_t* s = src + oy * ss + ox;
        int bestMode = 2, bestCost = kMaxCost;
        for (int mode = 0; mode < 9; ++mode) {
            if (!modeAllowed(mode, a)) continue;
            uint8_t pred[64];
            intra8x8Predict(pred, 8, edge, mode, a);
            const int c = sa8d(s, ss, pred, 8) + ((lambda * (mode == predicted ? 1 : 4)) >> 8);
            if (c < bestCost) {
                bestCost = c;
                bestMode = mode;
            }
        }
        for (int i = 0; i < 4; ++i) m->intraModes[raster + (i >> 1) * 4 + (i & 1)] = int8_t(bestMode);
        total += bestCost;
        intra8x8Predict(d, ds, edge, bestMode, a);
        int16_t coef[64], lev[64];
        forward8x8(coef, s, ss, d, ds);
        if (quantize8x8(lev, coef, qp, true)) {
            for (int i = 0; i < 64; ++i) k->luma8[b8][i] = lev[zigzag8x8[i]];
            for (int i = 0; i < 4; ++i) m->nz[raster + (i >> 1) * 4 + (i & 1)] = 1;
            cbp |= 1 << b8;
            int32_t dq[64];
            dequant8x8(dq, lev, qp);
            inverse8x8(d, ds, dq);
        }
    }
    applyChromaPred();
    m->cbp = uint8_t(cbp | (codeChroma(true) << 4));
    return total;
}

void MbEncoder::Work::predict(int bx, int by, int bw, int bh, Mv mv) {
    const Frame& ref = *job->ref;
    lumaMc(dst + by * ds + bx, ds, ref.luma, ref.half, mbx * 16 + bx, mby * 16 + by, mv.x, mv.y, bw, bh);
    for (int p = 0; p < 2; ++p) chromaMc(dstC[p] + (by / 2) * dcs + bx / 2, dcs, p ? ref.cr : ref.cb, mbx * 8 + bx / 2, mby * 8 + by / 2, mv.x, mv.y, bw / 2, bh / 2);
}

int MbEncoder::Work::search(int bx, int by, int bw, int bh, Mv mvp, const Mv* seeds, int seedCount, Mv& out) {
    const Frame& ref = *job->ref;
    const uint8_t* s = src + by * ss + bx;
    const int rs = ref.luma.stride;
    const uint8_t* base = ref.luma.at(mbx * 16 + bx, mby * 16 + by);
    auto inRange = [&](int mx, int my) { return mx >= minMv.x && mx <= maxMv.x && my >= minMv.y && my <= maxMv.y; };
    int bestCost = kMaxCost;
    Mv bestInt;
    auto tryInt = [&](int ix, int iy) {
        if (!inRange(ix * 4, iy * 4)) return false;
        const int c = sad(s, ss, base + iy * rs + ix, rs, bw, bh) + mvCost(ix * 4 - mvp.x, iy * 4 - mvp.y);
        if (c < bestCost) {
            bestCost = c;
            bestInt = {ix, iy};
            return true;
        }
        return false;
    };
    tryInt((mvp.x + 2) >> 2, (mvp.y + 2) >> 2);
    tryInt(0, 0);
    for (int i = 0; i < seedCount; ++i) tryInt((seeds[i].x + 2) >> 2, (seeds[i].y + 2) >> 2);
    const int range = speed >= 2 ? 8 : 16;
    const Mv origin = bestInt;
    for (int iter = 0; iter < range; ++iter) {
        static constexpr int hx[6] = {-2, -1, 1, 2, 1, -1}, hy[6] = {0, -2, -2, 0, 2, 2};
        const Mv c = bestInt;
        bool moved = false;
        for (int d = 0; d < 6; ++d) {
            if (std::abs(c.x + hx[d] - origin.x) > range * 2 || std::abs(c.y + hy[d] - origin.y) > range * 2) continue;
            moved |= tryInt(c.x + hx[d], c.y + hy[d]);
        }
        if (!moved) break;
    }
    {
        const Mv c = bestInt;
        static constexpr int dx[8] = {-1, 0, 1, -1, 1, -1, 0, 1}, dy[8] = {-1, -1, -1, 0, 0, 1, 1, 1};
        for (int d = 0; d < 8; ++d) tryInt(c.x + dx[d], c.y + dy[d]);
    }
    Mv sub{bestInt.x * 4, bestInt.y * 4};
    uint8_t pred[256];
    lumaMc(pred, 16, ref.luma, ref.half, mbx * 16 + bx, mby * 16 + by, sub.x, sub.y, bw, bh);
    int subCost = satd(s, ss, pred, 16, bw, bh) + mvCost(sub.x - mvp.x, sub.y - mvp.y);
    for (int step = 2; step >= 1; step >>= 1) {
        for (int round = 0; round < (step == 1 ? 2 : 1); ++round) {
            const Mv c = sub;
            static constexpr int dx[8] = {-1, 0, 1, -1, 1, -1, 0, 1}, dy[8] = {-1, -1, -1, 0, 0, 1, 1, 1};
            for (int d = 0; d < 8; ++d) {
                const int mx = c.x + dx[d] * step, my = c.y + dy[d] * step;
                if (!inRange(mx, my)) continue;
                lumaMc(pred, 16, ref.luma, ref.half, mbx * 16 + bx, mby * 16 + by, mx, my, bw, bh);
                const int cost = satd(s, ss, pred, 16, bw, bh) + mvCost(mx - mvp.x, my - mvp.y);
                if (cost < subCost) {
                    subCost = cost;
                    sub = {mx, my};
                }
            }
            if (sub.x == c.x && sub.y == c.y) break;
        }
    }
    out = sub;
    return subCost;
}

void MbEncoder::Work::encodeInter(int kind, const Mv* mvs, bool t8) {
    resetState(kind, false);
    const int parts = kind == MbPL016x16 ? 1 : kind == MbP8x8 ? 4 : 2;
    for (int p = 0; p < parts; ++p) {
        int bx = 0, by = 0, bw = 4, bh = 4;
        if (kind == MbP16x8) by = p * 2, bh = 2;
        else if (kind == MbP8x16) bx = p * 2, bw = 2;
        else if (kind == MbP8x8) bx = (p & 1) * 2, by = (p >> 1) * 2, bw = bh = 2;
        int px = 0, py = 0;
        predictMv(ctx, *m, bx, by, bw, bh, 0, px, py);
        k->mvd[p][0] = int16_t(mvs[p].x - px);
        k->mvd[p][1] = int16_t(mvs[p].y - py);
        const uint8_t ax = uint8_t(std::min(std::abs(mvs[p].x - px), 64)), ay = uint8_t(std::min(std::abs(mvs[p].y - py), 64));
        for (int y = by; y < by + bh; ++y)
            for (int x = bx; x < bx + bw; ++x) {
                m->mv[y * 4 + x][0] = int16_t(mvs[p].x);
                m->mv[y * 4 + x][1] = int16_t(mvs[p].y);
                m->mvd[y * 4 + x][0] = ax;
                m->mvd[y * 4 + x][1] = ay;
            }
        predict(bx * 4, by * 4, bw * 4, bh * 4, mvs[p]);
    }
    m->transform8 = t8;
    int16_t lev4[16][16];
    int16_t lev8[4][64];
    int score[4] = {0, 0, 0, 0};
    if (t8) {
        for (int b8 = 0; b8 < 4; ++b8) {
            int16_t coef[64];
            const int ox = (b8 & 1) * 8, oy = (b8 >> 1) * 8;
            forward8x8(coef, src + oy * ss + ox, ss, dst + oy * ds + ox, ds);
            quantize8x8(lev8[b8], coef, qp, false);
            int16_t scan[64];
            for (int i = 0; i < 64; ++i) scan[i] = lev8[b8][zigzag8x8[i]];
            score[b8] = decimateScore(scan, 64);
        }
    } else {
        for (int b = 0; b < 16; ++b) {
            int16_t coef[16];
            forward4x4(coef, src + blockY[b] * ss + blockX[b], ss, dst + blockY[b] * ds + blockX[b], ds);
            quantize4x4(lev4[b], coef, qp, false, 0);
            int16_t scan[16];
            zigzag4(scan, lev4[b]);
            score[b >> 2] += decimateScore(scan, 16);
        }
    }
    int total = 0;
    for (int b8 = 0; b8 < 4; ++b8) {
        if (score[b8] < 4) {
            score[b8] = 0;
            if (t8) std::memset(lev8[b8], 0, sizeof(lev8[b8]));
            else std::memset(lev4[b8 * 4], 0, sizeof(lev4[0]) * 4);
        }
        total += score[b8];
    }
    if (total < 6) {
        std::memset(lev8, 0, sizeof(lev8));
        std::memset(lev4, 0, sizeof(lev4));
    }
    int cbp = 0;
    for (int b8 = 0; b8 < 4; ++b8) {
        const int ox = (b8 & 1) * 8, oy = (b8 >> 1) * 8;
        if (t8) {
            bool any = false;
            for (int i = 0; i < 64; ++i) any |= lev8[b8][i] != 0;
            if (!any) continue;
            cbp |= 1 << b8;
            for (int i = 0; i < 64; ++i) k->luma8[b8][i] = lev8[b8][zigzag8x8[i]];
            for (int i = 0; i < 4; ++i) m->nz[(oy / 4 + (i >> 1)) * 4 + ox / 4 + (i & 1)] = 1;
            int32_t dq[64];
            dequant8x8(dq, lev8[b8], qp);
            inverse8x8(dst + oy * ds + ox, ds, dq);
        } else {
            for (int s = 0; s < 4; ++s) {
                const int b = b8 * 4 + s;
                bool any = false;
                for (int i = 0; i < 16; ++i) any |= lev4[b][i] != 0;
                zigzag4(k->luma[b], lev4[b]);
                if (!any) continue;
                cbp |= 1 << b8;
                m->nz[(blockY[b] >> 2) * 4 + (blockX[b] >> 2)] = 1;
                int32_t dq[16];
                dequant4x4(dq, lev4[b], qp);
                inverse4x4(dst + blockY[b] * ds + blockX[b], ds, dq);
            }
        }
    }
    if (!cbp) m->transform8 = false;
    m->cbp = uint8_t(cbp | (codeChroma(false) << 4));
}

void MbEncoder::Work::encodeSkip(Mv mv) {
    resetState(MbPSkip, false);
    m->skip = true;
    for (int i = 0; i < 16; ++i) {
        m->mv[i][0] = int16_t(mv.x);
        m->mv[i][1] = int16_t(mv.y);
    }
    predict(0, 0, 16, 16, mv);
}

bool MbEncoder::Work::skipIsFree(Mv mv) {
    uint8_t pred[256];
    const Frame& ref = *job->ref;
    lumaMc(pred, 16, ref.luma, ref.half, mbx * 16, mby * 16, mv.x, mv.y, 16, 16);
    for (int b = 0; b < 16; ++b) {
        int16_t coef[16], lev[16];
        forward4x4(coef, src + blockY[b] * ss + blockX[b], ss, pred + blockY[b] * 16 + blockX[b], 16);
        if (quantize4x4(lev, coef, qp, false, 0)) return false;
    }
    uint8_t predC[64];
    const int mf = quantTables.mf4[qpc % 6][0];
    const int shift = 16 + qpc / 6;
    for (int p = 0; p < 2; ++p) {
        chromaMc(predC, 8, p ? ref.cr : ref.cb, mbx * 8, mby * 8, mv.x, mv.y, 8, 8);
        int dc[4];
        for (int b = 0; b < 4; ++b) {
            int16_t coef[16], lev[16];
            forward4x4(coef, srcC[p] + (b >> 1) * 4 * cs + (b & 1) * 4, cs, predC + (b >> 1) * 32 + (b & 1) * 4, 8);
            dc[b] = coef[0];
            coef[0] = 0;
            if (quantize4x4(lev, coef, qpc, false, 0)) return false;
        }
        const int t[4] = {dc[0] + dc[1] + dc[2] + dc[3], dc[0] - dc[1] + dc[2] - dc[3], dc[0] + dc[1] - dc[2] - dc[3], dc[0] - dc[1] - dc[2] + dc[3]};
        for (int i = 0; i < 4; ++i)
            if (((std::abs(t[i]) * mf + (5 << (shift - 5))) >> shift) != 0) return false;
    }
    return true;
}

void MbEncoder::Work::intraCandidates(int bestInter) {
    const bool pSlice = job->pSlice;
    int mode16 = 2;
    const int c16 = intra16Cost(mode16);
    if (pSlice && speed > 0 && c16 >= bestInter * 2) return;
    struct Option {
        int cost;
        int kind;
    };
    Option options[3];
    int count = 0;
    options[count++] = {c16, MbI16x16};
    static thread_local Snapshot snap8, snap4;
    const bool nxn = !pSlice || speed == 0 || c16 < bestInter * 3 / 2;
    if (nxn) {
        if (params.transform8) {
            options[count++] = {encodeIntra8x8(), MbI8x8};
            save(snap8);
        }
        if (speed < 2 || !params.transform8 || options[count - 1].cost > c16) {
            options[count++] = {encodeIntra4x4(), MbI4x4};
            save(snap4);
        }
    }
    for (int i = 1; i < count; ++i)
        for (int j = i; j > 0 && options[j].cost < options[j - 1].cost; --j) std::swap(options[j], options[j - 1]);
    const int tries = speed == 0 ? count : speed == 1 ? std::min(count, 2) : 1;
    for (int i = 0; i < tries; ++i) {
        const Option& o = options[i];
        if (pSlice && speed > 0 && o.cost >= bestInter + bestInter / 4) break;
        if (o.kind == MbI16x16) encodeIntra16(mode16);
        else restore(o.kind == MbI8x8 ? snap8 : snap4);
        keepIfBetter();
    }
}

void MbEncoder::Work::decide() {
    const bool pSlice = job->pSlice;
    if (pSlice) {
        resetState(MbPSkip, false);
        Mv skip;
        skipMv(ctx, *m, skip.x, skip.y);
        const bool skipInRange = skip.x >= minMv.x && skip.x <= maxMv.x && skip.y >= minMv.y && skip.y <= maxMv.y;
        if (skipInRange && skipIsFree(skip)) {
            encodeSkip(skip);
            finish();
            return;
        }
        Mv mvp;
        predictMv(ctx, *m, 0, 0, 4, 4, 0, mvp.x, mvp.y);
        Mv seeds[6];
        int seedCount = 0;
        seeds[seedCount++] = skip;
        if (ctx.left) seeds[seedCount++] = {ctx.left->mv[3][0], ctx.left->mv[3][1]};
        if (ctx.top) seeds[seedCount++] = {ctx.top->mv[12][0], ctx.top->mv[12][1]};
        if (ctx.topRight) seeds[seedCount++] = {ctx.topRight->mv[12][0], ctx.topRight->mv[12][1]};
        if (job->ref) {
            const MbState& col = job->ref->mbs[size_t(mby) * size_t(params.mbWidth) + size_t(mbx)];
            if (!col.intra) seeds[seedCount++] = {col.mv[0][0], col.mv[0][1]};
        }
        Mv mv16;
        int cost16 = search(0, 0, 16, 16, mvp, seeds, seedCount, mv16) + ((lambda * 1) >> 8);
        int bestKind = MbPL016x16;
        Mv bestMvs[4] = {mv16, mv16, mv16, mv16};
        int bestInter = cost16;
        if (speed <= 1 && cost16 > (lambda * 24 >> 8) + 64) {
            Mv mv8[4];
            int cost8 = (lambda * 6) >> 8;
            MbState saved = *m;
            for (int b8 = 0; b8 < 4; ++b8) {
                const int bx = (b8 & 1) * 2, by = (b8 >> 1) * 2;
                Mv p;
                predictMv(ctx, *m, bx, by, 2, 2, 0, p.x, p.y);
                cost8 += search(bx * 4, by * 4, 8, 8, p, &mv16, 1, mv8[b8]);
                for (int y = by; y < by + 2; ++y)
                    for (int x = bx; x < bx + 2; ++x) {
                        m->mv[y * 4 + x][0] = int16_t(mv8[b8].x);
                        m->mv[y * 4 + x][1] = int16_t(mv8[b8].y);
                    }
            }
            if (cost8 < bestInter) {
                bestInter = cost8;
                bestKind = MbP8x8;
                for (int i = 0; i < 4; ++i) bestMvs[i] = mv8[i];
            }
            if (cost8 < cost16) {
                for (int kind : {MbP16x8, MbP8x16}) {
                    *m = saved;
                    Mv mvs[2];
                    int cost = (lambda * 3) >> 8;
                    for (int p = 0; p < 2; ++p) {
                        const int bx = kind == MbP8x16 ? p * 2 : 0, by = kind == MbP16x8 ? p * 2 : 0;
                        const int bw = kind == MbP8x16 ? 2 : 4, bh = kind == MbP16x8 ? 2 : 4;
                        Mv pr;
                        predictMv(ctx, *m, bx, by, bw, bh, 0, pr.x, pr.y);
                        const Mv cand[2] = {mv8[kind == MbP16x8 ? p * 2 : p], mv8[kind == MbP16x8 ? p * 2 + 1 : p + 2]};
                        cost += search(bx * 4, by * 4, bw * 4, bh * 4, pr, cand, 2, mvs[p]);
                        for (int y = by; y < by + bh; ++y)
                            for (int x = bx; x < bx + bw; ++x) {
                                m->mv[y * 4 + x][0] = int16_t(mvs[p].x);
                                m->mv[y * 4 + x][1] = int16_t(mvs[p].y);
                            }
                    }
                    if (cost < bestInter) {
                        bestInter = cost;
                        bestKind = kind;
                        bestMvs[0] = mvs[0];
                        bestMvs[1] = mvs[1];
                    }
                }
            }
            *m = saved;
        }
        bool t8 = false;
        if (params.transform8) {
            uint8_t predL[256];
            const Frame& ref = *job->ref;
            const int parts = bestKind == MbPL016x16 ? 1 : bestKind == MbP8x8 ? 4 : 2;
            for (int p = 0; p < parts; ++p) {
                int bx = 0, by = 0, bw = 16, bh = 16;
                if (bestKind == MbP16x8) by = p * 8, bh = 8;
                else if (bestKind == MbP8x16) bx = p * 8, bw = 8;
                else if (bestKind == MbP8x8) bx = (p & 1) * 8, by = (p >> 1) * 8, bw = bh = 8;
                lumaMc(predL + by * 16 + bx, 16, ref.luma, ref.half, mbx * 16 + bx, mby * 16 + by, bestMvs[p].x, bestMvs[p].y, bw, bh);
            }
            const int s4 = satd(src, ss, predL, 16, 16, 16);
            int s8 = 0;
            for (int b8 = 0; b8 < 4; ++b8) s8 += sa8d(src + (b8 >> 1) * 8 * ss + (b8 & 1) * 8, ss, predL + (b8 >> 1) * 128 + (b8 & 1) * 8, 16);
            t8 = s8 < s4;
        }
        encodeInter(bestKind, bestMvs, t8);
        keepIfBetter();
        if (skipInRange) {
            encodeSkip(skip);
            keepIfBetter();
        }
        intraCandidates(bestInter);
        restore(best);
        if (m->kind == MbPL016x16 && m->cbp == 0 && m->mv[0][0] == skip.x && m->mv[0][1] == skip.y) {
            m->kind = MbPSkip;
            m->skip = true;
            m->transform8 = false;
            std::memset(m->mvd, 0, sizeof(m->mvd));
        }
        finish();
        return;
    }
    intraCandidates(kMaxCost);
    restore(best);
    finish();
}

void MbEncoder::encode(FrameJob& job, int mbx, int mby, int qp, const Cabac& cabac, const SliceState& slice, MbCoeffs& k) {
    Work& x = *w;
    x.k = &k;
    x.cabac = &cabac;
    x.slice = &slice;
    x.setup(job, mbx, mby, qp);
    x.decide();
}

}
