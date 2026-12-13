#pragma once
#include <cstddef>
#include <functional>

namespace absent {

size_t parallelWidth();
int encoderThreads();
void parallelFor(size_t count, const std::function<void(size_t)>& job);

}
