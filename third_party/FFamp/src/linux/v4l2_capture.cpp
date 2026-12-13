#include "../capture.h"
#include <algorithm>
#include <atomic>
#include <cerrno>
#include <cmath>
#include <cstring>
#include <dirent.h>
#include <dlfcn.h>
#include <fcntl.h>
#include <fstream>
#include <linux/videodev2.h>
#include <poll.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <thread>
#include <unistd.h>

namespace absent {

std::unique_ptr<SoftDecoder> openStillDecoder(std::string* error);

namespace {

struct PulseSpec {
    int format;
    uint32_t rate;
    uint8_t channels;
};

struct SoundCalls {
    void* (*pulseNew)(const char*, const char*, int, const char*, const char*, const PulseSpec*, const void*, const void*, int*) = nullptr;
    int (*pulseRead)(void*, void*, size_t, int*) = nullptr;
    uint64_t (*pulseLatency)(void*, int*) = nullptr;
    void (*pulseFree)(void*) = nullptr;
    int (*alsaOpen)(void**, const char*, int, int) = nullptr;
    int (*alsaSetup)(void*, int, int, unsigned, unsigned, int, unsigned) = nullptr;
    long (*alsaRead)(void*, void*, unsigned long) = nullptr;
    int (*alsaRecover)(void*, int, int) = nullptr;
    int (*alsaWait)(void*, int) = nullptr;
    int (*alsaStart)(void*) = nullptr;
    int (*alsaClose)(void*) = nullptr;
    bool pulse = false;
    bool alsa = false;
};

const SoundCalls& soundCalls() {
    static SoundCalls calls = [] {
        SoundCalls c;
        if (void* library = dlopen("libpulse-simple.so.0", RTLD_NOW)) {
            c.pulseNew = reinterpret_cast<decltype(c.pulseNew)>(dlsym(library, "pa_simple_new"));
            c.pulseRead = reinterpret_cast<decltype(c.pulseRead)>(dlsym(library, "pa_simple_read"));
            c.pulseLatency = reinterpret_cast<decltype(c.pulseLatency)>(dlsym(library, "pa_simple_get_latency"));
            c.pulseFree = reinterpret_cast<decltype(c.pulseFree)>(dlsym(library, "pa_simple_free"));
            c.pulse = c.pulseNew && c.pulseRead && c.pulseLatency && c.pulseFree;
        }
        if (void* library = dlopen("libasound.so.2", RTLD_NOW)) {
            c.alsaOpen = reinterpret_cast<decltype(c.alsaOpen)>(dlsym(library, "snd_pcm_open"));
            c.alsaSetup = reinterpret_cast<decltype(c.alsaSetup)>(dlsym(library, "snd_pcm_set_params"));
            c.alsaRead = reinterpret_cast<decltype(c.alsaRead)>(dlsym(library, "snd_pcm_readi"));
            c.alsaRecover = reinterpret_cast<decltype(c.alsaRecover)>(dlsym(library, "snd_pcm_recover"));
            c.alsaClose = reinterpret_cast<decltype(c.alsaClose)>(dlsym(library, "snd_pcm_close"));
            c.alsaWait = reinterpret_cast<decltype(c.alsaWait)>(dlsym(library, "snd_pcm_wait"));
            c.alsaStart = reinterpret_cast<decltype(c.alsaStart)>(dlsym(library, "snd_pcm_start"));
            c.alsa = c.alsaOpen && c.alsaSetup && c.alsaRead && c.alsaRecover && c.alsaClose && c.alsaWait && c.alsaStart;
        }
        return c;
    }();
    return calls;
}

std::string firstLine(const std::string& path) {
    std::ifstream file(path);
    std::string line;
    std::getline(file, line);
    while (!line.empty() && (line.back() == '\n' || line.back() == ' ')) line.pop_back();
    return line;
}

int xioctl(int fd, unsigned long request, void* argument) {
    int result;
    do result = ioctl(fd, request, argument);
    while (result < 0 && errno == EINTR);
    return result;
}

bool usable(uint32_t format) {
    return format == V4L2_PIX_FMT_YUYV || format == V4L2_PIX_FMT_NV12 || format == V4L2_PIX_FMT_YUV420 || format == V4L2_PIX_FMT_MJPEG || format == V4L2_PIX_FMT_JPEG;
}

struct Camera {
    int fd = -1;
    uint32_t format = 0;
    int width = 0;
    int height = 0;
    int stride = 0;
    std::vector<std::pair<void*, size_t>> buffers;
    std::vector<uint8_t> planar;
    std::unique_ptr<SoftDecoder> jpeg;

    ~Camera() {
        if (fd >= 0) {
            v4l2_buf_type type = V4L2_BUF_TYPE_VIDEO_CAPTURE;
            xioctl(fd, VIDIOC_STREAMOFF, &type);
        }
        for (auto& buffer : buffers) munmap(buffer.first, buffer.second);
        if (fd >= 0) close(fd);
    }

    bool open(const std::string& path, std::string& problem) {
        fd = ::open(path.c_str(), O_RDWR | O_NONBLOCK | O_CLOEXEC);
        if (fd < 0) {
            problem = errno == EACCES ? "no permission to open " + path + " (add the user to the video group)" : "no camera with the id " + path;
            return false;
        }
        v4l2_capability caps{};
        if (xioctl(fd, VIDIOC_QUERYCAP, &caps) < 0) {
            problem = path + " is not a camera";
            return false;
        }
        const uint32_t can = caps.capabilities & V4L2_CAP_DEVICE_CAPS ? caps.device_caps : caps.capabilities;
        if (!(can & V4L2_CAP_VIDEO_CAPTURE) || !(can & V4L2_CAP_STREAMING)) {
            problem = path + " does not stream pictures";
            return false;
        }
        v4l2_format shape{};
        shape.type = V4L2_BUF_TYPE_VIDEO_CAPTURE;
        if (xioctl(fd, VIDIOC_G_FMT, &shape) < 0) {
            problem = "the camera format could not be read";
            return false;
        }
        if (!usable(shape.fmt.pix.pixelformat)) {
            for (uint32_t wanted : {uint32_t(V4L2_PIX_FMT_YUYV), uint32_t(V4L2_PIX_FMT_MJPEG)}) {
                shape.fmt.pix.pixelformat = wanted;
                if (xioctl(fd, VIDIOC_S_FMT, &shape) == 0 && usable(shape.fmt.pix.pixelformat)) break;
            }
        }
        format = shape.fmt.pix.pixelformat;
        width = int(shape.fmt.pix.width);
        height = int(shape.fmt.pix.height);
        stride = int(shape.fmt.pix.bytesperline);
        if (!usable(format) || width <= 0 || height <= 0 || width > 16384 || height > 16384) {
            problem = "the camera gives pictures in a layout that is not supported";
            return false;
        }
        if (format == V4L2_PIX_FMT_MJPEG || format == V4L2_PIX_FMT_JPEG) {
            jpeg = openStillDecoder(&problem);
            if (!jpeg) return false;
        }
        v4l2_requestbuffers request{};
        request.count = 4;
        request.type = V4L2_BUF_TYPE_VIDEO_CAPTURE;
        request.memory = V4L2_MEMORY_MMAP;
        if (xioctl(fd, VIDIOC_REQBUFS, &request) < 0 || request.count < 2) {
            problem = "the camera gave no picture buffers";
            return false;
        }
        for (uint32_t i = 0; i < request.count; ++i) {
            v4l2_buffer buffer{};
            buffer.type = V4L2_BUF_TYPE_VIDEO_CAPTURE;
            buffer.memory = V4L2_MEMORY_MMAP;
            buffer.index = i;
            if (xioctl(fd, VIDIOC_QUERYBUF, &buffer) < 0) return false;
            void* mapped = mmap(nullptr, buffer.length, PROT_READ | PROT_WRITE, MAP_SHARED, fd, buffer.m.offset);
            if (mapped == MAP_FAILED) {
                problem = "the camera buffers could not be mapped";
                return false;
            }
            buffers.emplace_back(mapped, buffer.length);
            if (xioctl(fd, VIDIOC_QBUF, &buffer) < 0) return false;
        }
        v4l2_buf_type type = V4L2_BUF_TYPE_VIDEO_CAPTURE;
        if (xioctl(fd, VIDIOC_STREAMON, &type) < 0) {
            problem = "the camera did not start";
            return false;
        }
        return true;
    }

    bool picture(const uint8_t* data, size_t size, const std::function<void(const Picture&)>& use) {
        Picture p;
        p.width = width;
        p.height = height;
        p.chromaWidth = (width + 1) / 2;
        p.chromaHeight = (height + 1) / 2;
        const size_t pitch = size_t(stride > 0 ? stride : (format == V4L2_PIX_FMT_YUYV ? width * 2 : width));
        if (format == V4L2_PIX_FMT_MJPEG || format == V4L2_PIX_FMT_JPEG) {
            bool shown = false;
            jpeg->decode(data, size, 0, [&](const Picture& decoded) {
                use(decoded);
                shown = true;
            });
            return shown;
        }
        if (format == V4L2_PIX_FMT_YUYV) {
            if (size < pitch * size_t(height)) return false;
            const size_t cw = size_t(p.chromaWidth), ch = size_t(p.chromaHeight);
            planar.resize(size_t(width) * size_t(height) + 2 * cw * ch);
            uint8_t* luma = planar.data();
            uint8_t* blue = luma + size_t(width) * size_t(height);
            uint8_t* red = blue + cw * ch;
            for (int y = 0; y < height; ++y) {
                const uint8_t* row = data + size_t(y) * pitch;
                for (int x = 0; x < width; ++x) luma[size_t(y) * size_t(width) + size_t(x)] = row[size_t(x) * 2];
                if (y & 1) continue;
                const uint8_t* below = y + 1 < height ? row + pitch : row;
                for (int x = 0; x < p.chromaWidth; ++x) {
                    blue[size_t(y / 2) * cw + size_t(x)] = uint8_t((row[size_t(x) * 4 + 1] + below[size_t(x) * 4 + 1] + 1) / 2);
                    red[size_t(y / 2) * cw + size_t(x)] = uint8_t((row[size_t(x) * 4 + 3] + below[size_t(x) * 4 + 3] + 1) / 2);
                }
            }
            p.plane[0] = luma;
            p.plane[1] = blue;
            p.plane[2] = red;
            p.stride[0] = size_t(width);
            p.stride[1] = p.stride[2] = cw;
        } else if (format == V4L2_PIX_FMT_NV12) {
            if (size < pitch * size_t(height + p.chromaHeight)) return false;
            p.interleaved = true;
            p.plane[0] = data;
            p.plane[1] = data + pitch * size_t(height);
            p.stride[0] = p.stride[1] = pitch;
        } else {
            const size_t half = pitch / 2;
            if (size < pitch * size_t(height) + 2 * half * size_t(p.chromaHeight)) return false;
            p.plane[0] = data;
            p.plane[1] = data + pitch * size_t(height);
            p.plane[2] = p.plane[1] + half * size_t(p.chromaHeight);
            p.stride[0] = pitch;
            p.stride[1] = p.stride[2] = half;
        }
        use(p);
        return true;
    }
};

struct Microphone {
    void* pulse = nullptr;
    void* alsa = nullptr;
    double first = -1, drift = 0;
    int64_t counted = 0;

    double clock(double estimate, long got) {
        if (first < 0) first = estimate, drift = 0;
        double at = first + double(counted) / 48000;
        drift += (estimate - at - drift) * std::min(1.0, double(got) / 48000);
        if (std::fabs(drift) > 0.03) {
            first += drift;
            at += drift;
            drift = 0;
        }
        counted += got;
        return at;
    }

    ~Microphone() {
        const SoundCalls& c = soundCalls();
        if (pulse) c.pulseFree(pulse);
        if (alsa) c.alsaClose(alsa);
    }

    bool open(const std::string& id, std::string& problem) {
        const SoundCalls& c = soundCalls();
        if (c.alsa && c.alsaOpen(&alsa, id.c_str(), 1, 1) == 0) {
            if (c.alsaSetup(alsa, 2, 3, 2, 48000, 1, 200000) == 0 && c.alsaStart(alsa) == 0) return true;
            c.alsaClose(alsa);
            alsa = nullptr;
        }
        if (c.pulse) {
            const PulseSpec spec{3, 48000, 2};
            int code = 0;
            pulse = c.pulseNew(nullptr, "AbsentMotion", 2, id == "default" ? nullptr : id.c_str(), "camera", &spec, nullptr, nullptr, &code);
            if (pulse) return true;
        }
        problem = c.pulse || c.alsa ? "no microphone with the id " + id : "no sound system found (PulseAudio or ALSA)";
        return false;
    }

    long read(int16_t* pcm, size_t frames, double& seconds) {
        const SoundCalls& c = soundCalls();
        if (pulse) {
            int code = 0;
            if (c.pulseRead(pulse, pcm, frames * 4, &code) < 0) return -1;
            const uint64_t waiting = c.pulseLatency(pulse, &code);
            seconds = clock(steadySeconds() - double(waiting) / 1e6 - double(frames) / 48000, long(frames));
            return long(frames);
        }
        const int ready = c.alsaWait(alsa, 100);
        if (ready == 0) return 0;
        long got = ready < 0 ? ready : c.alsaRead(alsa, pcm, frames);
        if (got == -EAGAIN) return 0;
        if (got < 0) {
            if (c.alsaRecover(alsa, int(got), 1) < 0) return -1;
            c.alsaStart(alsa);
            first = -1;
            counted = 0;
            return 0;
        }
        seconds = clock(steadySeconds() - double(std::max<long>(got, 0)) / 48000, std::max<long>(got, 0));
        return got;
    }
};

}

std::vector<CaptureDevice> captureDevices() {
    std::vector<std::pair<int, std::string>> nodes;
    if (DIR* folder = opendir("/sys/class/video4linux")) {
        while (dirent* entry = readdir(folder)) {
            const std::string name = entry->d_name;
            if (name.rfind("video", 0) == 0 && name.size() > 5 && name.find_first_not_of("0123456789", 5) == std::string::npos) nodes.emplace_back(atoi(name.c_str() + 5), name);
        }
        closedir(folder);
    }
    std::sort(nodes.begin(), nodes.end());
    std::vector<CaptureDevice> list;
    for (const auto& node : nodes) {
        const std::string base = "/sys/class/video4linux/" + node.second + "/";
        const std::string index = firstLine(base + "index");
        if (!index.empty() && index != "0") continue;
        CaptureDevice device;
        device.id = "/dev/" + node.second;
        device.name = firstLine(base + "name");
        if (device.name.empty()) device.name = node.second;
        device.video = true;
        list.push_back(device);
    }
    const SoundCalls& sound = soundCalls();
    if (sound.pulse || sound.alsa) list.push_back(CaptureDevice{"default", "Default microphone", false});
    return list;
}

CaptureAccess captureAccess(bool) { return CaptureAccess::Authorized; }

struct CaptureSession::Impl {
    std::unique_ptr<CaptureRecorder> recorder;
    std::unique_ptr<TestSource> test;
    std::unique_ptr<Camera> camera;
    std::unique_ptr<Microphone> microphone;
    std::atomic<bool> stop{false};
    std::thread pictures;
    std::thread sounds;

    void watch() {
        while (!stop) {
            pollfd wait{camera->fd, POLLIN, 0};
            const int ready = poll(&wait, 1, 200);
            if (ready < 0 && errno != EINTR) {
                recorder->fail("the camera stopped");
                return;
            }
            if (ready <= 0) continue;
            v4l2_buffer buffer{};
            buffer.type = V4L2_BUF_TYPE_VIDEO_CAPTURE;
            buffer.memory = V4L2_MEMORY_MMAP;
            if (xioctl(camera->fd, VIDIOC_DQBUF, &buffer) < 0) {
                if (errno == EAGAIN) continue;
                recorder->fail("the camera stopped");
                return;
            }
            const bool steady = (buffer.flags & V4L2_BUF_FLAG_TIMESTAMP_MASK) == V4L2_BUF_FLAG_TIMESTAMP_MONOTONIC;
            const double seconds = steady ? double(buffer.timestamp.tv_sec) + double(buffer.timestamp.tv_usec) / 1e6 : steadySeconds();
            if (buffer.index < camera->buffers.size() && !(buffer.flags & V4L2_BUF_FLAG_ERROR)) {
                const auto& mapped = camera->buffers[buffer.index];
                camera->picture(static_cast<const uint8_t*>(mapped.first), std::min<size_t>(buffer.bytesused, mapped.second),
                                [&](const Picture& p) { recorder->video(p, nullptr, seconds); });
            }
            if (xioctl(camera->fd, VIDIOC_QBUF, &buffer) < 0) {
                recorder->fail("the camera stopped");
                return;
            }
        }
    }

    void listen() {
        std::vector<int16_t> pcm(1024 * 2);
        while (!stop) {
            double seconds = 0;
            const long got = microphone->read(pcm.data(), 1024, seconds);
            if (got < 0) {
                recorder->fail("the microphone stopped");
                return;
            }
            if (got > 0) recorder->audio(pcm.data(), size_t(got), 48000, 2, seconds);
        }
    }

    void halt() {
        test.reset();
        stop = true;
        if (pictures.joinable()) pictures.join();
        if (sounds.joinable()) sounds.join();
        camera.reset();
        microphone.reset();
    }

    ~Impl() { halt(); }
};

CaptureSession::CaptureSession() : impl(new Impl) {}
CaptureSession::~CaptureSession() = default;

std::unique_ptr<CaptureSession> CaptureSession::open(const CaptureSpec& spec, std::string* error) {
    auto fail = [&](const std::string& text) {
        if (error) *error = text;
        return nullptr;
    };
    bool test = false;
    if (!checkCapture(spec, test, error)) return nullptr;
    const bool sound = !spec.audio.empty();
    const bool pictures = !spec.video.empty();
    std::unique_ptr<CaptureSession> out(new CaptureSession);
    Impl& s = *out->impl;
    s.recorder = std::make_unique<CaptureRecorder>(spec, sound);
    if (test) {
        s.test = std::make_unique<TestSource>(*s.recorder, sound);
        return out;
    }
    std::string problem;
    if (pictures) {
        std::string path = spec.video;
        if (path == "default") {
            for (const CaptureDevice& device : captureDevices()) {
                if (device.video) {
                    path = device.id;
                    break;
                }
            }
        }
        s.camera = std::make_unique<Camera>();
        if (!s.camera->open(path, problem)) return fail(problem);
    }
    if (sound && !spec.record.empty()) {
        s.microphone = std::make_unique<Microphone>();
        if (!s.microphone->open(spec.audio, problem)) return fail(problem);
    }
    if (s.camera) s.pictures = std::thread([&s] { s.watch(); });
    if (s.microphone) s.sounds = std::thread([&s] { s.listen(); });
    return out;
}

bool CaptureSession::failed(std::string* error) const { return impl->recorder->failed(error); }
CaptureTotals CaptureSession::totals() const { return impl->recorder->totals(); }

bool CaptureSession::finish(std::string* error) {
    impl->halt();
    return impl->recorder->finish(error);
}

}
