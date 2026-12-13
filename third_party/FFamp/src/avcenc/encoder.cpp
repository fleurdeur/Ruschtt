#include "macroblock.h"
#include "nal.h"
#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <deque>
#include <iterator>
#include <thread>

namespace absent::avc {

void Frame::make(int mbWidth, int mbHeight) {
    luma.make(mbWidth * 16, mbHeight * 16, 32);
    cb.make(mbWidth * 8, mbHeight * 8, 16);
    cr.make(mbWidth * 8, mbHeight * 8, 16);
    for (Plane& h : half) h.make(mbWidth * 16, mbHeight * 16, 32);
    mbs.assign(size_t(mbWidth) * size_t(mbHeight), MbState{});
}

void Frame::publish(int rows) {
    {
        std::lock_guard<std::mutex> hold(lock);
        readyRows.store(rows);
    }
    moved.notify_all();
}

void Frame::waitRows(int rows) {
    if (readyRows.load() >= rows) return;
    std::unique_lock<std::mutex> hold(lock);
    moved.wait(hold, [&] { return readyRows.load() >= rows; });
}

void Source::make(int mbWidth, int mbHeight) {
    luma.make(mbWidth * 16, mbHeight * 16, 0);
    cb.make(mbWidth * 8, mbHeight * 8, 0);
    cr.make(mbWidth * 8, mbHeight * 8, 0);
}


namespace {


double qscaleOf(double qp) { return 0.85 * std::pow(2.0, (qp - 12.0) / 6.0); }

int qpOf(double qscale) { return int(std::lround(12.0 + 6.0 * std::log2(std::max(qscale, 1e-6) / 0.85))); }

struct RcFrame {
    bool intra = false;
    double cplx = 1;
    double blur = 1;
    double duration = 1.0 / 30;
};

struct RateModel {
    double logCoeff = 0;
    double power = 1.0;
    double xs[12] = {};
    double ys[12] = {};
    double ws[12] = {};
    int count = 0;

    double bits(double cplx, double qscale) const { return std::exp(logCoeff) * cplx / std::pow(qscale, power); }

    void add(double qscale, double cplx, double observed) {
        for (int i = 11; i > 0; --i) {
            xs[i] = xs[i - 1];
            ys[i] = ys[i - 1];
            ws[i] = ws[i - 1] * 0.75;
        }
        xs[0] = std::log(qscale);
        ys[0] = std::log(std::max(observed, 1.0) / std::max(cplx, 1.0));
        ws[0] = 1;
        count = std::min(count + 1, 12);
        double sw = 0, sx = 0, sy = 0;
        for (int i = 0; i < count; ++i) {
            sw += ws[i];
            sx += ws[i] * xs[i];
            sy += ws[i] * ys[i];
        }
        const double mx = sx / sw, my = sy / sw;
        double vxx = 0, vxy = 0;
        for (int i = 0; i < count; ++i) {
            vxx += ws[i] * (xs[i] - mx) * (xs[i] - mx);
            vxy += ws[i] * (xs[i] - mx) * (ys[i] - my);
        }
        if (count >= 4 && vxx / sw > 0.06) power = std::clamp(-vxy / vxx, 0.6, 2.0);
        logCoeff = my + power * mx;
    }
};

struct RateControl {
    double bitrate = 0;
    double buffer = 0;
    double fill = 0;
    RateModel model[2];
    double committedBits = 0;
    double committedTime = 0;
    double overhead = 0;
    bool allIntra = false;
    int qpMin = 4;
    int lastP = -1;
    int committedP = -1;
    int lastI = -1;
    int64_t underflows = 0;
    double lowestFill = 0;

    void open(int bits, int mbCount, int keyInterval) {
        bitrate = bits;
        buffer = 2.0 * bits;
        fill = 0.9 * buffer;
        lowestFill = fill;
        overhead = 48 + 0.2 * mbCount;
        allIntra = keyInterval <= 1;
        model[0].logCoeff = std::log(1.2);
        model[1].logCoeff = std::log(0.8);
        model[0].power = 1.15;
        model[1].power = 0.8;
    }

    double weightOf(const RcFrame& f) const {
        const double w = std::pow(std::max(f.blur, 16.0), 0.4);
        return f.intra && !allIntra ? w / 1.4 : w;
    }

    double predict(const RcFrame& f, double qscale) const { return model[f.intra ? 1 : 0].bits(f.cplx, qscale) + overhead; }

    double windowBits(const std::vector<RcFrame>& window, double k) const {
        double total = 0;
        for (const RcFrame& f : window) total += predict(f, std::clamp(k * weightOf(f), qscaleOf(qpMin), qscaleOf(51)));
        return total;
    }

    double spread = 1.0;
    mutable double lastError = 0, lastBudget = 0, lastK = 0, lastSpan = 0;
    int pick(const std::vector<RcFrame>& window, double inflightBits, double inflightTime, double& predicted, double& cap) const {
        const double error = committedBits + inflightBits - bitrate * (committedTime + inflightTime);
        double span = 0;
        for (const RcFrame& f : window) span += f.duration;
        const double budget = std::max(bitrate * span - error * span / std::max(span, spread), 0.1 * bitrate * span);
        double lo = std::log(qscaleOf(qpMin)) - 8, hi = std::log(qscaleOf(51)) + 4;
        for (int iter = 0; iter < 50; ++iter) {
            const double mid = 0.5 * (lo + hi);
            if (windowBits(window, std::exp(mid)) > budget) lo = mid;
            else hi = mid;
        }
        double k = std::exp(hi);
        lastError = error;
        lastBudget = budget;
        lastK = k;
        lastSpan = span;
        const double fillNow = std::min(buffer, fill - inflightBits + bitrate * inflightTime);
        for (int iter = 0; iter < 60; ++iter) {
            double level = fillNow, lowest = fillNow;
            for (const RcFrame& f : window) {
                level -= predict(f, std::clamp(k * weightOf(f), qscaleOf(qpMin), qscaleOf(51)));
                lowest = std::min(lowest, level);
                level = std::min(buffer, level + bitrate * f.duration);
            }
            if (lowest >= 0.2 * buffer || k * weightOf(window[0]) > qscaleOf(51)) break;
            k *= 1.08;
        }
        int qp = std::clamp(qpOf(k * weightOf(window[0])), qpMin, 51);
        const bool intra = window[0].intra;
        const bool settled = model[0].count >= 4;
        if (!intra && lastP >= 0) qp = std::clamp(qp, lastP - (settled ? 2 : 4), lastP + (settled ? 2 : 4));
        if (intra && lastP >= 0 && !allIntra) qp = std::clamp(qp, lastP - 8, lastP + 3);
        if (intra && allIntra && lastI >= 0) qp = std::clamp(qp, lastI - 3, lastI + 3);
        qp = std::clamp(qp, qpMin, 51);
        while (qp < 51 && predict(window[0], qscaleOf(qp)) > fillNow - 0.15 * buffer) ++qp;
        predicted = predict(window[0], qscaleOf(qp));
        cap = std::max(predicted, fillNow - 0.5 * inflightBits - 0.05 * buffer);
        return qp;
    }

    void picked(bool intra, int qp) {
        if (intra) lastI = qp;
        else lastP = qp;
    }

    void commit(const RcFrame& f, double qp, double bits) {
        if (bits > fill) ++underflows;
        fill = std::min(buffer, fill - bits + bitrate * f.duration);
        lowestFill = std::min(lowestFill, fill);
        committedBits += bits;
        committedTime += f.duration;
        model[f.intra ? 1 : 0].add(qscaleOf(qp), f.cplx, std::max(bits - overhead, bits * 0.1));
        if (!f.intra) committedP = int(std::lround(qp));
    }
};

struct Input {
    Source src;
    Lowres low;
    int64_t pts = 0;
    double duration = 0;
};

struct Slot {
    FrameJob job;
    Input* input = nullptr;
    RcFrame rc;
    bool done = false;
};

}

struct Encoder::Impl {
    Config config;
    Params params;
    int mbWidth = 0;
    int mbHeight = 0;
    std::vector<uint8_t> sps, pps;
    int threads = 1;
    int depth = 1;
    std::vector<std::unique_ptr<Frame>> frames;
    std::vector<std::unique_ptr<Input>> inputs;
    std::vector<Input*> freeInputs;
    std::deque<Input*> queue;
    std::deque<std::unique_ptr<Slot>> flight;
    Input* lastInput = nullptr;
    int64_t dispatched = 0;
    int framesSinceIdr = 0;
    int frameNum = 0;
    int idrId = 0;
    RateControl rc;
    std::vector<std::thread> workers;
    std::vector<std::unique_ptr<MbEncoder>> encoders;
    std::mutex lock;
    std::condition_variable wake, doneSignal;
    std::deque<Slot*> work;
    bool quit = false;
    int64_t kindCounts[10] = {};
    int64_t transform8Count = 0;
    int64_t qpSum = 0;

    ~Impl() { stopWorkers(); }
    void stopWorkers();
    void writeHeaders();
    void loadSource(Source& source, const uint8_t* const planes[3], const size_t strides[3]);
    void encodeFrame(FrameJob& job, MbEncoder& mb);
    void dispatch(const std::function<void(Packet&&)>& sink);
    void commitOldest(const std::function<void(Packet&&)>& sink);
    void serve(int index);
    std::vector<RcFrame> window(const Input* first, bool firstIntra) const;
};

void Encoder::Impl::stopWorkers() {
    {
        std::lock_guard<std::mutex> hold(lock);
        quit = true;
    }
    wake.notify_all();
    for (std::thread& t : workers) t.join();
    workers.clear();
}

void Encoder::Impl::serve(int index) {
    for (;;) {
        Slot* slot = nullptr;
        {
            std::unique_lock<std::mutex> hold(lock);
            wake.wait(hold, [&] { return quit || !work.empty(); });
            if (quit && work.empty()) return;
            slot = work.front();
            work.pop_front();
        }
        encodeFrame(slot->job, *encoders[size_t(index)]);
        {
            std::lock_guard<std::mutex> hold(lock);
            slot->done = true;
        }
        doneSignal.notify_all();
    }
}

namespace {

constexpr Level levels[] = {
    {10, 1485, 99, 396, 64, 175, 64},          {11, 3000, 396, 900, 192, 500, 128},
    {12, 6000, 396, 2376, 384, 1000, 128},     {13, 11880, 396, 2376, 768, 2000, 128},
    {20, 11880, 396, 2376, 2000, 2000, 128},   {21, 19800, 792, 4752, 4000, 4000, 256},
    {22, 20250, 1620, 8100, 4000, 4000, 256},  {30, 40500, 1620, 8100, 10000, 10000, 256},
    {31, 108000, 3600, 18000, 14000, 14000, 512}, {32, 216000, 5120, 20480, 20000, 20000, 512},
    {40, 245760, 8192, 32768, 20000, 25000, 512}, {41, 245760, 8192, 32768, 50000, 62500, 512},
    {42, 522240, 8704, 34816, 50000, 62500, 512}, {50, 589824, 22080, 110400, 135000, 135000, 512},
    {51, 983040, 36864, 184320, 240000, 240000, 512}, {52, 2073600, 36864, 184320, 240000, 240000, 512},
    {60, 4177920, 139264, 696320, 240000, 240000, 8192}, {61, 8355840, 139264, 696320, 480000, 480000, 8192},
    {62, 16711680, 139264, 696320, 800000, 800000, 8192},
};

}

const Level& pickLevel(int mbWidth, int mbHeight, double fps, int bitrate, int refs) {
    const int64_t fs = int64_t(mbWidth) * mbHeight;
    for (const Level& l : levels) {
        const double side = std::sqrt(8.0 * l.fs);
        if (fs > l.fs || mbWidth > side || mbHeight > side) continue;
        if (double(fs) * fps > double(l.mbps) * 1.0001) continue;
        if (fs * refs > l.dpb) continue;
        if (bitrate > 0 && int64_t(bitrate) > int64_t(l.br) * 1250) continue;
        if (bitrate > 0 && int64_t(bitrate) * 2 > int64_t(l.cpb) * 1250) continue;
        return l;
    }
    return levels[std::size(levels) - 1];
}

void Encoder::Impl::writeHeaders() {
    const int refs = 1;
    const Level& level = pickLevel(mbWidth, mbHeight, config.fps > 0 ? config.fps : 30, config.bitrate, refs);
    params.level = level.idc;
    params.maxVmv = level.vmv;
    BitWriter s;
    s.put(100, 8);
    s.put(0, 8);
    s.put(uint32_t(level.idc), 8);
    s.ue(0);
    s.ue(1);
    s.ue(0);
    s.ue(0);
    s.put(0, 1);
    s.put(0, 1);
    s.ue(uint32_t(params.frameNumBits - 4));
    s.ue(2);
    s.ue(uint32_t(refs));
    s.put(0, 1);
    s.ue(uint32_t(mbWidth - 1));
    s.ue(uint32_t(mbHeight - 1));
    s.put(1, 1);
    s.put(1, 1);
    const int cropRight = (mbWidth * 16 - config.width) / 2;
    const int cropBottom = (mbHeight * 16 - config.height) / 2;
    if (cropRight || cropBottom) {
        s.put(1, 1);
        s.ue(0);
        s.ue(uint32_t(cropRight));
        s.ue(0);
        s.ue(uint32_t(cropBottom));
    } else {
        s.put(0, 1);
    }
    s.put(1, 1);
    s.put(0, 1);
    s.put(0, 1);
    s.put(1, 1);
    s.put(5, 3);
    s.put(config.color.full ? 1 : 0, 1);
    s.put(1, 1);
    s.put(uint32_t(config.color.known ? config.color.primaries : 1), 8);
    s.put(uint32_t(config.color.known ? config.color.transfer : 1), 8);
    s.put(uint32_t(config.color.known ? config.color.matrix : 1), 8);
    s.put(0, 1);
    const double fps = config.fps > 0 ? config.fps : 30;
    uint32_t units = 1000;
    uint32_t scale = uint32_t(std::lround(fps * 2000));
    if (std::fabs(fps - std::round(fps)) < 1e-6) {
        units = 1;
        scale = uint32_t(std::lround(fps * 2));
    }
    s.put(1, 1);
    s.put(units, 32);
    s.put(scale, 32);
    s.put(0, 1);
    s.put(0, 1);
    s.put(0, 1);
    s.put(0, 1);
    s.put(1, 1);
    s.put(1, 1);
    s.ue(0);
    s.ue(0);
    s.ue(15);
    s.ue(15);
    s.ue(0);
    s.ue(uint32_t(refs));
    s.trailing();
    sps = nalUnit(3, 7, s.bytes);

    BitWriter p;
    p.ue(0);
    p.ue(0);
    p.put(1, 1);
    p.put(0, 1);
    p.ue(0);
    p.ue(0);
    p.ue(0);
    p.put(0, 1);
    p.put(0, 2);
    p.se(0);
    p.se(0);
    p.se(0);
    p.put(1, 1);
    p.put(0, 1);
    p.put(0, 1);
    p.put(params.transform8 ? 1 : 0, 1);
    p.put(0, 1);
    p.se(0);
    p.trailing();
    pps = nalUnit(3, 8, p.bytes);
}

void Encoder::Impl::loadSource(Source& source, const uint8_t* const planes[3], const size_t strides[3]) {
    const int w[3] = {config.width, config.width / 2, config.width / 2};
    const int h[3] = {config.height, config.height / 2, config.height / 2};
    Plane* dst[3] = {&source.luma, &source.cb, &source.cr};
    for (int c = 0; c < 3; ++c) {
        Plane& d = *dst[c];
        for (int y = 0; y < d.height; ++y) {
            const uint8_t* s = planes[c] + size_t(std::min(y, h[c] - 1)) * strides[c];
            uint8_t* o = d.at(0, y);
            std::memcpy(o, s, size_t(w[c]));
            if (d.width > w[c]) std::memset(o + w[c], s[w[c] - 1], size_t(d.width - w[c]));
        }
    }
}

void Encoder::Impl::encodeFrame(FrameJob& job, MbEncoder& mb) {
    Frame& f = *job.recon;
    BitWriter h;
    h.ue(0);
    h.ue(job.pSlice ? 5 : 7);
    h.ue(0);
    h.put(uint32_t(job.frameNum), params.frameNumBits);
    if (job.idr) h.ue(uint32_t(job.idrId));
    if (job.pSlice) {
        h.put(0, 1);
        h.put(0, 1);
    }
    if (job.idr) {
        h.put(0, 1);
        h.put(0, 1);
    } else {
        h.put(0, 1);
    }
    if (job.pSlice) h.ue(0);
    h.se(job.qp - 26);
    h.ue(0);
    h.se(0);
    h.se(0);
    h.alignOnes();
    std::vector<uint8_t> rbsp = std::move(h.bytes);
    rbsp.reserve(size_t(mbWidth) * size_t(mbHeight) * 8);
    Cabac cabac;
    cabac.start(job.pSlice ? 1 : 0, job.qp, &rbsp);
    SliceState slice;
    slice.lastQp = job.qp;
    MbCoeffs k;
    const int total = mbWidth * mbHeight;
    int64_t costTotal = 0;
    const std::vector<int64_t>* rowCost = nullptr;
    if (job.low) {
        rowCost = job.pSlice ? &job.low->rowCost : &job.low->rowIntra;
        for (int64_t c : *rowCost) costTotal += c;
    }
    int64_t costDone = 0;
    int rowQp = job.qp;
    double weightedQp = 0, weightSum = 0;
    int lumaDone = 0, chromaDone = 0, halfDone = -(f.luma.pad - 4);
    auto settle = [&](int lumaFinal, int chromaFinal, bool last) {
        if (last) {
            lumaFinal = f.luma.height;
            chromaFinal = f.cb.height;
        }
        if (lumaFinal > lumaDone) {
            f.luma.extendRows(lumaDone, lumaFinal);
            lumaDone = lumaFinal;
        }
        if (chromaFinal > chromaDone) {
            f.cb.extendRows(chromaDone, chromaFinal);
            f.cr.extendRows(chromaDone, chromaFinal);
            chromaDone = chromaFinal;
        }
        const int halfTo = last ? f.luma.height + f.luma.pad - 4 : lumaFinal - 3;
        if (halfTo > halfDone) {
            halfPlanes(f.luma, f.half, halfDone, halfTo);
            halfDone = halfTo;
        }
        f.publish(last ? 0x7FFFFFFF : halfTo);
    };
    for (int mby = 0; mby < mbHeight; ++mby) {
        if (job.ref) job.ref->waitRows(16 * mby + params.vmvLimit + 20);
        for (int mbx = 0; mbx < mbWidth; ++mbx) {
            const int mbQp = job.qpOffsets.empty() ? rowQp : std::clamp(rowQp + job.qpOffsets[size_t(mby) * size_t(mbWidth) + size_t(mbx)], 0, 51);
            mb.encode(job, mbx, mby, mbQp, cabac, slice, k);
            MbContext ctx;
            const MbState& m = f.mbs[size_t(mby) * size_t(mbWidth) + size_t(mbx)];
            if (mbx > 0) ctx.left = &m - 1;
            if (mby > 0) ctx.top = &m - mbWidth;
            writeMacroblock(cabac, ctx, m, k, job.pSlice, slice, params.transform8);
            slice.lastQp = m.qp;
            const int index = mby * mbWidth + mbx;
            cabac.terminate(index == total - 1 ? 1 : 0);
        }
        if (mby > 0) {
            deblockRow(f, mby - 1, mbWidth, 0, 0);
            settle(16 * mby - 3, 8 * mby - 3, false);
        }
        if (rowCost) {
            costDone += (*rowCost)[size_t(mby)];
            weightedQp += double(rowQp) * double(std::max<int64_t>((*rowCost)[size_t(mby)], 1));
            weightSum += double(std::max<int64_t>((*rowCost)[size_t(mby)], 1));
        }
        if (rowCost && job.cap > 0 && mby + 1 < mbHeight && mby >= 1) {
            const double bits = double(rbsp.size()) * 8.0;
            const double share = 0.5 * (costTotal > 0 ? double(costDone) / double(costTotal) : 0.0) + 0.5 * double(mby + 1) / mbHeight;
            const double projected = bits / std::max(share, 0.02);
            const double target = std::min(job.predicted, job.cap);
            int want = rowQp;
            if (projected > job.cap) want = rowQp + 3;
            else if (projected > 1.8 * target) want = rowQp + 2;
            else if (projected > 1.3 * target) want = rowQp + 1;
            else if (projected < 0.8 * target && rowQp > job.qp) want = rowQp - 1;
            const int high = projected > job.cap ? 51 : job.qp + 6;
            rowQp = std::clamp(want, job.qp, std::min(high, 51));
        }
    }
    deblockRow(f, mbHeight - 1, mbWidth, 0, 0);
    cabac.finish();
    job.nal = nalUnit(job.pSlice ? 2 : 3, job.idr ? 5 : 1, rbsp);
    job.bits = int64_t(job.nal.size()) * 8;
    job.meanQp = weightSum > 0 ? weightedQp / weightSum : job.qp;
    settle(0, 0, true);
}

std::vector<RcFrame> Encoder::Impl::window(const Input* first, bool firstIntra) const {
    std::vector<RcFrame> out;
    const double fallback = 1.0 / (config.fps > 0 ? config.fps : 30);
    auto make = [&](const Input* in, bool intra) {
        RcFrame f;
        f.intra = intra;
        f.cplx = double(intra ? in->low.intraSum : in->low.interSum);
        f.blur = double(in->low.interSum);
        f.duration = in->duration > 0 ? in->duration : fallback;
        return f;
    };
    out.push_back(make(first, firstIntra));
    int since = firstIntra ? 1 : framesSinceIdr + 1;
    const int key = std::max(1, config.keyInterval);
    for (const Input* in : queue) {
        const bool intra = since >= key;
        since = intra ? 1 : since + 1;
        out.push_back(make(in, intra));
    }
    return out;
}

void Encoder::Impl::dispatch(const std::function<void(Packet&&)>& sink) {
    const int limit = dispatched < 6 ? 1 : threads;
    while (int(flight.size()) >= limit) commitOldest(sink);
    Input* input = queue.front();
    queue.pop_front();
    const bool idr = dispatched == 0 || framesSinceIdr >= std::max(1, config.keyInterval);
    if (idr) {
        framesSinceIdr = 0;
        frameNum = 0;
    }
    auto slot = std::make_unique<Slot>();
    slot->input = input;
    FrameJob& job = slot->job;
    const int frameCount = int(frames.size());
    job.src = &input->src;
    job.low = &input->low;
    job.recon = frames[size_t(dispatched % frameCount)].get();
    job.ref = idr ? nullptr : frames[size_t((dispatched + frameCount - 1) % frameCount)].get();
    job.idr = idr;
    job.pSlice = !idr;
    job.frameNum = frameNum;
    job.idrId = idrId;
    std::vector<RcFrame> win = window(input, idr);
    if (config.bitrate > 0 && config.treeStrength > 0 && !queue.empty()) {
        std::vector<const Lowres*> lows{&input->low};
        std::vector<bool> intraFlags;
        for (const RcFrame& f : win) intraFlags.push_back(f.intra);
        for (const Input* in : queue) lows.push_back(&in->low);
        macroblockTree(lows, intraFlags, mbWidth, mbHeight, config.treeStrength, job.qpOffsets);
    }
    slot->rc = win[0];
    if (config.bitrate > 0) {
        double inflightBits = 0, inflightTime = 0;
        for (const auto& other : flight) {
            inflightBits += other->job.predicted;
            inflightTime += other->rc.duration;
        }
        job.qp = rc.pick(win, inflightBits, inflightTime, job.predicted, job.cap);
        rc.picked(idr, job.qp);
        if (config.log) {
            char line[200];
            snprintf(line, sizeof(line), "pick %lld qp %d error %.0f budget %.0f span %.2f k %.3f w %.2f cplx %.0f window %zu", (long long)dispatched, job.qp, rc.lastError, rc.lastBudget, rc.lastSpan, rc.lastK, rc.weightOf(win[0]), win[0].cplx, win.size());
            config.log(line);
        }
    } else {
        job.qp = idr ? std::max(0, config.qp - 3) : config.qp;
    }
    job.recon->readyRows.store(0);
    if (idr) idrId ^= 1;
    frameNum = (frameNum + 1) % (1 << params.frameNumBits);
    ++framesSinceIdr;
    ++dispatched;
    Slot* raw = slot.get();
    flight.push_back(std::move(slot));
    if (workers.empty()) {
        encodeFrame(raw->job, *encoders[0]);
        raw->done = true;
    } else {
        {
            std::lock_guard<std::mutex> hold(lock);
            work.push_back(raw);
        }
        wake.notify_one();
    }
}

void Encoder::Impl::commitOldest(const std::function<void(Packet&&)>& sink) {
    Slot* slot = flight.front().get();
    {
        std::unique_lock<std::mutex> hold(lock);
        doneSignal.wait(hold, [&] { return slot->done; });
    }
    FrameJob& job = slot->job;
    if (config.recon) config.recon(job.recon->luma, job.recon->cb, job.recon->cr);
    const double before = config.bitrate > 0 ? rc.predict(slot->rc, qscaleOf(job.meanQp)) : 0;
    if (config.bitrate > 0) rc.commit(slot->rc, job.meanQp, double(job.bits));
    if (config.log) {
        char line[300];
        snprintf(line, sizeof(line), "frame %lld %s qp %d bits %lld predicted %.0f cap %.0f cplx %.0f fill %.2f power %.2f %.2f meanqp %.2f now %.0f after %.0f", (long long)(dispatched - int64_t(flight.size())),
                 job.idr ? "I" : "P", job.qp, (long long)job.bits, job.predicted, job.cap, slot->rc.cplx, rc.buffer > 0 ? rc.fill / rc.buffer : 1.0, rc.model[0].power, rc.model[1].power,
                 job.meanQp, before, config.bitrate > 0 ? rc.predict(slot->rc, qscaleOf(job.meanQp)) : 0.0);
        config.log(line);
    }
    for (const MbState& m : job.recon->mbs) {
        ++kindCounts[m.kind];
        transform8Count += m.transform8;
        qpSum += m.qp;
    }
    Packet p;
    p.data.resize(4);
    const uint32_t size = uint32_t(job.nal.size());
    p.data[0] = uint8_t(size >> 24);
    p.data[1] = uint8_t(size >> 16);
    p.data[2] = uint8_t(size >> 8);
    p.data[3] = uint8_t(size);
    p.data.insert(p.data.end(), job.nal.begin(), job.nal.end());
    p.pts = slot->input->pts;
    p.dts = slot->input->pts;
    p.sync = job.idr;
    freeInputs.push_back(slot->input);
    flight.pop_front();
    sink(std::move(p));
}

Encoder::Encoder() : impl(new Impl) {}
Encoder::~Encoder() = default;

bool Encoder::open(const Config& config, std::string* error) {
    auto fail = [&](const char* text) {
        if (error) *error = text;
        return false;
    };
    if (config.width < 16 || config.height < 16 || config.width % 2 || config.height % 2 || config.width > 8192 || config.height > 8192)
        return fail("the H.264 encoder needs an even size from 16x16 to 8192x8192");
    static std::once_flag tables;
    std::call_once(tables, [] {
        buildQuantTables();
        initKernels();
    });
    Impl& e = *impl;
    e.config = config;
    e.mbWidth = (config.width + 15) / 16;
    e.mbHeight = (config.height + 15) / 16;
    e.params.mbWidth = e.mbWidth;
    e.params.mbHeight = e.mbHeight;
    e.writeHeaders();
    const int64_t pixels = int64_t(e.mbWidth) * e.mbHeight * 256;
    const int rowLimit = std::max(1, (e.mbHeight * 16) / 60);
    e.threads = std::clamp(config.threads, 1, std::min(pixels > 2500000 ? 8 : 16, rowLimit));
    e.params.vmvLimit = e.threads > 4 ? 24 : 48;
    const double fps = config.fps > 0 ? config.fps : 30;
    e.depth = std::clamp(int(std::lround(fps)), 4, 40);
    if (pixels > 2500000) e.depth = std::min(e.depth, 16);
    if (config.bitrate <= 0) e.depth = 1;
    e.frames.resize(size_t(e.threads + 1));
    for (auto& f : e.frames) {
        f = std::make_unique<Frame>();
        f->make(e.mbWidth, e.mbHeight);
    }
    for (int i = 0; i < e.threads; ++i) e.encoders.push_back(std::make_unique<MbEncoder>(e.params, config.speed));
    if (config.bitrate > 0) e.rc.open(config.bitrate, e.mbWidth * e.mbHeight, config.keyInterval);
    if (e.threads > 1)
        for (int i = 0; i < e.threads; ++i) e.workers.emplace_back([&e, i] { e.serve(i); });
    return true;
}

bool Encoder::encode(const uint8_t* const planes[3], const size_t strides[3], int64_t pts, const std::function<void(Packet&&)>& sink) {
    Impl& e = *impl;
    Input* input = nullptr;
    if (!e.freeInputs.empty()) {
        input = e.freeInputs.back();
        e.freeInputs.pop_back();
    } else {
        e.inputs.push_back(std::make_unique<Input>());
        input = e.inputs.back().get();
        input->src.make(e.mbWidth, e.mbHeight);
    }
    e.loadSource(input->src, planes, strides);
    input->pts = pts;
    input->duration = 0;
    buildLowres(input->src, input->low, e.mbWidth, e.mbHeight);
    analyseLowres(input->low, e.lastInput ? &e.lastInput->low : nullptr, e.mbWidth, e.mbHeight);
    if (e.lastInput && pts > e.lastInput->pts && e.config.timescale) e.lastInput->duration = double(pts - e.lastInput->pts) / e.config.timescale;
    e.lastInput = input;
    e.queue.push_back(input);
    while (int(e.queue.size()) > e.depth) e.dispatch(sink);
    return true;
}

bool Encoder::finish(const std::function<void(Packet&&)>& sink) {
    Impl& e = *impl;
    while (!e.queue.empty()) e.dispatch(sink);
    while (!e.flight.empty()) e.commitOldest(sink);
    return true;
}

std::string Encoder::stats() const {
    static const char* names[] = {"i4", "i8", "i16", "p16", "p16x8", "p8x16", "p8x8", "skip", "b"};
    std::string out;
    for (int i = 0; i < 9; ++i) out += std::string(names[i]) + "=" + std::to_string(impl->kindCounts[i]) + " ";
    int64_t mbs = 0;
    for (int64_t c : impl->kindCounts) mbs += c;
    char extra[160];
    snprintf(extra, sizeof(extra), " avgqp=%.2f underflows=%lld lowestfill=%.2f threads=%d", mbs ? double(impl->qpSum) / double(mbs) : 0.0,
             (long long)impl->rc.underflows, impl->rc.buffer > 0 ? impl->rc.lowestFill / impl->rc.buffer : 1.0, impl->threads);
    return out + "t8=" + std::to_string(impl->transform8Count) + extra;
}

std::vector<uint8_t> Encoder::avcConfig() const { return buildAvcConfig({impl->sps}, {impl->pps}); }

}
