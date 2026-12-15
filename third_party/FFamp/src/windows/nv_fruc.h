#pragma once

#include <cstdint>
#include <memory>
#include <string>
#include <vector>

namespace absent {

class NvFruc {
public:
    virtual ~NvFruc() = default;
    virtual bool start(const uint8_t* frame, double timestamp) = 0;
    virtual bool next(const uint8_t* frame, double timestamp, double middleTime, std::vector<uint8_t>& out) = 0;
    virtual const std::string& error() const = 0;
};

bool nvFrucAvailable();
std::unique_ptr<NvFruc> openNvFruc(int width, int height, std::string* error);

}
