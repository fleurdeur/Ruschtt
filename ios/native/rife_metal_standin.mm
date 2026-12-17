// Stand-in for the macOS Metal RIFE implementation while the iOS port is
// being completed: the CPU path in ai_desktop.cpp stays in charge.
#include "net.h"

struct RifeMetal;

RifeMetal* RifeMetalOpen(const ncnn::Net&, int, int) { return nullptr; }

bool RifeMetalRun(RifeMetal*, const ncnn::Mat&, const ncnn::Mat&, const ncnn::Mat&, ncnn::Mat&, ncnn::Mat&) { return false; }

void RifeMetalClose(RifeMetal*) {}
