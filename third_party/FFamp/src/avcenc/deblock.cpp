#include "avcenc.h"
#include <cstdlib>

namespace absent::avc {

namespace {

void filterLuma(uint8_t* q, intptr_t across, intptr_t along, const int bs[4], int qp, int alphaOffset, int betaOffset) {
    const int indexA = clip3(0, 51, qp + alphaOffset);
    const int alpha = alphaTable[indexA];
    const int beta = betaTable[clip3(0, 51, qp + betaOffset)];
    if (!alpha || !beta) return;
    for (int k = 0; k < 16; ++k) {
        const int strength = bs[k >> 2];
        uint8_t* s = q + k * along;
        if (!strength) continue;
        const int p0 = s[-across], p1 = s[-2 * across], p2 = s[-3 * across];
        const int q0 = s[0], q1 = s[across], q2 = s[2 * across];
        if (std::abs(p0 - q0) >= alpha || std::abs(p1 - p0) >= beta || std::abs(q1 - q0) >= beta) continue;
        const int ap = std::abs(p2 - p0), aq = std::abs(q2 - q0);
        if (strength < 4) {
            const int tc0 = tc0Table[indexA][strength - 1];
            const int tc = tc0 + (ap < beta) + (aq < beta);
            const int delta = clip3(-tc, tc, (((q0 - p0) << 2) + (p1 - q1) + 4) >> 3);
            s[-across] = clip1(p0 + delta);
            s[0] = clip1(q0 - delta);
            if (ap < beta) s[-2 * across] = uint8_t(p1 + clip3(-tc0, tc0, (p2 + ((p0 + q0 + 1) >> 1) - (p1 << 1)) >> 1));
            if (aq < beta) s[across] = uint8_t(q1 + clip3(-tc0, tc0, (q2 + ((p0 + q0 + 1) >> 1) - (q1 << 1)) >> 1));
        } else {
            const int p3 = s[-4 * across], q3 = s[3 * across];
            const bool strong = std::abs(p0 - q0) < ((alpha >> 2) + 2);
            if (ap < beta && strong) {
                s[-across] = uint8_t((p2 + 2 * p1 + 2 * p0 + 2 * q0 + q1 + 4) >> 3);
                s[-2 * across] = uint8_t((p2 + p1 + p0 + q0 + 2) >> 2);
                s[-3 * across] = uint8_t((2 * p3 + 3 * p2 + p1 + p0 + q0 + 4) >> 3);
            } else {
                s[-across] = uint8_t((2 * p1 + p0 + q1 + 2) >> 2);
            }
            if (aq < beta && strong) {
                s[0] = uint8_t((p1 + 2 * p0 + 2 * q0 + 2 * q1 + q2 + 4) >> 3);
                s[across] = uint8_t((p0 + q0 + q1 + q2 + 2) >> 2);
                s[2 * across] = uint8_t((2 * q3 + 3 * q2 + q1 + q0 + p0 + 4) >> 3);
            } else {
                s[0] = uint8_t((2 * q1 + q0 + p1 + 2) >> 2);
            }
        }
    }
}

void filterChroma(uint8_t* q, intptr_t across, intptr_t along, const int bs[4], int qp, int alphaOffset, int betaOffset) {
    const int indexA = clip3(0, 51, qp + alphaOffset);
    const int alpha = alphaTable[indexA];
    const int beta = betaTable[clip3(0, 51, qp + betaOffset)];
    if (!alpha || !beta) return;
    for (int k = 0; k < 8; ++k) {
        const int strength = bs[k >> 1];
        uint8_t* s = q + k * along;
        if (!strength) continue;
        const int p0 = s[-across], p1 = s[-2 * across];
        const int q0 = s[0], q1 = s[across];
        if (std::abs(p0 - q0) >= alpha || std::abs(p1 - p0) >= beta || std::abs(q1 - q0) >= beta) continue;
        if (strength < 4) {
            const int tc = tc0Table[indexA][strength - 1] + 1;
            const int delta = clip3(-tc, tc, (((q0 - p0) << 2) + (p1 - q1) + 4) >> 3);
            s[-across] = clip1(p0 + delta);
            s[0] = clip1(q0 - delta);
        } else {
            s[-across] = uint8_t((2 * p1 + p0 + q1 + 2) >> 2);
            s[0] = uint8_t((2 * q1 + q0 + p1 + 2) >> 2);
        }
    }
}

int motionStrength(const MbState& p, int pb, const MbState& q, int qb) {
    if (p.ref[((pb >> 3) << 1) | ((pb & 3) >> 1)] != q.ref[((qb >> 3) << 1) | ((qb & 3) >> 1)]) return 1;
    if (std::abs(p.mv[pb][0] - q.mv[qb][0]) >= 4 || std::abs(p.mv[pb][1] - q.mv[qb][1]) >= 4) return 1;
    return 0;
}

int strength(const MbState& p, int pb, const MbState& q, int qb, bool mbEdge) {
    if (p.intra || q.intra) return mbEdge ? 4 : 3;
    if (p.nz[pb] || q.nz[qb]) return 2;
    return motionStrength(p, pb, q, qb);
}

}

void deblockRow(Frame& frame, int row, int mbWidth, int alphaOffset, int betaOffset) {
    for (int mx = 0; mx < mbWidth; ++mx) {
        const MbState& cur = frame.mbs[size_t(row) * size_t(mbWidth) + size_t(mx)];
        const MbState* left = mx > 0 ? &cur - 1 : nullptr;
        const MbState* top = row > 0 ? &cur - mbWidth : nullptr;
        uint8_t* y = frame.luma.at(mx * 16, row * 16);
        uint8_t* u = frame.cb.at(mx * 8, row * 8);
        uint8_t* v = frame.cr.at(mx * 8, row * 8);
        const intptr_t ls = frame.luma.stride, cs = frame.cb.stride;
        const int qp = cur.qp;
        const int cqp = chromaQp[qp];
        int vbs[4][4], hbs[4][4];
        for (int e = 0; e < 4; ++e) {
            for (int k = 0; k < 4; ++k) {
                vbs[e][k] = 0;
                hbs[e][k] = 0;
                if (e == 0) {
                    if (left) vbs[0][k] = strength(*left, k * 4 + 3, cur, k * 4, true);
                    if (top) hbs[0][k] = strength(*top, 12 + k, cur, k, true);
                } else if (!cur.transform8 || e == 2) {
                    vbs[e][k] = strength(cur, k * 4 + e - 1, cur, k * 4 + e, false);
                    hbs[e][k] = strength(cur, (e - 1) * 4 + k, cur, e * 4 + k, false);
                }
            }
        }
        if (left) filterLuma(y, 1, ls, vbs[0], (left->qp + qp + 1) >> 1, alphaOffset, betaOffset);
        for (int e = 1; e < 4; ++e)
            if (!cur.transform8 || e == 2) filterLuma(y + 4 * e, 1, ls, vbs[e], qp, alphaOffset, betaOffset);
        if (top) filterLuma(y, ls, 1, hbs[0], (top->qp + qp + 1) >> 1, alphaOffset, betaOffset);
        for (int e = 1; e < 4; ++e)
            if (!cur.transform8 || e == 2) filterLuma(y + 4 * e * ls, ls, 1, hbs[e], qp, alphaOffset, betaOffset);
        for (uint8_t* c : {u, v}) {
            if (left) filterChroma(c, 1, cs, vbs[0], (chromaQp[left->qp] + cqp + 1) >> 1, alphaOffset, betaOffset);
            filterChroma(c + 4, 1, cs, vbs[2], cqp, alphaOffset, betaOffset);
            if (top) filterChroma(c, cs, 1, hbs[0], (chromaQp[top->qp] + cqp + 1) >> 1, alphaOffset, betaOffset);
            filterChroma(c + 4 * cs, cs, 1, hbs[2], cqp, alphaOffset, betaOffset);
        }
    }
}

}
