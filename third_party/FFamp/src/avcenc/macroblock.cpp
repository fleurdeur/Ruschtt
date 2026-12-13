#include "macroblock.h"
#include <algorithm>
#include <cstdlib>

namespace absent::avc {

namespace {

Neighbour fromMb(const MbState* mb, int bx, int by) {
    Neighbour n;
    if (!mb) return n;
    n.available = true;
    if (mb->intra) return n;
    n.ref = mb->ref[(by >> 1) * 2 + (bx >> 1)];
    n.mvx = mb->mv[by * 4 + bx][0];
    n.mvy = mb->mv[by * 4 + bx][1];
    return n;
}

int median3(int a, int b, int c) { return std::max(std::min(a, b), std::min(std::max(a, b), c)); }

}

Neighbour neighbourBlock(const MbContext& ctx, const MbState& cur, int bx, int by, bool) {
    if (by < 0) {
        if (bx < 0) return fromMb(ctx.topLeft, 3, 3);
        if (bx <= 3) return fromMb(ctx.top, bx, 3);
        return fromMb(ctx.topRight, 0, 3);
    }
    if (bx < 0) return fromMb(ctx.left, 3, by);
    if (bx <= 3) return fromMb(&cur, bx, by);
    return Neighbour{};
}

void predictMv(const MbContext& ctx, const MbState& cur, int bx, int by, int bw, int bh, int ref, int& px, int& py) {
    Neighbour a = neighbourBlock(ctx, cur, bx - 1, by, true);
    Neighbour b = neighbourBlock(ctx, cur, bx, by - 1, true);
    Neighbour c = neighbourBlock(ctx, cur, bx + bw, by - 1, true);
    if (!c.available) c = neighbourBlock(ctx, cur, bx - 1, by - 1, true);
    if (bw == 4 && bh == 2) {
        if (by == 0 && b.ref == ref) { px = b.mvx; py = b.mvy; return; }
        if (by == 2 && a.ref == ref) { px = a.mvx; py = a.mvy; return; }
    }
    if (bw == 2 && bh == 4) {
        if (bx == 0 && a.ref == ref) { px = a.mvx; py = a.mvy; return; }
        if (bx == 2 && c.ref == ref) { px = c.mvx; py = c.mvy; return; }
    }
    if (!b.available && !c.available && a.available) {
        b = a;
        c = a;
    }
    const int matches = (a.ref == ref) + (b.ref == ref) + (c.ref == ref);
    if (matches == 1) {
        const Neighbour& n = a.ref == ref ? a : b.ref == ref ? b : c;
        px = n.mvx;
        py = n.mvy;
        return;
    }
    px = median3(a.mvx, b.mvx, c.mvx);
    py = median3(a.mvy, b.mvy, c.mvy);
}

void skipMv(const MbContext& ctx, const MbState& cur, int& px, int& py) {
    const Neighbour a = neighbourBlock(ctx, cur, -1, 0, true);
    const Neighbour b = neighbourBlock(ctx, cur, 0, -1, true);
    if (!a.available || !b.available || (a.ref == 0 && !a.mvx && !a.mvy) || (b.ref == 0 && !b.mvx && !b.mvy)) {
        px = py = 0;
        return;
    }
    predictMv(ctx, cur, 0, 0, 4, 4, 0, px, py);
}

int quantize4x4(int16_t* levels, const int16_t* coef, int qp, bool intra, int) {
    const int shift = 15 + qp / 6;
    return kernels.quant(levels, coef, quantTables.mf4[qp % 6], (intra ? 11 : 5) << (shift - 5), shift, 16);
}

int quantize8x8(int16_t* levels, const int16_t* coef, int qp, bool intra) {
    const int shift = 16 + qp / 6;
    return kernels.quant(levels, coef, quantTables.mf8[qp % 6], (intra ? 11 : 5) << (shift - 5), shift, 64);
}

void dequant4x4(int32_t* d, const int16_t* levels, int qp) {
    const int m = qp % 6, k = qp / 6;
    for (int i = 0; i < 16; ++i) d[i] = (levels[i] * quantTables.v4[m][i]) << k;
}

void dequant8x8(int32_t* d, const int16_t* levels, int qp) {
    const int m = qp % 6, k = qp / 6;
    for (int i = 0; i < 64; ++i) {
        const int scale = 16 * quantTables.v8[m][i];
        d[i] = qp >= 36 ? (levels[i] * scale) << (k - 6) : (levels[i] * scale + (1 << (5 - k))) >> (6 - k);
    }
}

namespace {

constexpr int cbfOffset[5] = {0, 4, 8, 12, 16};
constexpr int sigOffset[5] = {0, 15, 29, 44, 47};
constexpr int absOffset[5] = {0, 10, 20, 30, 39};

template <class C>
void expGolombBypass(C& c, int value, int k) {
    while (value >= (1 << k)) {
        c.bypass(1);
        value -= 1 << k;
        ++k;
    }
    c.bypass(0);
    while (k--) c.bypass((value >> k) & 1);
}

template <class C>
void residualBlock(C& c, const int16_t* levels, int count, int cat, int cbfInc) {
    int last = -1;
    for (int i = count - 1; i >= 0; --i)
        if (levels[i]) {
            last = i;
            break;
        }
    if (cat != 5) {
        c.decision(85 + cbfOffset[cat] + cbfInc, last >= 0);
        if (last < 0) return;
    }
    const int sigBase = cat == 5 ? 402 : 105 + sigOffset[cat];
    const int lastBase = cat == 5 ? 417 : 166 + sigOffset[cat];
    for (int i = 0; i < count - 1; ++i) {
        const int sctx = cat == 5 ? sig8x8Frame[i] : cat == 3 ? std::min(i, 2) : i;
        const int lctx = cat == 5 ? last8x8[i] : sctx;
        const int sig = levels[i] != 0;
        c.decision(sigBase + sctx, sig);
        if (sig) {
            c.decision(lastBase + lctx, i == last);
            if (i == last) break;
        }
    }
    const int absBase = cat == 5 ? 426 : 227 + absOffset[cat];
    int eq1 = 0, gt1 = 0;
    for (int i = last; i >= 0; --i) {
        if (!levels[i]) continue;
        const int a = std::abs(levels[i]) - 1;
        c.decision(absBase + (gt1 ? 0 : std::min(4, 1 + eq1)), a > 0);
        if (a > 0) {
            const int inc = absBase + 5 + std::min(4 - (cat == 3 ? 1 : 0), gt1);
            const int prefix = std::min(a, 14);
            for (int k = 1; k < prefix; ++k) c.decision(inc, 1);
            if (a < 14) c.decision(inc, 0);
            else expGolombBypass(c, a - 14, 0);
            ++gt1;
        } else {
            ++eq1;
        }
        c.bypass(levels[i] < 0);
    }
}

template <class C>
void mvdComponent(C& c, int base, int inc, int value) {
    const int a = std::abs(value);
    c.decision(base + inc, a > 0);
    if (a > 0) {
        const int prefix = std::min(a, 9);
        static constexpr int binCtx[9] = {0, 3, 4, 5, 6, 6, 6, 6, 6};
        for (int k = 1; k < prefix; ++k) c.decision(base + binCtx[k], 1);
        if (a < 9) c.decision(base + binCtx[std::min(prefix, 8)], 0);
        else expGolombBypass(c, a - 9, 3);
        c.bypass(value < 0);
    }
}

int lumaNz(const MbContext& ctx, const MbState& m, int x4, int y4, bool left) {
    if (left) {
        if (x4 > 0) return m.nz[y4 * 4 + x4 - 1];
        if (!ctx.left) return m.intra ? 1 : 0;
        return ctx.left->nz[y4 * 4 + 3];
    }
    if (y4 > 0) return m.nz[(y4 - 1) * 4 + x4];
    if (!ctx.top) return m.intra ? 1 : 0;
    return ctx.top->nz[12 + x4];
}

int chromaNz(const MbContext& ctx, const MbState& m, int plane, int cx, int cy, bool left) {
    if (left) {
        if (cx > 0) return m.nzChroma[plane][cy * 2];
        if (!ctx.left) return m.intra ? 1 : 0;
        return ctx.left->nzChroma[plane][cy * 2 + 1];
    }
    if (cy > 0) return m.nzChroma[plane][cx];
    if (!ctx.top) return m.intra ? 1 : 0;
    return ctx.top->nzChroma[plane][2 + cx];
}

int dcCond(const MbState* n, const MbState& m, int bit) {
    if (!n) return m.intra ? 1 : 0;
    if (bit == 0) return n->kind == MbI16x16 ? (n->dcFlags & 1) : 0;
    if (n->skip || !(n->cbp >> 4)) return 0;
    return (n->dcFlags >> bit) & 1;
}

int cbpLumaCond(const MbState* n, int bit) {
    if (!n) return 0;
    if (n->skip) return 1;
    return ((n->cbp >> bit) & 1) ? 0 : 1;
}

template <class C>
void writeIntraModes(C& c, const MbContext& ctx, const MbState& m, bool eight) {
    for (int b = 0; b < 16; b += eight ? 4 : 1) {
        const int x4 = blockX[b] >> 2, y4 = blockY[b] >> 2;
        const int raster = y4 * 4 + x4;
        int modeA = -1, modeB = -1;
        if (x4 > 0) modeA = m.intraModes[raster - 1];
        else if (ctx.left) modeA = ctx.left->intraModes[raster + 3];
        if (y4 > 0) modeB = m.intraModes[raster - 4];
        else if (ctx.top) modeB = ctx.top->intraModes[raster + 12];
        const int predicted = (modeA < 0 || modeB < 0) ? 2 : std::min(modeA, modeB);
        const int mode = m.intraModes[raster];
        if (mode == predicted) {
            c.decision(68, 1);
        } else {
            c.decision(68, 0);
            const int rem = mode < predicted ? mode : mode - 1;
            c.decision(69, rem & 1);
            c.decision(69, (rem >> 1) & 1);
            c.decision(69, (rem >> 2) & 1);
        }
    }
}

template <class C>
void writeChromaMode(C& c, const MbContext& ctx, const MbState& m) {
    auto cond = [](const MbState* n) { return n && n->intra && n->chromaMode != 0 ? 1 : 0; };
    const int mode = m.chromaMode;
    c.decision(64 + cond(ctx.left) + cond(ctx.top), mode > 0);
    if (mode > 0) {
        c.decision(67, mode > 1);
        if (mode > 1) c.decision(67, mode > 2);
    }
}

}

template <class C>
void writeMacroblock(C& c, const MbContext& ctx, const MbState& m, const MbCoeffs& k, bool pSlice, SliceState& slice, bool transform8Allowed) {
    if (pSlice) {
        const int inc = (ctx.left && !ctx.left->skip) + (ctx.top && !ctx.top->skip);
        c.decision(11 + inc, m.skip);
        if (m.skip) {
            slice.lastCoded = false;
            slice.lastDelta = 0;
            return;
        }
    }
    const int cbpLuma = m.cbp & 15, cbpChroma = m.cbp >> 4;
    if (m.intra) {
        if (pSlice) {
            c.decision(14, 1);
            c.decision(17, m.kind != MbI4x4 && m.kind != MbI8x8);
        } else {
            auto cond = [](const MbState* n) { return n && n->kind != MbI4x4 && n->kind != MbI8x8 ? 1 : 0; };
            c.decision(3 + cond(ctx.left) + cond(ctx.top), m.kind != MbI4x4 && m.kind != MbI8x8);
        }
        if (m.kind == MbI16x16) {
            c.terminate(0);
            const int mode = m.intra16Mode;
            if (!pSlice) {
                c.decision(6, cbpLuma != 0);
                c.decision(7, cbpChroma != 0);
                if (cbpChroma) c.decision(8, cbpChroma == 2);
                c.decision(9, mode >> 1);
                c.decision(10, mode & 1);
            } else {
                c.decision(18, cbpLuma != 0);
                c.decision(19, cbpChroma != 0);
                if (cbpChroma) c.decision(19, cbpChroma == 2);
                c.decision(20, mode >> 1);
                c.decision(20, mode & 1);
            }
        }
    } else if (m.kind == MbPL016x16) {
        c.decision(14, 0);
        c.decision(15, 0);
        c.decision(16, 0);
    } else if (m.kind == MbP16x8) {
        c.decision(14, 0);
        c.decision(15, 1);
        c.decision(17, 1);
    } else if (m.kind == MbP8x16) {
        c.decision(14, 0);
        c.decision(15, 1);
        c.decision(17, 0);
    } else {
        c.decision(14, 0);
        c.decision(15, 0);
        c.decision(16, 1);
    }
    if (m.kind == MbI4x4 || m.kind == MbI8x8) {
        if (transform8Allowed) {
            const int inc = (ctx.left && ctx.left->transform8) + (ctx.top && ctx.top->transform8);
            c.decision(399 + inc, m.kind == MbI8x8);
        }
        writeIntraModes(c, ctx, m, m.kind == MbI8x8);
        writeChromaMode(c, ctx, m);
    } else if (m.kind == MbI16x16) {
        writeChromaMode(c, ctx, m);
    } else {
        const int parts = m.kind == MbPL016x16 ? 1 : m.kind == MbP8x8 ? 4 : 2;
        if (m.kind == MbP8x8)
            for (int i = 0; i < 4; ++i) c.decision(21, 1);
        for (int p = 0; p < parts; ++p) {
            const int bx = (m.kind == MbP8x16 || m.kind == MbP8x8) ? (p & 1) * 2 : 0;
            const int by = m.kind == MbP16x8 ? p * 2 : m.kind == MbP8x8 ? (p >> 1) * 2 : 0;
            const int raster = by * 4 + bx;
            for (int comp = 0; comp < 2; ++comp) {
                int sa = 0, sb = 0;
                if (bx > 0) sa = m.mvd[raster - 1][comp];
                else if (ctx.left && !ctx.left->skip && !ctx.left->intra) sa = ctx.left->mvd[raster + 3][comp];
                if (by > 0) sb = m.mvd[raster - 4][comp];
                else if (ctx.top && !ctx.top->skip && !ctx.top->intra) sb = ctx.top->mvd[raster + 12][comp];
                const int sum = sa + sb;
                const int inc = (sa > 32 || sb > 32 || sum > 32) ? 2 : sum > 2 ? 1 : 0;
                mvdComponent(c, comp ? 47 : 40, inc, k.mvd[p][comp]);
            }
        }
    }
    if (m.kind != MbI16x16) {
        for (int b8 = 0; b8 < 4; ++b8) {
            int condA, condB;
            if (b8 & 1) condA = ((m.cbp >> (b8 - 1)) & 1) ? 0 : 1;
            else condA = cbpLumaCond(ctx.left, b8 + 1);
            if (b8 & 2) condB = ((m.cbp >> (b8 - 2)) & 1) ? 0 : 1;
            else condB = cbpLumaCond(ctx.top, b8 + 2);
            c.decision(73 + condA + 2 * condB, (cbpLuma >> b8) & 1);
        }
        auto chromaCond = [](const MbState* n, int bin) {
            if (!n || n->skip) return 0;
            const int cc = n->cbp >> 4;
            return bin == 0 ? (cc != 0 ? 1 : 0) : (cc == 2 ? 1 : 0);
        };
        c.decision(77 + chromaCond(ctx.left, 0) + 2 * chromaCond(ctx.top, 0), cbpChroma != 0);
        if (cbpChroma) c.decision(81 + chromaCond(ctx.left, 1) + 2 * chromaCond(ctx.top, 1), cbpChroma == 2);
        if (cbpLuma && transform8Allowed && !m.intra) {
            const int inc = (ctx.left && ctx.left->transform8) + (ctx.top && ctx.top->transform8);
            c.decision(399 + inc, m.transform8);
        }
    }
    if (!m.cbp && m.kind != MbI16x16) {
        slice.lastCoded = false;
        slice.lastDelta = 0;
        return;
    }
    {
        const int delta = m.qpDelta;
        const int mapped = delta > 0 ? 2 * delta - 1 : -2 * delta;
        const int inc = (slice.lastCoded && slice.lastDelta != 0) ? 1 : 0;
        c.decision(60 + inc, mapped > 0);
        if (mapped > 0) {
            for (int i = 1; i < mapped; ++i) c.decision(i == 1 ? 62 : 63, 1);
            c.decision(mapped == 1 ? 62 : 63, 0);
        }
        slice.lastCoded = true;
        slice.lastDelta = delta;
    }
    if (m.kind == MbI16x16) {
        const int inc = dcCond(ctx.left, m, 0) + 2 * dcCond(ctx.top, m, 0);
        residualBlock(c, k.lumaDc, 16, 0, inc);
        if (cbpLuma) {
            for (int b = 0; b < 16; ++b) {
                const int x4 = blockX[b] >> 2, y4 = blockY[b] >> 2;
                const int inc2 = lumaNz(ctx, m, x4, y4, true) + 2 * lumaNz(ctx, m, x4, y4, false);
                residualBlock(c, k.luma[b] + 1, 15, 1, inc2);
            }
        }
    } else {
        for (int b8 = 0; b8 < 4; ++b8) {
            if (!((cbpLuma >> b8) & 1)) continue;
            if (m.transform8) {
                residualBlock(c, k.luma8[b8], 64, 5, 0);
            } else {
                for (int s = 0; s < 4; ++s) {
                    const int b = b8 * 4 + s;
                    const int x4 = blockX[b] >> 2, y4 = blockY[b] >> 2;
                    const int inc = lumaNz(ctx, m, x4, y4, true) + 2 * lumaNz(ctx, m, x4, y4, false);
                    residualBlock(c, k.luma[b], 16, 2, inc);
                }
            }
        }
    }
    if (cbpChroma) {
        for (int p = 0; p < 2; ++p) {
            const int inc = dcCond(ctx.left, m, 1 + p) + 2 * dcCond(ctx.top, m, 1 + p);
            residualBlock(c, k.chromaDc[p], 4, 3, inc);
        }
        if (cbpChroma == 2) {
            for (int p = 0; p < 2; ++p) {
                for (int b = 0; b < 4; ++b) {
                    const int cx = b & 1, cy = b >> 1;
                    const int inc = chromaNz(ctx, m, p, cx, cy, true) + 2 * chromaNz(ctx, m, p, cx, cy, false);
                    residualBlock(c, k.chromaAc[p][b], 15, 4, inc);
                }
            }
        }
    }
}

template void writeMacroblock<Cabac>(Cabac&, const MbContext&, const MbState&, const MbCoeffs&, bool, SliceState&, bool);
template void writeMacroblock<CabacCost>(CabacCost&, const MbContext&, const MbState&, const MbCoeffs&, bool, SliceState&, bool);

}
