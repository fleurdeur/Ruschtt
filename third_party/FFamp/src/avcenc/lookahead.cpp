#include "macroblock.h"
#include <algorithm>
#include <cmath>
#include <cstdlib>

namespace absent::avc {

void buildLowres(const Source& src, Lowres& low, int mbWidth, int mbHeight) {
    if (!low.luma.origin) {
        low.luma.make(mbWidth * 8, mbHeight * 8, 16);
        low.intra.assign(size_t(mbWidth) * size_t(mbHeight), 0);
        low.inter.assign(size_t(mbWidth) * size_t(mbHeight), 0);
        low.mv.assign(size_t(mbWidth) * size_t(mbHeight) * 2, 0);
        low.rowCost.assign(size_t(mbHeight), 0);
        low.rowIntra.assign(size_t(mbHeight), 0);
    }
    for (int y = 0; y < low.luma.height; ++y) {
        const uint8_t* a = src.luma.at(0, 2 * y);
        const uint8_t* b = a + src.luma.stride;
        uint8_t* o = low.luma.at(0, y);
        for (int x = 0; x < low.luma.width; ++x) o[x] = uint8_t((a[2 * x] + a[2 * x + 1] + b[2 * x] + b[2 * x + 1] + 2) >> 2);
    }
    low.luma.extendRows(0, low.luma.height);
}

void analyseLowres(Lowres& cur, const Lowres* prev, int mbWidth, int mbHeight) {
    const Plane& p = cur.luma;
    const int s = p.stride;
    cur.intraSum = 0;
    cur.interSum = 0;
    std::fill(cur.rowCost.begin(), cur.rowCost.end(), 0);
    std::fill(cur.rowIntra.begin(), cur.rowIntra.end(), 0);
    for (int by = 0; by < mbHeight; ++by) {
        for (int bx = 0; bx < mbWidth; ++bx) {
            const size_t index = size_t(by) * size_t(mbWidth) + size_t(bx);
            const uint8_t* blk = p.at(bx * 8, by * 8);
            uint8_t pred[64];
            int best = 0x7FFFFFFF;
            const bool hasTop = by > 0, hasLeft = bx > 0;
            {
                int sum = 0, count = 0;
                if (hasTop) for (int i = 0; i < 8; ++i) sum += blk[i - s], ++count;
                if (hasLeft) for (int i = 0; i < 8; ++i) sum += blk[i * s - 1], ++count;
                const int dc = count ? (sum + count / 2) / count : 128;
                std::memset(pred, dc, 64);
                best = std::min(best, satd(blk, s, pred, 8, 8, 8));
            }
            if (hasTop) {
                for (int y = 0; y < 8; ++y) std::memcpy(pred + y * 8, blk - s, 8);
                best = std::min(best, satd(blk, s, pred, 8, 8, 8));
            }
            if (hasLeft) {
                for (int y = 0; y < 8; ++y) std::memset(pred + y * 8, blk[y * s - 1], 8);
                best = std::min(best, satd(blk, s, pred, 8, 8, 8));
            }
            const int intra = best + 24;
            int inter = intra;
            int bestX = 0, bestY = 0;
            if (prev) {
                const Plane& r = prev->luma;
                const int rs = r.stride;
                const uint8_t* rb = r.at(bx * 8, by * 8);
                const int lim = 12;
                const int minX = std::max(-lim - bx * 8, -16), maxX = std::min(p.width + lim - 8 - bx * 8, 16);
                const int minY = std::max(-lim - by * 8, -16), maxY = std::min(p.height + lim - 8 - by * 8, 16);
                int bestCost = 0x7FFFFFFF;
                auto tryMv = [&](int mx, int my) {
                    if (mx < minX || mx > maxX || my < minY || my > maxY) return false;
                    const int c = sad(blk, s, rb + my * rs + mx, rs, 8, 8) + 2 * (std::abs(mx) + std::abs(my));
                    if (c < bestCost) {
                        bestCost = c;
                        bestX = mx;
                        bestY = my;
                        return true;
                    }
                    return false;
                };
                tryMv(0, 0);
                if (bx > 0) tryMv(cur.mv[(index - 1) * 2], cur.mv[(index - 1) * 2 + 1]);
                if (by > 0) tryMv(cur.mv[(index - mbWidth) * 2], cur.mv[(index - mbWidth) * 2 + 1]);
                tryMv(prev->mv[index * 2], prev->mv[index * 2 + 1]);
                for (int iter = 0; iter < 8; ++iter) {
                    const int cx = bestX, cy = bestY;
                    bool moved = false;
                    moved |= tryMv(cx - 1, cy);
                    moved |= tryMv(cx + 1, cy);
                    moved |= tryMv(cx, cy - 1);
                    moved |= tryMv(cx, cy + 1);
                    if (!moved) break;
                }
                inter = satd(blk, s, rb + bestY * rs + bestX, rs, 8, 8) + 2 * (std::abs(bestX) + std::abs(bestY)) + 4;
            }
            cur.mv[index * 2] = int16_t(bestX);
            cur.mv[index * 2 + 1] = int16_t(bestY);
            cur.intra[index] = intra;
            cur.inter[index] = std::min(intra, inter);
            cur.intraSum += intra;
            cur.interSum += std::min(intra, inter);
            cur.rowCost[size_t(by)] += std::min(intra, inter);
            cur.rowIntra[size_t(by)] += intra;
        }
    }
}

}

namespace absent::avc {

void macroblockTree(const std::vector<const Lowres*>& frames, const std::vector<bool>& intra, int mbWidth, int mbHeight, double strength, std::vector<int8_t>& offsets) {
    const size_t count = size_t(mbWidth) * size_t(mbHeight);
    offsets.assign(count, 0);
    if (frames.size() < 2) return;
    std::vector<float> inherited(count, 0.0f), next(count, 0.0f);
    for (size_t j = frames.size() - 1; j >= 1; --j) {
        std::fill(next.begin(), next.end(), 0.0f);
        if (!intra[j]) {
            const Lowres& f = *frames[j];
            for (int by = 0; by < mbHeight; ++by) {
                for (int bx = 0; bx < mbWidth; ++bx) {
                    const size_t i = size_t(by) * size_t(mbWidth) + size_t(bx);
                    const float intraCost = float(std::max(f.intra[i], 1));
                    const float interCost = float(std::min(f.inter[i], f.intra[i]));
                    const float amount = (intraCost + inherited[i]) * (1.0f - interCost / intraCost);
                    if (amount <= 0) continue;
                    const int x = bx * 8 + f.mv[i * 2], y = by * 8 + f.mv[i * 2 + 1];
                    const int ix = x >> 3, iy = y >> 3, fx = x & 7, fy = y & 7;
                    const float w[4] = {float((8 - fx) * (8 - fy)), float(fx * (8 - fy)), float((8 - fx) * fy), float(fx * fy)};
                    for (int k = 0; k < 4; ++k) {
                        const int tx = ix + (k & 1), ty = iy + (k >> 1);
                        if (tx < 0 || ty < 0 || tx >= mbWidth || ty >= mbHeight || w[k] == 0) continue;
                        next[size_t(ty) * size_t(mbWidth) + size_t(tx)] += amount * w[k] / 64.0f;
                    }
                }
            }
        }
        inherited.swap(next);
    }
    const Lowres& first = *frames[0];
    for (size_t i = 0; i < count; ++i) {
        const double intraCost = std::max(first.intra[i], 1);
        const double offset = -strength * std::log2(1.0 + inherited[i] / intraCost);
        offsets[i] = int8_t(std::clamp<long>(std::lround(offset), -15, 0));
    }
}

}
