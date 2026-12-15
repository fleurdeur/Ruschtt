#ifndef NOMINMAX
#define NOMINMAX
#endif
#include "nv_fruc.h"

#include <windows.h>

#include <cstdio>
#include <cstring>
#include <mutex>

namespace absent {
namespace {

using NvFrucHandle = void*;

constexpr int kResourceCuda = 0;
constexpr int kSurfaceNv12 = 0;
constexpr int kCudaResourceArray = 1;

struct NvFrucFrameData {
    void* frame = nullptr;
    double timestamp = 0;
    size_t surfacePitch = 0;
    void* repeated = nullptr;
    uint32_t reserved[32] = {};
};

union NvFrucSyncWait {
    struct { uint64_t fence; } fenceWait;
    struct { uint64_t render; uint64_t interpolated; } mutexWait;
};

union NvFrucSyncSignal {
    struct { uint64_t fence; } fenceSignal;
    struct { uint64_t render; uint64_t interpolated; } mutexSignal;
};

struct NvFrucProcessIn {
    NvFrucFrameData input;
    uint32_t skipWarp : 1;
    NvFrucSyncWait wait;
    uint32_t reserved[32] = {};
};

struct NvFrucProcessOut {
    NvFrucFrameData output;
    NvFrucSyncSignal signal;
    uint32_t reserved[32] = {};
};

struct NvFrucCreateParam {
    uint32_t width = 0;
    uint32_t height = 0;
    void* device = nullptr;
    int resourceType = kResourceCuda;
    int surfaceFormat = kSurfaceNv12;
    int cudaResourceType = kCudaResourceArray;
    uint32_t reserved[32] = {};
};

struct NvFrucRegisterParam {
    void* resources[10] = {};
    void* fence = nullptr;
    uint32_t count = 0;
};

struct NvFrucUnregisterParam {
    void* resources[10] = {};
    uint32_t count = 0;
};

using CreateFn = int (*)(const NvFrucCreateParam*, NvFrucHandle*);
using RegisterFn = int (*)(NvFrucHandle, const NvFrucRegisterParam*);
using UnregisterFn = int (*)(NvFrucHandle, const NvFrucUnregisterParam*);
using ProcessFn = int (*)(NvFrucHandle, const NvFrucProcessIn*, NvFrucProcessOut*);
using DestroyFn = int (*)(NvFrucHandle);

struct FrucApi {
    HMODULE library = nullptr;
    CreateFn create = nullptr;
    RegisterFn registerResource = nullptr;
    UnregisterFn unregisterResource = nullptr;
    ProcessFn process = nullptr;
    DestroyFn destroy = nullptr;

    ~FrucApi() {
        if (library) FreeLibrary(library);
    }

    template <typename T>
    T find(const char* first, const char* second) {
        auto symbol = reinterpret_cast<T>(GetProcAddress(library, first));
        if (!symbol) symbol = reinterpret_cast<T>(GetProcAddress(library, second));
        return symbol;
    }

    bool load() {
        library = LoadLibraryExA("NvOFFRUC.dll", nullptr, LOAD_LIBRARY_SEARCH_DEFAULT_DIRS);
        if (!library) library = LoadLibraryExA("NvFRUC.dll", nullptr, LOAD_LIBRARY_SEARCH_DEFAULT_DIRS);
        if (!library) return false;
        create = find<CreateFn>("NvOFFRUCCreate", "NvFRUCCreate");
        registerResource = find<RegisterFn>("NvOFFRUCRegisterResource", "NvFRUCRegisterResource");
        unregisterResource = find<UnregisterFn>("NvOFFRUCUnregisterResource", "NvFRUCUnregisterResource");
        process = find<ProcessFn>("NvOFFRUCProcess", "NvFRUCProcess");
        destroy = find<DestroyFn>("NvOFFRUCDestroy", "NvFRUCDestroy");
        return create && registerResource && unregisterResource && process && destroy;
    }
};

using CudaContext = void*;
using CudaArray = void*;
using CudaResult = int;

constexpr int kCudaSuccess = 0;
constexpr int kCudaFormatUnsignedInt8 = 1;

struct CudaArrayDescriptor {
    size_t width = 0;
    size_t height = 0;
    int format = kCudaFormatUnsignedInt8;
    uint32_t channels = 1;
};

struct CudaMemcpy2D {
    size_t srcX = 0;
    size_t srcY = 0;
    int srcType = 1;
    const void* srcHost = nullptr;
    unsigned long long srcDevice = 0;
    CudaArray srcArray = nullptr;
    size_t srcPitch = 0;
    size_t dstX = 0;
    size_t dstY = 0;
    int dstType = 3;
    void* dstHost = nullptr;
    unsigned long long dstDevice = 0;
    CudaArray dstArray = nullptr;
    size_t dstPitch = 0;
    size_t width = 0;
    size_t height = 0;
};

struct CudaApi {
    HMODULE library = nullptr;
    CudaResult (*init)(unsigned int) = nullptr;
    CudaResult (*createContext)(CudaContext*, unsigned int, int) = nullptr;
    CudaResult (*destroyContext)(CudaContext) = nullptr;
    CudaResult (*pushContext)(CudaContext) = nullptr;
    CudaResult (*popContext)(CudaContext*) = nullptr;
    CudaResult (*arrayCreate)(CudaArray*, const CudaArrayDescriptor*) = nullptr;
    CudaResult (*arrayDestroy)(CudaArray) = nullptr;
    CudaResult (*memcpy2D)(const CudaMemcpy2D*) = nullptr;

    ~CudaApi() {
        if (library) FreeLibrary(library);
    }

    template <typename T>
    T find(const char* first, const char* second) {
        auto symbol = reinterpret_cast<T>(GetProcAddress(library, first));
        if (!symbol) symbol = reinterpret_cast<T>(GetProcAddress(library, second));
        return symbol;
    }

    bool load() {
        library = LoadLibraryExA("nvcuda.dll", nullptr, LOAD_LIBRARY_SEARCH_SYSTEM32);
        if (!library) return false;
        init = find<decltype(init)>("cuInit", "cuInit");
        createContext = find<decltype(createContext)>("cuCtxCreate_v2", "cuCtxCreate");
        destroyContext = find<decltype(destroyContext)>("cuCtxDestroy_v2", "cuCtxDestroy");
        pushContext = find<decltype(pushContext)>("cuCtxPushCurrent_v2", "cuCtxPushCurrent");
        popContext = find<decltype(popContext)>("cuCtxPopCurrent_v2", "cuCtxPopCurrent");
        arrayCreate = find<decltype(arrayCreate)>("cuArrayCreate_v2", "cuArrayCreate");
        arrayDestroy = find<decltype(arrayDestroy)>("cuArrayDestroy", "cuArrayDestroy");
        memcpy2D = find<decltype(memcpy2D)>("cuMemcpy2D_v2", "cuMemcpy2D");
        return init && createContext && destroyContext && pushContext && popContext && arrayCreate && arrayDestroy && memcpy2D;
    }
};

std::mutex& cudaStartLock() {
    static std::mutex lock;
    return lock;
}

bool startCuda(const CudaApi& cuda) {
    static bool started = false;
    static bool ok = false;
    std::lock_guard<std::mutex> hold(cudaStartLock());
    if (!started) {
        ok = cuda.init(0) == kCudaSuccess;
        started = true;
    }
    return ok;
}

void trace(const char* text, int value = 0) {
    std::fprintf(stderr, "nvoffruc: %s %d\n", text, value);
    std::fflush(stderr);
}

bool probe() {
    FrucApi api;
    if (!api.load()) {
        trace("no library");
        return false;
    }
    CudaApi cuda;
    if (!cuda.load() || !startCuda(cuda)) {
        trace("no cuda");
        return false;
    }
    CudaContext context = nullptr;
    if (cuda.createContext(&context, 0, 0) != kCudaSuccess) {
        trace("no context");
        return false;
    }
    NvFrucCreateParam param;
    param.width = 64;
    param.height = 64;
    NvFrucHandle handle = nullptr;
    const int status = api.create(&param, &handle);
    trace("probe create", status);
    const bool ok = status == 0;
    if (handle) api.destroy(handle);
    CudaContext popped = nullptr;
    cuda.popContext(&popped);
    cuda.destroyContext(context);
    return ok;
}

bool available() {
    static bool value = probe();
    return value;
}

struct CurrentContext {
    const CudaApi& cuda;
    explicit CurrentContext(const CudaApi& api, CudaContext context) : cuda(api) { cuda.pushContext(context); }
    ~CurrentContext() {
        CudaContext popped = nullptr;
        cuda.popContext(&popped);
    }
};

struct NvFrucImpl : NvFruc {
    CudaApi cuda;
    FrucApi api;
    CudaContext context = nullptr;
    CudaArray previous = nullptr;
    CudaArray current = nullptr;
    CudaArray middle = nullptr;
    NvFrucHandle handle = nullptr;
    int width = 0;
    int height = 0;

    ~NvFrucImpl() override {
        if (context) cuda.pushContext(context);
        if (handle) {
            NvFrucUnregisterParam unregister;
            unregister.resources[0] = previous;
            unregister.resources[1] = current;
            unregister.resources[2] = middle;
            unregister.count = 3;
            api.unregisterResource(handle, &unregister);
            api.destroy(handle);
        }
        if (context) {
            if (middle) cuda.arrayDestroy(middle);
            if (current) cuda.arrayDestroy(current);
            if (previous) cuda.arrayDestroy(previous);
            CudaContext popped = nullptr;
            cuda.popContext(&popped);
            cuda.destroyContext(context);
        }
    }

    bool open(int w, int h, std::string* error) {
        width = w;
        height = h;
        if (!api.load()) {
            if (error) *error = "NvOFFRUC is not installed";
            return false;
        }
        if (!cuda.load() || !startCuda(cuda)) {
            if (error) *error = "CUDA is not available for NvOFFRUC";
            return false;
        }
        if (cuda.createContext(&context, 0, 0) != kCudaSuccess) {
            context = nullptr;
            if (error) *error = "CUDA context for NvOFFRUC failed";
            return false;
        }
        struct Release {
            const CudaApi& cuda;
            ~Release() {
                CudaContext popped = nullptr;
                cuda.popContext(&popped);
            }
        } release{cuda};
        CudaArrayDescriptor array;
        array.width = size_t(width);
        array.height = size_t(height) + size_t(height) / 2;
        if (cuda.arrayCreate(&previous, &array) != kCudaSuccess || cuda.arrayCreate(&current, &array) != kCudaSuccess ||
            cuda.arrayCreate(&middle, &array) != kCudaSuccess) {
            if (error) *error = "NvOFFRUC CUDA frames failed";
            return false;
        }
        NvFrucCreateParam param;
        param.width = uint32_t(width);
        param.height = uint32_t(height);
        const int created = api.create(&param, &handle);
        if (created != 0) {
            if (error) *error = "the GPU has no Optical Flow engine";
            return false;
        }
        NvFrucRegisterParam registration;
        registration.resources[0] = previous;
        registration.resources[1] = current;
        registration.resources[2] = middle;
        registration.count = 3;
        if (api.registerResource(handle, &registration) != 0) {
            if (error) *error = "NvOFFRUC refused its frames";
            return false;
        }
        return true;
    }

    bool copy(const CudaMemcpy2D& item) {
        const int result = cuda.memcpy2D(&item);
        if (result != kCudaSuccess) trace("copy failed", result);
        return result == kCudaSuccess;
    }

    bool upload(CudaArray target, const uint8_t* frame) {
        CudaMemcpy2D y;
        y.srcType = 1;
        y.dstType = 3;
        y.srcHost = frame;
        y.srcPitch = size_t(width);
        y.dstArray = target;
        y.dstY = 0;
        y.width = size_t(width);
        y.height = size_t(height);
        CudaMemcpy2D uv = y;
        uv.srcHost = frame + size_t(width) * size_t(height);
        uv.dstY = size_t(height);
        uv.height = size_t(height) / 2;
        return copy(y) && copy(uv);
    }

    bool download(CudaArray source, std::vector<uint8_t>& out) {
        out.resize(size_t(width) * (size_t(height) + size_t(height) / 2));
        CudaMemcpy2D y;
        y.srcType = 3;
        y.dstType = 1;
        y.srcArray = source;
        y.srcY = 0;
        y.dstHost = out.data();
        y.dstPitch = size_t(width);
        y.width = size_t(width);
        y.height = size_t(height);
        CudaMemcpy2D uv = y;
        uv.srcY = size_t(height);
        uv.dstHost = out.data() + size_t(width) * size_t(height);
        uv.height = size_t(height) / 2;
        return copy(y) && copy(uv);
    }

    bool start(const uint8_t* frame, double timestamp) override {
        if (!handle) {
            problem = "no NvOFFRUC session";
            return false;
        }
        CurrentContext active(cuda, context);
        if (!upload(previous, frame)) {
            problem = "uploading the first frame failed";
            return false;
        }
        bool repeated = false;
        NvFrucProcessIn input{};
        NvFrucProcessOut output{};
        input.input.frame = previous;
        input.input.timestamp = timestamp;
        output.output.frame = middle;
        output.output.timestamp = timestamp;
        output.output.repeated = &repeated;
        const int status = api.process(handle, &input, &output);
        trace("start process", status);
        if (status != 0) {
            problem = "the first process returned " + std::to_string(status);
            return false;
        }
        seeded = true;
        useCurrent = true;
        return true;
    }

    bool next(const uint8_t* frame, double timestamp, double middleTime, std::vector<uint8_t>& out) override {
        if (!handle || !seeded) {
            problem = "interpolation was not started";
            return false;
        }
        CurrentContext active(cuda, context);
        CudaArray target = useCurrent ? current : previous;
        if (!upload(target, frame)) {
            problem = "uploading a frame failed";
            return false;
        }
        useCurrent = !useCurrent;
        bool repeated = false;
        NvFrucProcessIn input{};
        NvFrucProcessOut output{};
        input.input.frame = target;
        input.input.timestamp = timestamp;
        output.output.frame = middle;
        output.output.timestamp = middleTime;
        output.output.repeated = &repeated;
        const int status = api.process(handle, &input, &output);
        trace("next process", status);
        if (status != 0) {
            problem = "process returned " + std::to_string(status);
            return false;
        }
        if (!download(middle, out)) {
            problem = "downloading the interpolated frame failed";
            return false;
        }
        return true;
    }

    const std::string& error() const override { return problem; }

    bool seeded = false;
    bool useCurrent = true;
    std::string problem;
};

}

bool nvFrucAvailable() {
    return available();
}

std::unique_ptr<NvFruc> openNvFruc(int width, int height, std::string* error) {
    if (width <= 0 || height <= 0 || (width & 1) || (height & 1)) return nullptr;
    auto fruc = std::make_unique<NvFrucImpl>();
    if (!fruc->open(width, height, error)) return nullptr;
    return fruc;
}

}
