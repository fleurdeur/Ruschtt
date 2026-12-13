#include "frames.h"
#include "own_video.h"
#include <algorithm>
#include <cstring>

namespace absent {

std::unique_ptr<SoftDecoder> openStillDecoder(std::string* error);

namespace {

int64_t nearestRatio(int64_t value, int64_t times, int64_t over) { return over > 0 ? (value * times * 2 + over) / (over * 2) : 0; }

}

bool coverArt(const std::string& path, int maxSide, PixelLayout layout, std::vector<uint8_t>& out, int& width, int& height, std::string* error) {
    auto fail = [&](const char* text) {
        if (error) *error = text;
        return false;
    };
    if (maxSide < 1 || layout == PixelLayout::Gray) return fail("bad picture size or layout");
    auto reader = Reader::open(path, error);
    if (!reader) return false;
    const std::vector<uint8_t>& bytes = reader->attachedPicture();
    if (bytes.empty()) return fail("no picture in this file");
    const bool png = bytes.size() > 8 && memcmp(bytes.data(), "\x89PNG\r\n\x1a\n", 8) == 0;
    std::string problem;
    auto decoder = png ? openPng(&problem) : openStillDecoder(&problem);
    if (!decoder) return fail("pictures of this kind are not decoded on this system");
    bool done = false;
    decoder->decode(bytes.data(), bytes.size(), 0, [&](const Picture& p) {
        if (done || p.width < 1 || p.height < 1) return;
        const int64_t boxWidth = std::min(maxSide, p.width), boxHeight = std::min(maxSide, p.height);
        width = int(std::clamp<int64_t>(std::min(nearestRatio(boxHeight, p.width, p.height), boxWidth), 1, boxWidth));
        height = int(std::clamp<int64_t>(std::min(nearestRatio(boxWidth, p.height, p.width), boxHeight), 1, boxHeight));
        done = pictureToLayout(p, width, height, layout, out);
    });
    return done || fail("the picture did not decode");
}

}
