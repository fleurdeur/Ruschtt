#ifdef ABSENT_VAAPI
#include "vaapi.h"
#include "../avcenc/avcenc.h"
#include "../nal.h"
#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdlib>
#include <cstring>
#include <deque>

namespace absent {

namespace {

constexpr int depth = 2;
constexpr int recons = 3;
constexpr int trialPictures = 6;
std::atomic<bool> broken[2];

struct Choice {
    VAProfile profile = VAProfileNone;
    VAEntrypoint entry = VAEntrypointEncSlice;
};

Choice pick(bool hevc) {
    const Va* va = vaapi();
    if (!va) return {};
    const std::vector<VAProfile> profiles = hevc ? std::vector<VAProfile>{VAProfileHEVCMain}
                                                 : std::vector<VAProfile>{VAProfileH264High, VAProfileH264Main, VAProfileH264ConstrainedBaseline};
    for (VAProfile profile : profiles) {
        VAEntrypoint points[64];
        int count = 0;
        if (va->vaQueryConfigEntrypoints(va->display, profile, points, &count) != VA_STATUS_SUCCESS) continue;
        for (VAEntrypoint want : {VAEntrypointEncSlice, VAEntrypointEncSliceLP})
            for (int i = 0; i < count && i < 64; ++i)
                if (points[i] == want) return {profile, want};
    }
    return {};
}

const Choice& choice(bool hevc) {
    static const Choice avc = pick(false), hev = pick(true);
    return hevc ? hev : avc;
}

struct Rate {
    uint32_t num = 30;
    uint32_t den = 1;
};

Rate rateOf(double fps) {
    if (!(fps > 0)) fps = 30;
    for (uint32_t den : {1u, 1001u, 1000u}) {
        const double n = fps * den;
        if (std::fabs(n - std::round(n)) < 1e-3) return {uint32_t(std::lround(n)), den};
    }
    return {uint32_t(std::lround(fps * 1000)), 1000};
}

int hevcLevel(int width, int height, double fps, int bitrate) {
    struct Row {
        int idc;
        double samples;
        double rate;
        double bits;
    };
    static constexpr Row rows[] = {{30, 36864, 552960, 128},           {60, 122880, 3686400, 1500},          {63, 245760, 7372800, 3000},
                                   {90, 552960, 16588800, 6000},       {93, 983040, 33177600, 10000},        {120, 2228224, 66846720, 12000},
                                   {123, 2228224, 133693440, 20000},   {150, 8912896, 267386880, 25000},     {153, 8912896, 534773760, 40000},
                                   {156, 8912896, 1069547520, 60000},  {180, 35651584, 1069547520, 60000},   {183, 35651584, 2139095040, 120000},
                                   {186, 35651584, 4278190080, 240000}};
    const double samples = double(width) * height;
    for (const Row& r : rows) {
        const double side = std::sqrt(8 * r.samples);
        if (samples <= r.samples && width <= side && height <= side && samples * fps <= r.rate && bitrate <= r.bits * 1000) return r.idc;
    }
    return 186;
}

struct Rbsp {
    std::vector<uint8_t> bytes;
    BitReader r;

    Rbsp(const std::vector<uint8_t>& nal, size_t header) {
        if (nal.size() > header) bytes = unescape(nal.data() + header, nal.size() - header);
        r.p = bytes.data();
        r.n = bytes.size();
    }
    Rbsp(const Rbsp&) = delete;
    int bit(size_t at) const { return (bytes[at >> 3] >> (7 - (at & 7))) & 1; }
    size_t stop() const {
        size_t at = bytes.size() * 8;
        while (at && !bit(at - 1)) --at;
        return at ? at - 1 : 0;
    }
    void copy(avc::BitWriter& w, size_t from, size_t to) const {
        for (size_t i = from; i < to; ++i) w.put(uint32_t(bit(i)), 1);
    }
};

Color colorOf(const EncodeSpec& spec) { return spec.color.known ? spec.color : Color{true}; }

void crop(avc::BitWriter& w, uint32_t right, uint32_t bottom) {
    w.put(right || bottom ? 1 : 0, 1);
    if (!right && !bottom) return;
    w.ue(0);
    w.ue(right);
    w.ue(0);
    w.ue(bottom);
}

void avcTail(avc::BitWriter& w, int64_t codedWidth, int64_t codedHeight, const EncodeSpec& spec, Rate rate, uint32_t refs) {
    crop(w, uint32_t(codedWidth - spec.width) / 2, uint32_t(codedHeight - spec.height) / 2);
    const Color c = colorOf(spec);
    w.put(1, 1);
    w.put(0, 2);
    w.put(1, 1);
    w.put(5, 3);
    w.put(0, 1);
    w.put(1, 1);
    w.put(uint32_t(c.primaries), 8);
    w.put(uint32_t(c.transfer), 8);
    w.put(uint32_t(c.matrix), 8);
    w.put(0, 1);
    w.put(1, 1);
    w.put(rate.den, 32);
    w.put(2 * rate.num, 32);
    w.put(0, 4);
    w.put(1, 1);
    w.put(1, 1);
    w.ue(0);
    w.ue(0);
    w.ue(15);
    w.ue(15);
    w.ue(0);
    w.ue(refs);
    w.trailing();
}

void hevcVui(avc::BitWriter& w, const EncodeSpec& spec, Rate rate) {
    const Color c = colorOf(spec);
    w.put(1, 1);
    w.put(0, 2);
    w.put(1, 1);
    w.put(5, 3);
    w.put(0, 1);
    w.put(1, 1);
    w.put(uint32_t(c.primaries), 8);
    w.put(uint32_t(c.transfer), 8);
    w.put(uint32_t(c.matrix), 8);
    w.put(0, 5);
    w.put(1, 1);
    w.put(rate.den, 32);
    w.put(rate.num, 32);
    w.put(0, 3);
}

void tierLevel(avc::BitWriter& w, int level) {
    w.put(1, 8);
    w.put(0x60000000, 32);
    w.put(9, 4);
    w.put(0, 32);
    w.put(0, 12);
    w.put(uint32_t(level), 8);
}

std::vector<uint8_t> hevcNal(uint8_t first, uint8_t second, const std::vector<uint8_t>& rbsp) {
    std::vector<uint8_t> out = avc::nalUnit(0, 0, rbsp);
    out[0] = first;
    out.insert(out.begin() + 1, second);
    return out;
}

std::vector<uint8_t> avcSps(const std::vector<uint8_t>& nal, const EncodeSpec& spec, Rate rate) {
    Rbsp b(nal, 1);
    BitReader& r = b.r;
    const uint32_t profile = r.bits(8);
    r.skip(16);
    r.ue();
    static constexpr uint32_t high[] = {100, 110, 122, 244, 44, 83, 86, 118, 128, 138, 139, 134, 135};
    if (std::find(std::begin(high), std::end(high), profile) != std::end(high)) {
        if (r.ue() != 1) return {};
        r.ue();
        r.ue();
        r.skip(1);
        if (r.bit()) return {};
    }
    r.ue();
    const uint32_t order = r.ue();
    if (order == 0) {
        r.ue();
    } else if (order == 1) {
        r.skip(1);
        r.se();
        r.se();
        const uint32_t cycle = r.ue();
        if (cycle > 255) return {};
        for (uint32_t i = 0; i < cycle; ++i) r.se();
    }
    const uint32_t refs = r.ue();
    r.skip(1);
    const int64_t codedWidth = int64_t(r.ue() + 1) * 16;
    const int64_t codedHeight = int64_t(r.ue() + 1) * 16;
    if (!r.bit()) return {};
    r.skip(1);
    if (!r.ok || codedWidth < spec.width || codedHeight < spec.height) return {};
    avc::BitWriter w;
    b.copy(w, 0, r.at);
    avcTail(w, codedWidth, codedHeight, spec, rate, refs);
    return avc::nalUnit((nal[0] >> 5) & 3, 7, w.bytes);
}

bool readRps(BitReader& r, size_t index, std::vector<std::vector<int>>& before, std::vector<std::vector<int>>& after) {
    std::vector<int> negative, positive;
    if (index && r.bit()) {
        const int sign = int(r.bit());
        const int delta = (1 - 2 * sign) * int(r.ue() + 1);
        const std::vector<int>& a = before[index - 1];
        const std::vector<int>& c = after[index - 1];
        const size_t total = a.size() + c.size();
        std::vector<bool> use(total + 1);
        for (size_t j = 0; j <= total; ++j) {
            const bool used = r.bit();
            use[j] = used || r.bit();
        }
        for (size_t j = c.size(); j-- > 0;)
            if (c[j] + delta < 0 && use[a.size() + j]) negative.push_back(c[j] + delta);
        if (delta < 0 && use[total]) negative.push_back(delta);
        for (size_t j = 0; j < a.size(); ++j)
            if (a[j] + delta < 0 && use[j]) negative.push_back(a[j] + delta);
        for (size_t j = a.size(); j-- > 0;)
            if (a[j] + delta > 0 && use[j]) positive.push_back(a[j] + delta);
        if (delta > 0 && use[total]) positive.push_back(delta);
        for (size_t j = 0; j < c.size(); ++j)
            if (c[j] + delta > 0 && use[a.size() + j]) positive.push_back(c[j] + delta);
    } else {
        const uint32_t n = r.ue(), p = r.ue();
        if (n > 16 || p > 16) return false;
        int poc = 0;
        for (uint32_t i = 0; i < n; ++i) {
            poc -= int(r.ue() + 1);
            r.skip(1);
            negative.push_back(poc);
        }
        poc = 0;
        for (uint32_t i = 0; i < p; ++i) {
            poc += int(r.ue() + 1);
            r.skip(1);
            positive.push_back(poc);
        }
    }
    before.push_back(std::move(negative));
    after.push_back(std::move(positive));
    return r.ok;
}

bool skipHevcVui(BitReader& r) {
    if (r.bit() && r.bits(8) == 255) r.skip(32);
    if (r.bit()) r.skip(1);
    if (r.bit()) {
        r.skip(4);
        if (r.bit()) r.skip(24);
    }
    if (r.bit()) {
        r.ue();
        r.ue();
    }
    r.skip(3);
    if (r.bit())
        for (int i = 0; i < 4; ++i) r.ue();
    if (r.bit()) {
        r.skip(64);
        if (r.bit()) r.ue();
        if (r.bit()) return false;
    }
    if (r.bit()) {
        r.skip(3);
        for (int i = 0; i < 5; ++i) r.ue();
    }
    return r.ok;
}

std::vector<uint8_t> hevcSps(const std::vector<uint8_t>& nal, const EncodeSpec& spec, Rate rate) {
    Rbsp b(nal, 2);
    BitReader& r = b.r;
    r.skip(4);
    const uint32_t layers = r.bits(3);
    r.skip(97);
    bool profiles[8] = {}, levels[8] = {};
    for (uint32_t i = 0; i < layers; ++i) {
        profiles[i] = r.bit();
        levels[i] = r.bit();
    }
    if (layers) r.skip(2 * (8 - layers));
    for (uint32_t i = 0; i < layers; ++i) r.skip((profiles[i] ? 88 : 0) + (levels[i] ? 8 : 0));
    r.ue();
    if (r.ue() != 1) return {};
    const int64_t codedWidth = r.ue(), codedHeight = r.ue();
    const size_t window = r.at;
    if (r.bit())
        for (int i = 0; i < 4; ++i) r.ue();
    const size_t windowEnd = r.at;
    r.ue();
    r.ue();
    const uint32_t pocBits = r.ue() + 4;
    for (uint32_t i = r.bit() ? 0 : layers; i <= layers; ++i) {
        r.ue();
        r.ue();
        r.ue();
    }
    for (int i = 0; i < 6; ++i) r.ue();
    if (r.bit()) return {};
    r.skip(2);
    if (r.bit()) {
        r.skip(8);
        r.ue();
        r.ue();
        r.skip(1);
    }
    const uint32_t sets = r.ue();
    if (sets > 64) return {};
    std::vector<std::vector<int>> before, after;
    for (uint32_t i = 0; i < sets; ++i)
        if (!readRps(r, i, before, after)) return {};
    if (r.bit()) {
        const uint32_t count = r.ue();
        if (count > 32 || pocBits > 16) return {};
        r.skip(size_t(count) * (pocBits + 1));
    }
    r.skip(2);
    const size_t vui = r.at;
    if (r.bit() && !skipHevcVui(r)) return {};
    const size_t vuiEnd = r.at;
    const size_t stop = b.stop();
    if (!r.ok || stop < vuiEnd || codedWidth < spec.width || codedHeight < spec.height) return {};
    avc::BitWriter w;
    b.copy(w, 0, window);
    crop(w, uint32_t(codedWidth - spec.width) / 2, uint32_t(codedHeight - spec.height) / 2);
    b.copy(w, windowEnd, vui);
    hevcVui(w, spec, rate);
    b.copy(w, vuiEnd, stop);
    w.trailing();
    return hevcNal(nal[0], nal[1], w.bytes);
}

bool fail(std::string& why, const char* text) {
    why = text;
    return false;
}

class VaEncoder final : public SoftEncoder {
public:
    ~VaEncoder() override { release(); }

    const char* name() const override { return "vaapi"; }
    uint32_t configType() const override { return hevc ? fourcc("hvcC") : fourcc("avcC"); }
    std::vector<uint8_t> config() const override { return configBytes; }

    bool open(const EncodeSpec& wanted, std::string& why);

    bool encode(const Picture& picture, int64_t pts, int64_t duration, const PacketSink& sink) override {
        return push(picture, pts, duration, [&](std::vector<uint8_t>& bytes, const Job& job) { return pack(bytes, job, sink); });
    }

    bool finish(const PacketSink& sink) override {
        return drain([&](std::vector<uint8_t>& bytes, const Job& job) { return pack(bytes, job, sink); });
    }

private:
    struct Job {
        int slot = 0;
        int64_t pts = 0;
        int64_t duration = 0;
        bool idr = false;
    };
    using Out = std::function<bool(std::vector<uint8_t>&, const Job&)>;

    const Va* va = nullptr;
    EncodeSpec spec;
    bool hevc = false;
    Choice use;
    Rate rate;
    int level = 0;
    int codedWidth = 0;
    int codedHeight = 0;
    struct Tools {
        int ctb = 5;
        int minCb = 3;
        int minTb = 2;
        int maxTb = 5;
        int depthInter = 2;
        int depthIntra = 2;
        bool amp = false;
        bool sao = false;
        bool temporal = false;
        bool strong = false;
        bool cuQp = true;
        bool transformSkip = false;
        bool signHiding = false;
    } tools;
    bool packed = false;
    bool slices = false;
    bool capped = false;
    std::vector<std::pair<uint32_t, std::vector<uint8_t>>> headers;
    VAConfigID setup = VA_INVALID_ID;
    VAContextID context = VA_INVALID_ID;
    VASurfaceID surfaces[depth + recons] = {};
    bool made = false;
    VABufferID coded[depth] = {VA_INVALID_ID, VA_INVALID_ID};
    VAImage image{};
    bool imaged = false;
    bool derive = false;
    bool lost = false;
    std::vector<VABufferID> pending;
    std::deque<Job> flight;
    int64_t count = 0;
    int64_t idrs = 0;
    std::vector<uint8_t> configBytes;
    NalList known;

    bool start() {
        if (va->vaCreateContext(va->display, setup, codedWidth, codedHeight, VA_PROGRESSIVE, surfaces, depth + recons, &context) != VA_STATUS_SUCCESS) {
            context = VA_INVALID_ID;
            return false;
        }
        const unsigned size = unsigned(size_t(codedWidth) * size_t(codedHeight) * 3 / 2 + 65536);
        for (VABufferID& id : coded) {
            if (va->vaCreateBuffer(va->display, context, VAEncCodedBufferType, size, 1, nullptr, &id) != VA_STATUS_SUCCESS) {
                id = VA_INVALID_ID;
                return false;
            }
        }
        return true;
    }

    void release() {
        if (!va || lost) return;
        for (const Job& job : flight)
            if (va->vaSyncSurface2) va->vaSyncSurface2(va->display, surfaces[job.slot], 2000000000ull);
        for (VABufferID id : pending) va->vaDestroyBuffer(va->display, id);
        for (VABufferID id : coded)
            if (id != VA_INVALID_ID) va->vaDestroyBuffer(va->display, id);
        if (context != VA_INVALID_ID) va->vaDestroyContext(va->display, context);
        if (imaged) va->vaDestroyImage(va->display, image.image_id);
        if (made) va->vaDestroySurfaces(va->display, surfaces, depth + recons);
        if (setup != VA_INVALID_ID) va->vaDestroyConfig(va->display, setup);
    }

    bool lose() {
        lost = true;
        broken[hevc] = true;
        return false;
    }

    bool buffer(VABufferType type, const void* data, size_t size) {
        VABufferID id = VA_INVALID_ID;
        if (va->vaCreateBuffer(va->display, context, type, unsigned(size), 1, const_cast<void*>(data), &id) != VA_STATUS_SUCCESS) return false;
        pending.push_back(id);
        return true;
    }

    template <class T>
    bool misc(VAEncMiscParameterType type, const T& data) {
        struct {
            VAEncMiscParameterType type;
            T data;
        } block{type, data};
        return buffer(VAEncMiscParameterBufferType, &block, sizeof block);
    }

    bool controls() {
        VAEncMiscParameterRateControl rc{};
        rc.bits_per_second = uint32_t(spec.bitrate);
        rc.target_percentage = 100;
        rc.window_size = 1000;
        rc.rc_flags.bits.disable_frame_skip = 1;
        VAEncMiscParameterHRD hrd{};
        hrd.buffer_size = uint32_t(std::min<int64_t>(2 * int64_t(spec.bitrate), 0xFFFFFFFFll));
        hrd.initial_buffer_fullness = hrd.buffer_size / 4 * 3;
        VAEncMiscParameterFrameRate frames{};
        frames.framerate = rate.num <= 0xFFFF ? rate.den << 16 | rate.num : uint32_t(std::lround(double(rate.num) / rate.den));
        VAEncMiscParameterBufferMaxFrameSize most{};
        most.type = VAEncMiscParameterTypeMaxFrameSize;
        most.max_frame_size = capped ? uint32_t(std::min(3.0 * spec.bitrate * rate.den / rate.num, 4e9)) : 0;
        return misc(VAEncMiscParameterTypeRateControl, rc) && misc(VAEncMiscParameterTypeHRD, hrd) && misc(VAEncMiscParameterTypeFrameRate, frames) &&
               (!most.max_frame_size || misc(VAEncMiscParameterTypeMaxFrameSize, most));
    }

    bool avcPicture(int64_t index, bool idr, VASurfaceID recon, VASurfaceID ref, int slot) {
        const int mbWidth = codedWidth / 16, mbHeight = codedHeight / 16;
        if (idr) {
            VAEncSequenceParameterBufferH264 seq{};
            seq.level_idc = uint8_t(level);
            seq.intra_period = seq.intra_idr_period = uint32_t(spec.keyInterval);
            seq.ip_period = 1;
            seq.bits_per_second = uint32_t(spec.bitrate);
            seq.max_num_ref_frames = 1;
            seq.picture_width_in_mbs = uint16_t(mbWidth);
            seq.picture_height_in_mbs = uint16_t(mbHeight);
            seq.seq_fields.bits.chroma_format_idc = 1;
            seq.seq_fields.bits.frame_mbs_only_flag = 1;
            seq.seq_fields.bits.direct_8x8_inference_flag = 1;
            seq.seq_fields.bits.log2_max_frame_num_minus4 = 4;
            seq.seq_fields.bits.log2_max_pic_order_cnt_lsb_minus4 = 4;
            seq.frame_cropping_flag = codedWidth != spec.width || codedHeight != spec.height;
            seq.frame_crop_right_offset = uint32_t(codedWidth - spec.width) / 2;
            seq.frame_crop_bottom_offset = uint32_t(codedHeight - spec.height) / 2;
            seq.vui_parameters_present_flag = 1;
            seq.vui_fields.bits.timing_info_present_flag = 1;
            seq.vui_fields.bits.log2_max_mv_length_horizontal = 15;
            seq.vui_fields.bits.log2_max_mv_length_vertical = 15;
            seq.num_units_in_tick = rate.den;
            seq.time_scale = 2 * rate.num;
            if (!buffer(VAEncSequenceParameterBufferType, &seq, sizeof seq) || !controls()) return false;
        }
        const uint32_t frameNum = uint32_t(index % 256);
        const int32_t poc = int32_t(2 * index);
        VAPictureH264 previous{};
        previous.picture_id = ref;
        previous.frame_idx = uint32_t((index + 255) % 256);
        previous.flags = VA_PICTURE_H264_SHORT_TERM_REFERENCE;
        previous.TopFieldOrderCnt = previous.BottomFieldOrderCnt = poc - 2;
        VAPictureH264 none{};
        none.picture_id = VA_INVALID_SURFACE;
        none.flags = VA_PICTURE_H264_INVALID;
        VAEncPictureParameterBufferH264 pic{};
        pic.CurrPic.picture_id = recon;
        pic.CurrPic.frame_idx = frameNum;
        pic.CurrPic.TopFieldOrderCnt = pic.CurrPic.BottomFieldOrderCnt = poc;
        std::fill(std::begin(pic.ReferenceFrames), std::end(pic.ReferenceFrames), none);
        if (!idr) pic.ReferenceFrames[0] = previous;
        pic.coded_buf = coded[slot];
        pic.frame_num = uint16_t(frameNum);
        pic.pic_init_qp = 26;
        pic.pic_fields.bits.idr_pic_flag = idr;
        pic.pic_fields.bits.reference_pic_flag = 1;
        pic.pic_fields.bits.entropy_coding_mode_flag = use.profile != VAProfileH264ConstrainedBaseline;
        pic.pic_fields.bits.transform_8x8_mode_flag = use.profile == VAProfileH264High;
        pic.pic_fields.bits.deblocking_filter_control_present_flag = 1;
        VAEncSliceParameterBufferH264 slice{};
        slice.num_macroblocks = uint32_t(mbWidth * mbHeight);
        slice.macroblock_info = VA_INVALID_ID;
        slice.slice_type = idr ? 2 : 0;
        slice.idr_pic_id = uint16_t((idrs - 1) & 0xFFFF);
        slice.pic_order_cnt_lsb = uint16_t(poc & 255);
        std::fill(std::begin(slice.RefPicList0), std::end(slice.RefPicList0), none);
        std::fill(std::begin(slice.RefPicList1), std::end(slice.RefPicList1), none);
        if (!idr) slice.RefPicList0[0] = previous;
        return buffer(VAEncPictureParameterBufferType, &pic, sizeof pic) && (!idr || sendHeaders()) && buffer(VAEncSliceParameterBufferType, &slice, sizeof slice);
    }

    bool sendHeader(uint32_t type, const std::vector<uint8_t>& nal) {
        std::vector<uint8_t> data = {0, 0, 0, 1};
        data.insert(data.end(), nal.begin(), nal.end());
        VAEncPackedHeaderParameterBuffer header{};
        header.type = type;
        header.bit_length = uint32_t(data.size() * 8);
        header.has_emulation_bytes = 1;
        return buffer(VAEncPackedHeaderParameterBufferType, &header, sizeof header) && buffer(VAEncPackedHeaderDataBufferType, data.data(), data.size());
    }

    bool sendHeaders() {
        for (const auto& [type, nal] : headers)
            if (!sendHeader(type, nal)) return false;
        return true;
    }

    void makeHeaders() {
        if (!packed) return;
        if (!hevc) {
            const bool high = use.profile == VAProfileH264High, baseline = use.profile == VAProfileH264ConstrainedBaseline;
            avc::BitWriter s;
            s.put(high ? 100 : baseline ? 66 : 77, 8);
            s.put(baseline ? 0xC0 : 0, 8);
            s.put(uint32_t(level), 8);
            s.ue(0);
            if (high) {
                s.ue(1);
                s.ue(0);
                s.ue(0);
                s.put(0, 2);
            }
            s.ue(4);
            s.ue(0);
            s.ue(4);
            s.ue(1);
            s.put(0, 1);
            s.ue(uint32_t(codedWidth / 16 - 1));
            s.ue(uint32_t(codedHeight / 16 - 1));
            s.put(3, 2);
            avcTail(s, codedWidth, codedHeight, spec, rate, 1);
            avc::BitWriter p;
            p.ue(0);
            p.ue(0);
            p.put(baseline ? 0 : 1, 1);
            p.put(0, 1);
            p.ue(0);
            p.ue(0);
            p.ue(0);
            p.put(0, 3);
            p.se(0);
            p.se(0);
            p.se(0);
            p.put(4, 3);
            if (high) {
                p.put(2, 2);
                p.se(0);
            }
            p.trailing();
            headers = {{VAEncPackedHeaderSequence, avc::nalUnit(3, 7, s.bytes)}, {VAEncPackedHeaderPicture, avc::nalUnit(3, 8, p.bytes)}};
            return;
        }
        avc::BitWriter v;
        v.put(0, 4);
        v.put(3, 2);
        v.put(0, 9);
        v.put(1, 1);
        v.put(0xFFFF, 16);
        tierLevel(v, level);
        v.put(1, 1);
        v.ue(1);
        v.ue(0);
        v.ue(0);
        v.put(0, 6);
        v.ue(0);
        v.put(0, 2);
        v.trailing();
        avc::BitWriter s;
        s.put(1, 8);
        tierLevel(s, level);
        s.ue(0);
        s.ue(1);
        s.ue(uint32_t(codedWidth));
        s.ue(uint32_t(codedHeight));
        crop(s, uint32_t(codedWidth - spec.width) / 2, uint32_t(codedHeight - spec.height) / 2);
        s.ue(0);
        s.ue(0);
        s.ue(4);
        s.put(1, 1);
        s.ue(1);
        s.ue(0);
        s.ue(0);
        s.ue(uint32_t(tools.minCb - 3));
        s.ue(uint32_t(tools.ctb - tools.minCb));
        s.ue(uint32_t(tools.minTb - 2));
        s.ue(uint32_t(tools.maxTb - tools.minTb));
        s.ue(uint32_t(tools.depthInter));
        s.ue(uint32_t(tools.depthIntra));
        s.put(0, 1);
        s.put(tools.amp, 1);
        s.put(tools.sao, 1);
        s.put(0, 1);
        s.ue(0);
        s.put(0, 1);
        s.put(tools.temporal, 1);
        s.put(tools.strong, 1);
        hevcVui(s, spec, rate);
        s.put(0, 1);
        s.trailing();
        avc::BitWriter p;
        p.ue(0);
        p.ue(0);
        p.put(0, 5);
        p.put(tools.signHiding, 1);
        p.put(0, 1);
        p.ue(0);
        p.ue(0);
        p.se(0);
        p.put(0, 1);
        p.put(tools.transformSkip, 1);
        p.put(tools.cuQp, 1);
        if (tools.cuQp) p.ue(0);
        p.se(0);
        p.se(0);
        p.put(0, 10);
        p.ue(0);
        p.put(0, 2);
        p.trailing();
        headers = {{VAEncPackedHeaderSequence, hevcNal(32 << 1, 1, v.bytes)}, {VAEncPackedHeaderSequence, hevcNal(33 << 1, 1, s.bytes)},
                   {VAEncPackedHeaderPicture, hevcNal(34 << 1, 1, p.bytes)}};
    }

    bool hevcPicture(int64_t index, bool idr, VASurfaceID recon, VASurfaceID ref, int slot) {
        const Tools& t = tools;
        if (idr) {
            VAEncSequenceParameterBufferHEVC seq{};
            seq.general_profile_idc = 1;
            seq.general_level_idc = uint8_t(level);
            seq.intra_period = seq.intra_idr_period = uint32_t(spec.keyInterval);
            seq.ip_period = 1;
            seq.bits_per_second = uint32_t(spec.bitrate);
            seq.pic_width_in_luma_samples = uint16_t(codedWidth);
            seq.pic_height_in_luma_samples = uint16_t(codedHeight);
            seq.seq_fields.bits.chroma_format_idc = 1;
            seq.seq_fields.bits.amp_enabled_flag = t.amp;
            seq.seq_fields.bits.sample_adaptive_offset_enabled_flag = t.sao;
            seq.seq_fields.bits.strong_intra_smoothing_enabled_flag = t.strong;
            seq.seq_fields.bits.sps_temporal_mvp_enabled_flag = t.temporal;
            seq.seq_fields.bits.low_delay_seq = 1;
            seq.log2_min_luma_coding_block_size_minus3 = uint8_t(t.minCb - 3);
            seq.log2_diff_max_min_luma_coding_block_size = uint8_t(t.ctb - t.minCb);
            seq.log2_min_transform_block_size_minus2 = uint8_t(t.minTb - 2);
            seq.log2_diff_max_min_transform_block_size = uint8_t(t.maxTb - t.minTb);
            seq.max_transform_hierarchy_depth_inter = uint8_t(t.depthInter);
            seq.max_transform_hierarchy_depth_intra = uint8_t(t.depthIntra);
            if (!buffer(VAEncSequenceParameterBufferType, &seq, sizeof seq) || !controls()) return false;
        }
        VAPictureHEVC previous{};
        previous.picture_id = ref;
        previous.pic_order_cnt = int32_t(index - 1);
        previous.flags = VA_PICTURE_HEVC_RPS_ST_CURR_BEFORE;
        VAPictureHEVC none{};
        none.picture_id = VA_INVALID_SURFACE;
        none.flags = VA_PICTURE_HEVC_INVALID;
        VAEncPictureParameterBufferHEVC pic{};
        pic.decoded_curr_pic.picture_id = recon;
        pic.decoded_curr_pic.pic_order_cnt = int32_t(index);
        std::fill(std::begin(pic.reference_frames), std::end(pic.reference_frames), none);
        if (!idr) pic.reference_frames[0] = previous;
        pic.coded_buf = coded[slot];
        pic.collocated_ref_pic_index = t.temporal && !idr ? 0 : 0xFF;
        pic.pic_init_qp = 26;
        pic.nal_unit_type = idr ? 19 : 1;
        pic.pic_fields.bits.idr_pic_flag = idr;
        pic.pic_fields.bits.coding_type = idr ? 1 : 2;
        pic.pic_fields.bits.reference_pic_flag = 1;
        pic.pic_fields.bits.cu_qp_delta_enabled_flag = t.cuQp;
        pic.pic_fields.bits.transform_skip_enabled_flag = t.transformSkip;
        pic.pic_fields.bits.sign_data_hiding_enabled_flag = t.signHiding;
        VAEncSliceParameterBufferHEVC slice{};
        const int size = 1 << t.ctb;
        slice.num_ctu_in_slice = uint32_t(((codedWidth + size - 1) >> t.ctb) * ((codedHeight + size - 1) >> t.ctb));
        slice.slice_type = idr ? 2 : 1;
        std::fill(std::begin(slice.ref_pic_list0), std::end(slice.ref_pic_list0), none);
        std::fill(std::begin(slice.ref_pic_list1), std::end(slice.ref_pic_list1), none);
        if (!idr) slice.ref_pic_list0[0] = previous;
        slice.max_num_merge_cand = 5;
        slice.slice_fields.bits.last_slice_of_pic_flag = 1;
        slice.slice_fields.bits.slice_sao_luma_flag = t.sao;
        slice.slice_fields.bits.slice_sao_chroma_flag = t.sao;
        slice.slice_fields.bits.slice_temporal_mvp_enabled_flag = t.temporal && !idr;
        slice.slice_fields.bits.collocated_from_l0_flag = 1;
        return buffer(VAEncPictureParameterBufferType, &pic, sizeof pic) && (!idr || sendHeaders()) && (!slices || sendHeader(VAEncPackedHeaderSlice, hevcSlice(idr, index))) &&
               buffer(VAEncSliceParameterBufferType, &slice, sizeof slice);
    }

    std::vector<uint8_t> hevcSlice(bool idr, int64_t index) const {
        avc::BitWriter w;
        w.put(1, 1);
        if (idr) w.put(0, 1);
        w.ue(0);
        w.ue(idr ? 2 : 1);
        if (!idr) {
            w.put(uint32_t(index & 255), 8);
            w.put(0, 1);
            w.ue(1);
            w.ue(0);
            w.ue(0);
            w.put(1, 1);
            if (tools.temporal) w.put(1, 1);
        }
        if (tools.sao) w.put(3, 2);
        if (!idr) {
            w.put(0, 1);
            w.ue(0);
        }
        w.se(0);
        w.trailing();
        return hevcNal(uint8_t((idr ? 19 : 1) << 1), 1, w.bytes);
    }

    void fill(const Picture& p, uint8_t* base, const VAImage& to) const {
        const size_t width = size_t(spec.width), pad = size_t(codedWidth) - width;
        for (int y = 0; y < codedHeight; ++y) {
            uint8_t* row = base + to.offsets[0] + size_t(y) * to.pitches[0];
            std::memcpy(row, p.plane[0] + size_t(std::min(y, spec.height - 1)) * p.stride[0], width);
            std::memset(row + width, row[width - 1], pad);
        }
        const int half = spec.width / 2;
        for (int y = 0; y < codedHeight / 2; ++y) {
            uint8_t* row = base + to.offsets[1] + size_t(y) * to.pitches[1];
            const size_t line = size_t(std::min(y, spec.height / 2 - 1));
            const uint8_t* u = p.plane[1] + line * p.stride[1];
            const uint8_t* v = p.plane[2] + line * p.stride[2];
            for (int x = 0; x < half; ++x) {
                row[2 * x] = u[x];
                row[2 * x + 1] = v[x];
            }
            for (int x = half; x < codedWidth / 2; ++x) {
                row[2 * x] = u[half - 1];
                row[2 * x + 1] = v[half - 1];
            }
        }
    }

    bool upload(const Picture& p, VASurfaceID surface) {
        if (p.bits != 8 || p.interleaved || !p.plane[0] || !p.plane[1] || !p.plane[2] || p.width != spec.width || p.height != spec.height) return false;
        VAImage derived{};
        if (derive && va->vaDeriveImage(va->display, surface, &derived) != VA_STATUS_SUCCESS) return false;
        if (derive && derived.format.fourcc != VA_FOURCC_NV12) {
            va->vaDestroyImage(va->display, derived.image_id);
            return false;
        }
        const VAImage& to = derive ? derived : image;
        void* mapped = nullptr;
        const bool mappedOk = va->vaMapBuffer(va->display, to.buf, &mapped) == VA_STATUS_SUCCESS && mapped;
        if (mappedOk) {
            fill(p, static_cast<uint8_t*>(mapped), to);
            va->vaUnmapBuffer(va->display, to.buf);
        }
        if (derive) {
            va->vaDestroyImage(va->display, derived.image_id);
            return mappedOk;
        }
        return mappedOk && va->vaPutImage(va->display, surface, image.image_id, 0, 0, unsigned(codedWidth), unsigned(codedHeight), 0, 0, unsigned(codedWidth),
                                          unsigned(codedHeight)) == VA_STATUS_SUCCESS;
    }

    bool uploads(const Picture& p) {
        const VASurfaceID surface = surfaces[0];
        for (bool mode : {true, false}) {
            derive = mode;
            if ((mode && !va->vaDeriveImage) || !upload(p, surface) || va->vaSyncSurface(va->display, surface) != VA_STATUS_SUCCESS ||
                va->vaGetImage(va->display, surface, 0, 0, unsigned(codedWidth), unsigned(codedHeight), image.image_id) != VA_STATUS_SUCCESS)
                continue;
            void* mapped = nullptr;
            if (va->vaMapBuffer(va->display, image.buf, &mapped) != VA_STATUS_SUCCESS || !mapped) continue;
            const uint8_t* base = static_cast<const uint8_t*>(mapped);
            bool same = true;
            for (int y : {0, spec.height / 3, spec.height - 1})
                for (int x : {0, spec.width / 2, spec.width - 1}) {
                    same = same && base[image.offsets[0] + size_t(y) * image.pitches[0] + size_t(x)] == p.plane[0][size_t(y) * p.stride[0] + size_t(x)];
                    const size_t at = image.offsets[1] + size_t(y / 2) * image.pitches[1] + size_t(x / 2) * 2;
                    same = same && base[at] == p.plane[1][size_t(y / 2) * p.stride[1] + size_t(x / 2)] && base[at + 1] == p.plane[2][size_t(y / 2) * p.stride[2] + size_t(x / 2)];
                }
            va->vaUnmapBuffer(va->display, image.buf);
            if (same) return true;
        }
        return false;
    }

    bool submit(VASurfaceID input) {
        const bool ok = va->vaBeginPicture(va->display, context, input) == VA_STATUS_SUCCESS &&
                        va->vaRenderPicture(va->display, context, pending.data(), int(pending.size())) == VA_STATUS_SUCCESS &&
                        va->vaEndPicture(va->display, context) == VA_STATUS_SUCCESS;
        for (VABufferID id : pending) va->vaDestroyBuffer(va->display, id);
        pending.clear();
        return ok;
    }

    bool push(const Picture& picture, int64_t pts, int64_t duration, const Out& out) {
        if (flight.size() >= size_t(depth) && !retire(out)) return false;
        const int slot = int(count % depth);
        if (!upload(picture, surfaces[slot])) return false;
        const int64_t index = count % spec.keyInterval;
        const bool idr = index == 0;
        if (idr) ++idrs;
        const VASurfaceID recon = surfaces[depth + count % recons];
        const VASurfaceID ref = surfaces[depth + (count + recons - 1) % recons];
        const bool ok = hevc ? hevcPicture(index, idr, recon, ref, slot) : avcPicture(index, idr, recon, ref, slot);
        if (!ok) return false;
        if (!submit(surfaces[slot])) return lose();
        flight.push_back({slot, pts, duration, idr});
        ++count;
        return true;
    }

    bool retire(const Out& out) {
        const Job job = flight.front();
        flight.pop_front();
        const VASurfaceID input = surfaces[job.slot];
        VAStatus synced = va->vaSyncSurface2 ? va->vaSyncSurface2(va->display, input, 2000000000ull) : VA_STATUS_ERROR_UNIMPLEMENTED;
        if (synced == VA_STATUS_ERROR_UNIMPLEMENTED) synced = va->vaSyncSurface(va->display, input);
        if (synced != VA_STATUS_SUCCESS) return lose();
        void* mapped = nullptr;
        if (va->vaMapBuffer(va->display, coded[job.slot], &mapped) != VA_STATUS_SUCCESS || !mapped) return false;
        std::vector<uint8_t> bytes;
        for (auto* s = static_cast<VACodedBufferSegment*>(mapped); s; s = static_cast<VACodedBufferSegment*>(s->next)) {
            const uint8_t* data = static_cast<const uint8_t*>(s->buf);
            if (data && s->size) bytes.insert(bytes.end(), data, data + s->size);
        }
        va->vaUnmapBuffer(va->display, coded[job.slot]);
        return !bytes.empty() && out(bytes, job);
    }

    bool drain(const Out& out) {
        while (!flight.empty())
            if (!retire(out)) return false;
        return true;
    }

    bool pack(std::vector<uint8_t>& bytes, const Job& job, const PacketSink& sink) const {
        Packet p;
        annexNals(bytes.data(), bytes.size(), [&](const uint8_t* unit, size_t size) {
            if (size < (hevc ? 2u : 1u)) return;
            const int type = hevc ? (unit[0] >> 1) & 63 : unit[0] & 31;
            const bool extra = hevc ? type == 35 || type == 38 || type == 39 || type == 40 : type == 6 || type == 9 || type == 12;
            const bool header = hevc ? type >= 32 && type <= 34 : type == 7 || type == 8;
            const auto same = [&](const std::vector<uint8_t>& k) { return k.size() == size && std::equal(k.begin(), k.end(), unit); };
            if (extra || (header && std::any_of(known.begin(), known.end(), same))) return;
            const uint8_t prefix[4] = {uint8_t(size >> 24), uint8_t(size >> 16), uint8_t(size >> 8), uint8_t(size)};
            p.data.insert(p.data.end(), prefix, prefix + 4);
            p.data.insert(p.data.end(), unit, unit + size);
        });
        if (p.data.empty()) return false;
        p.pts = p.dts = job.pts;
        p.duration = uint32_t(std::max<int64_t>(0, job.duration));
        p.sync = job.idr;
        sink(std::move(p));
        return true;
    }

    bool trial(std::string& why) {
        const size_t luma = size_t(spec.width) * size_t(spec.height), chroma = size_t(spec.width / 2) * size_t(spec.height / 2);
        std::vector<uint8_t> planes(luma + 2 * chroma, 100);
        std::fill(planes.begin() + long(luma + chroma), planes.end(), 150);
        for (int y = 0; y < spec.height; ++y)
            for (int x = 0; x < spec.width; ++x) planes[size_t(y) * size_t(spec.width) + size_t(x)] = uint8_t(16 + (x + 2 * y) % 220);
        Picture p;
        p.width = spec.width;
        p.height = spec.height;
        p.chromaWidth = spec.width / 2;
        p.chromaHeight = spec.height / 2;
        p.plane[0] = planes.data();
        p.plane[1] = p.plane[0] + luma;
        p.plane[2] = p.plane[1] + chroma;
        p.stride[0] = size_t(spec.width);
        p.stride[1] = p.stride[2] = size_t(spec.width / 2);
        if (!uploads(p)) return fail(why, "the driver does not take pictures in");
        std::vector<std::vector<uint8_t>> pictures;
        const Out keep = [&](std::vector<uint8_t>& bytes, const Job&) {
            pictures.push_back(std::move(bytes));
            return true;
        };
        for (int n = 0; n < trialPictures; ++n)
            if (!push(p, n, 1, keep)) return fail(why, "the encoder refused a picture");
        if (!drain(keep) || pictures.size() != size_t(trialPictures)) return fail(why, "the encoder gave no pictures");
        NalList vps, sps, pps;
        annexNals(pictures[0].data(), pictures[0].size(), [&](const uint8_t* unit, size_t size) {
            if (size < 3) return;
            const int type = hevc ? (unit[0] >> 1) & 63 : unit[0] & 31;
            NalList* list = hevc ? (type == 32 ? &vps : type == 33 ? &sps : type == 34 ? &pps : nullptr) : (type == 7 ? &sps : type == 8 ? &pps : nullptr);
            if (list) list->emplace_back(unit, unit + size);
        });
        if (sps.empty() || pps.empty() || (hevc && vps.empty())) return fail(why, "the encoder wrote no parameter sets");
        known = vps;
        known.insert(known.end(), sps.begin(), sps.end());
        known.insert(known.end(), pps.begin(), pps.end());
        const auto fits = [&](const std::vector<uint8_t>& unit) {
            const VideoInfo info = hevc ? parseHevcSps(unit.data(), unit.size()) : parseAvcSps(unit.data(), unit.size());
            return info.valid && info.width == spec.width && info.height == spec.height;
        };
        std::vector<uint8_t> own = hevc ? hevcSps(sps[0], spec, rate) : avcSps(sps[0], spec, rate);
        if (!own.empty() && fits(own)) sps[0] = std::move(own);
        else if (!fits(sps[0])) return fail(why, "the encoder wrote a picture size FFamp cannot crop");
        configBytes = hevc ? buildHevcConfig(vps, sps, pps) : buildAvcConfig(sps, pps);
        if (configBytes.empty()) return fail(why, "the encoder wrote parameter sets FFamp cannot read");
        return true;
    }
};

bool VaEncoder::open(const EncodeSpec& wanted, std::string& why) {
    spec = wanted;
    spec.keyInterval = std::max(1, spec.keyInterval);
    hevc = spec.hevc;
    va = vaapi();
    if (!va || !va->vaGetConfigAttributes || !va->vaPutImage) return fail(why, "VA-API is not available on this system");
    use = choice(hevc);
    if (broken[hevc]) return fail(why, "the driver failed an earlier encode");
    if (use.profile == VAProfileNone) return fail(why, hevc ? "the driver has no HEVC encoder" : "the driver has no H.264 encoder");
    if (spec.width % 2 || spec.height % 2) return fail(why, "the encoder needs an even width and height");
    if (spec.bitrate <= 0) return fail(why, "the encoder needs a bitrate");
    rate = rateOf(spec.fps);
    VAConfigAttrib asked[8] = {{VAConfigAttribRTFormat, 0},         {VAConfigAttribRateControl, 0},      {VAConfigAttribMaxPictureWidth, 0},
                               {VAConfigAttribMaxPictureHeight, 0}, {VAConfigAttribEncPackedHeaders, 0}, {VAConfigAttribMaxFrameSize, 0},
                               {VAConfigAttribEncHEVCFeatures, 0},  {VAConfigAttribEncHEVCBlockSizes, 0}};
    if (va->vaGetConfigAttributes(va->display, use.profile, use.entry, asked, hevc ? 8 : 6) != VA_STATUS_SUCCESS) return fail(why, "the driver gave no encoder attributes");
    const auto value = [&](int i, uint32_t otherwise) { return asked[i].value == VA_ATTRIB_NOT_SUPPORTED ? otherwise : asked[i].value; };
    if (!(value(0, 0) & VA_RT_FORMAT_YUV420)) return fail(why, "the encoder takes no 4:2:0 pictures");
    const uint32_t modes = value(1, 0);
    const uint32_t control = modes & VA_RC_VBR ? VA_RC_VBR : modes & VA_RC_CBR ? VA_RC_CBR : 0;
    if (!control) return fail(why, "the encoder has no bitrate control");
    const uint32_t both = VA_ENC_PACKED_HEADER_SEQUENCE | VA_ENC_PACKED_HEADER_PICTURE;
    packed = (value(4, 0) & both) == both;
    slices = packed && hevc && (value(4, 0) & VA_ENC_PACKED_HEADER_SLICE);
    VAConfigAttribValMaxFrameSize most{};
    most.value = value(5, 0);
    capped = most.bits.max_frame_size;
    if (hevc) {
        if (asked[6].value != VA_ATTRIB_NOT_SUPPORTED && asked[7].value != VA_ATTRIB_NOT_SUPPORTED) {
            VAConfigAttribValEncHEVCFeatures f{};
            VAConfigAttribValEncHEVCBlockSizes b{};
            f.value = asked[6].value;
            b.value = asked[7].value;
            tools.ctb = int(b.bits.log2_max_coding_tree_block_size_minus3) + 3;
            tools.minCb = int(b.bits.log2_min_luma_coding_block_size_minus3) + 3;
            tools.minTb = int(b.bits.log2_min_luma_transform_block_size_minus2) + 2;
            tools.maxTb = int(b.bits.log2_max_luma_transform_block_size_minus2) + 2;
            tools.depthInter = int(b.bits.max_max_transform_hierarchy_depth_inter);
            tools.depthIntra = int(b.bits.max_max_transform_hierarchy_depth_intra);
            tools.amp = f.bits.amp != VA_FEATURE_NOT_SUPPORTED;
            tools.sao = f.bits.sao != VA_FEATURE_NOT_SUPPORTED;
            tools.temporal = f.bits.temporal_mvp == VA_FEATURE_REQUIRED;
            tools.strong = f.bits.strong_intra_smoothing != VA_FEATURE_NOT_SUPPORTED;
            tools.cuQp = f.bits.cu_qp_delta != VA_FEATURE_NOT_SUPPORTED;
            tools.transformSkip = (f.bits.transform_skip & VA_FEATURE_REQUIRED) != 0;
            tools.signHiding = (f.bits.sign_data_hiding & VA_FEATURE_REQUIRED) != 0;
        }
    }
    const int align = hevc ? 1 << tools.ctb : 16;
    codedWidth = (spec.width + align - 1) & -align;
    codedHeight = (spec.height + align - 1) & -align;
    if (value(2, 16384) < uint32_t(codedWidth) || value(3, 16384) < uint32_t(codedHeight)) return fail(why, "the picture is larger than the encoder allows");
    const double fps = double(rate.num) / rate.den;
    level = hevc ? hevcLevel(codedWidth, codedHeight, fps, spec.bitrate) : avc::pickLevel(codedWidth / 16, codedHeight / 16, fps, spec.bitrate, 1).idc;
    makeHeaders();
    VAConfigAttrib chosen[3] = {{VAConfigAttribRTFormat, VA_RT_FORMAT_YUV420}, {VAConfigAttribRateControl, control}, {VAConfigAttribEncPackedHeaders, slices ? both | VA_ENC_PACKED_HEADER_SLICE : both}};
    if (va->vaCreateConfig(va->display, use.profile, use.entry, chosen, packed ? 3 : 2, &setup) != VA_STATUS_SUCCESS) {
        setup = VA_INVALID_ID;
        return fail(why, "the encoder refused its configuration");
    }
    VASurfaceAttrib pixels{};
    pixels.type = VASurfaceAttribPixelFormat;
    pixels.flags = VA_SURFACE_ATTRIB_SETTABLE;
    pixels.value.type = VAGenericValueTypeInteger;
    pixels.value.value.i = int(VA_FOURCC_NV12);
    if (va->vaCreateSurfaces(va->display, VA_RT_FORMAT_YUV420, unsigned(codedWidth), unsigned(codedHeight), surfaces, depth + recons, &pixels, 1) != VA_STATUS_SUCCESS)
        return fail(why, "the driver made no surfaces");
    made = true;
    VAImageFormat format{};
    format.fourcc = VA_FOURCC_NV12;
    format.byte_order = VA_LSB_FIRST;
    format.bits_per_pixel = 12;
    if (va->vaCreateImage(va->display, &format, codedWidth, codedHeight, &image) != VA_STATUS_SUCCESS) return fail(why, "the driver made no upload image");
    imaged = true;
    if (!start()) return fail(why, "the encoder refused a context");
    if (!trial(why)) return false;
    count = idrs = 0;
    return true;
}

bool works(bool hevc) {
    if (choice(hevc).profile == VAProfileNone) return false;
    EncodeSpec spec;
    spec.width = 640;
    spec.height = 360;
    spec.timescale = 30;
    spec.bitrate = 1000000;
    spec.hevc = hevc;
    spec.codec = hevc ? fourcc("hvc1") : fourcc("avc1");
    VaEncoder encoder;
    std::string why;
    return encoder.open(spec, why);
}

}

bool systemVideoEncoder(bool hevc) {
    if (std::getenv("FFAMP_NO_SYSTEM_ENCODER")) return false;
    static const bool avc = works(false), hev = works(true);
    return hevc ? hev : avc;
}

std::unique_ptr<SoftEncoder> openVaapiEncoder(const EncodeSpec& spec, std::string* error) {
    if (std::getenv("FFAMP_NO_SYSTEM_ENCODER")) return nullptr;
    auto encoder = std::make_unique<VaEncoder>();
    std::string why;
    if (encoder->open(spec, why)) return encoder;
    if (error) *error = spec.hevc && !systemVideoEncoder(true) ? std::string("this system has no HEVC encoder") : "VA-API: " + why;
    return nullptr;
}

}
#endif
