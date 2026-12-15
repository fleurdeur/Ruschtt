#ifndef NOMINMAX
#define NOMINMAX
#endif
#include "soft_video.h"
#include "nal.h"
#include "nvEncodeAPI.h"
#include "nv_fruc.h"

#include <d3d11.h>
#include <dxgi.h>
#include <windows.h>
#include <algorithm>
#include <cstring>
#include <string>
#include <vector>

namespace absent {
namespace {

std::string statusText(NVENCSTATUS status) {
    return "nvenc status " + std::to_string(int(status));
}

IDXGIAdapter1* nvidiaAdapter() {
    IDXGIFactory1* factory = nullptr;
    if (FAILED(CreateDXGIFactory1(__uuidof(IDXGIFactory1), reinterpret_cast<void**>(&factory)))) return nullptr;
    IDXGIAdapter1* found = nullptr;
    IDXGIAdapter1* adapter = nullptr;
    for (UINT i = 0; !found && factory->EnumAdapters1(i, &adapter) != DXGI_ERROR_NOT_FOUND; ++i) {
        DXGI_ADAPTER_DESC1 desc{};
        if (SUCCEEDED(adapter->GetDesc1(&desc)) && desc.VendorId == 0x10DE) found = adapter;
        else adapter->Release();
    }
    factory->Release();
    return found;
}

struct NvencEncoder : SoftEncoder {
    HMODULE library = nullptr;
    ID3D11Device* device = nullptr;
    ID3D11DeviceContext* context = nullptr;
    NV_ENCODE_API_FUNCTION_LIST fn = {};
    void* encoder = nullptr;
    NV_ENC_INPUT_PTR input = nullptr;
    NV_ENC_OUTPUT_PTR output = nullptr;
    EncodeSpec spec;
    std::vector<uint8_t> nv12;
    std::vector<uint8_t> configBytes;
    std::unique_ptr<NvFruc> fruc;
    std::vector<uint8_t> previousFrame;
    std::vector<uint8_t> middleFrame;
    std::string frucProblem;
    int64_t previousPts = 0;
    int64_t previousDuration = 0;
    bool hasPrevious = false;
    bool stopped = false;
    int frame = 0;

    ~NvencEncoder() override {
        if (encoder) {
            if (input) fn.nvEncDestroyInputBuffer(encoder, input);
            if (output) fn.nvEncDestroyBitstreamBuffer(encoder, output);
            fn.nvEncDestroyEncoder(encoder);
        }
        if (context) context->Release();
        if (device) device->Release();
        if (library) FreeLibrary(library);
    }

    const char* name() const override { return "nvenc"; }
    uint32_t configType() const override { return fourcc("avcC"); }
    std::vector<uint8_t> config() const override { return configBytes; }
    bool interpolating() const override { return fruc != nullptr; }
    std::string interpolationError() const override { return fruc ? fruc->error() : frucProblem; }
    void stop() override { stopped = true; }

    bool open(std::string* error) {
        library = LoadLibraryExA("nvEncodeAPI64.dll", nullptr, LOAD_LIBRARY_SEARCH_SYSTEM32);
        if (!library) {
            if (error) *error = "NVIDIA NVENC is not available";
            return false;
        }
        auto createInstance = (NVENCSTATUS(NVENCAPI*)(NV_ENCODE_API_FUNCTION_LIST*))GetProcAddress(library, "NvEncodeAPICreateInstance");
        if (!createInstance) {
            if (error) *error = "NVIDIA NVENC entry point is missing";
            return false;
        }
        fn.version = NV_ENCODE_API_FUNCTION_LIST_VER;
        NVENCSTATUS status = createInstance(&fn);
        if (status != NV_ENC_SUCCESS) {
            if (error) *error = statusText(status);
            return false;
        }
        D3D_FEATURE_LEVEL level = D3D_FEATURE_LEVEL_11_0;
        IDXGIAdapter1* adapter = nvidiaAdapter();
        HRESULT hr = D3D11CreateDevice(adapter, adapter ? D3D_DRIVER_TYPE_UNKNOWN : D3D_DRIVER_TYPE_HARDWARE, nullptr, 0, nullptr, 0, D3D11_SDK_VERSION, &device, &level, &context);
        if (adapter) adapter->Release();
        if (FAILED(hr)) {
            if (error) *error = "Direct3D device for NVENC failed";
            return false;
        }
        NV_ENC_OPEN_ENCODE_SESSION_EX_PARAMS session = { NV_ENC_OPEN_ENCODE_SESSION_EX_PARAMS_VER };
        session.deviceType = NV_ENC_DEVICE_TYPE_DIRECTX;
        session.device = device;
        session.apiVersion = NVENCAPI_VERSION;
        status = fn.nvEncOpenEncodeSessionEx(&session, &encoder);
        if (status != NV_ENC_SUCCESS) {
            encoder = nullptr;
            if (error) *error = statusText(status);
            return false;
        }
        NV_ENC_PRESET_CONFIG preset = { NV_ENC_PRESET_CONFIG_VER };
        preset.presetCfg.version = NV_ENC_CONFIG_VER;
        status = fn.nvEncGetEncodePresetConfigEx(encoder, NV_ENC_CODEC_H264_GUID, NV_ENC_PRESET_P3_GUID, NV_ENC_TUNING_INFO_HIGH_QUALITY, &preset);
        if (status != NV_ENC_SUCCESS) {
            if (error) *error = statusText(status);
            return false;
        }
        NV_ENC_CONFIG config = preset.presetCfg;
        config.version = NV_ENC_CONFIG_VER;
        config.gopLength = uint32_t(std::max(1, spec.keyInterval));
        config.frameIntervalP = 1;
        config.rcParams.rateControlMode = NV_ENC_PARAMS_RC_VBR;
        config.rcParams.averageBitRate = uint32_t(std::max(100000, spec.bitrate));
        config.rcParams.maxBitRate = config.rcParams.averageBitRate * 2;
        config.rcParams.vbvBufferSize = config.rcParams.maxBitRate;
        config.rcParams.vbvInitialDelay = config.rcParams.vbvBufferSize;
        config.encodeCodecConfig.h264Config.idrPeriod = config.gopLength;
        config.encodeCodecConfig.h264Config.repeatSPSPPS = 1;
        const Color color = spec.color.known ? spec.color : Color{true};
        auto& vui = config.encodeCodecConfig.h264Config.h264VUIParameters;
        vui.videoSignalTypePresentFlag = 1;
        vui.videoFormat = NV_ENC_VUI_VIDEO_FORMAT_UNSPECIFIED;
        vui.videoFullRangeFlag = 0;
        vui.colourDescriptionPresentFlag = 1;
        vui.colourPrimaries = NV_ENC_VUI_COLOR_PRIMARIES(color.primaries);
        vui.transferCharacteristics = NV_ENC_VUI_TRANSFER_CHARACTERISTIC(color.transfer);
        vui.colourMatrix = NV_ENC_VUI_MATRIX_COEFFS(color.matrix);

        if (spec.interpolate) fruc = openNvFruc(spec.width, spec.height, &frucProblem);

        NV_ENC_INITIALIZE_PARAMS init = { NV_ENC_INITIALIZE_PARAMS_VER };
        init.encodeGUID = NV_ENC_CODEC_H264_GUID;
        init.presetGUID = NV_ENC_PRESET_P3_GUID;
        init.encodeWidth = uint32_t(spec.width);
        init.encodeHeight = uint32_t(spec.height);
        init.darWidth = uint32_t(spec.width);
        init.darHeight = uint32_t(spec.height);
        init.frameRateNum = uint32_t(std::max(1.0, spec.fps * (fruc ? 2000 : 1000)));
        init.frameRateDen = 1000;
        init.enablePTD = 1;
        init.tuningInfo = NV_ENC_TUNING_INFO_HIGH_QUALITY;
        init.encodeConfig = &config;
        status = fn.nvEncInitializeEncoder(encoder, &init);
        if (status != NV_ENC_SUCCESS) {
            if (error) *error = statusText(status);
            return false;
        }

        NV_ENC_CREATE_INPUT_BUFFER inputParams = { NV_ENC_CREATE_INPUT_BUFFER_VER };
        inputParams.width = uint32_t(spec.width);
        inputParams.height = uint32_t(spec.height);
        inputParams.bufferFmt = NV_ENC_BUFFER_FORMAT_NV12;
        status = fn.nvEncCreateInputBuffer(encoder, &inputParams);
        if (status != NV_ENC_SUCCESS) {
            if (error) *error = statusText(status);
            return false;
        }
        input = inputParams.inputBuffer;

        NV_ENC_CREATE_BITSTREAM_BUFFER outputParams = { NV_ENC_CREATE_BITSTREAM_BUFFER_VER };
        status = fn.nvEncCreateBitstreamBuffer(encoder, &outputParams);
        if (status != NV_ENC_SUCCESS) {
            if (error) *error = statusText(status);
            return false;
        }
        output = outputParams.bitstreamBuffer;
        nv12.resize(size_t(spec.width) * size_t(spec.height) * 3 / 2);
        return true;
    }

    bool encode(const Picture& picture, int64_t pts, int64_t duration, const PacketSink& sink) override {
        if (stopped || picture.bits != 8 || picture.interleaved) return false;
        if (!picture.plane[0] || !picture.plane[1] || !picture.plane[2]) return false;
        const int width = spec.width, height = spec.height;
        for (int y = 0; y < height; y++)
            std::memcpy(nv12.data() + size_t(y) * width, picture.plane[0] + size_t(y) * picture.stride[0], width);
        for (int y = 0; y < height / 2; y++) {
            const uint8_t* u = picture.plane[1] + size_t(y) * picture.stride[1];
            const uint8_t* v = picture.plane[2] + size_t(y) * picture.stride[2];
            uint8_t* dst = nv12.data() + size_t(width) * height + size_t(y) * width;
            for (int x = 0; x < width / 2; x++) {
                dst[x * 2] = u[x];
                dst[x * 2 + 1] = v[x];
            }
        }
        if (!fruc) return encodeNv12(nv12, pts, duration, sink);
        if (!hasPrevious) {
            if (!fruc->start(nv12.data(), double(pts))) {
                frucProblem = fruc->error();
                fruc.reset();
                return encodeNv12(nv12, pts, duration, sink);
            }
            previousFrame = nv12;
            previousPts = pts;
            previousDuration = duration;
            hasPrevious = true;
            return true;
        }
        const int64_t step = pts - previousPts;
        const int64_t middlePts = previousPts + step / 2;
        const int64_t half = step > 0 ? step - step / 2 : std::max<int64_t>(1, previousDuration / 2);
        if (!fruc->next(nv12.data(), double(pts), double(middlePts), middleFrame)) {
            frucProblem = fruc->error();
            fruc.reset();
            hasPrevious = false;
            return encodeNv12(previousFrame, previousPts, previousDuration, sink) && encodeNv12(nv12, pts, duration, sink);
        }
        if (!encodeNv12(previousFrame, previousPts, half, sink)) return false;
        if (!encodeNv12(middleFrame, middlePts, std::max<int64_t>(1, step - half), sink)) return false;
        previousFrame = nv12;
        previousPts = pts;
        previousDuration = duration;
        return true;
    }

    bool encodeNv12(const std::vector<uint8_t>& frameData, int64_t pts, int64_t duration, const PacketSink& sink) {
        const int width = spec.width, height = spec.height;
        NV_ENC_LOCK_INPUT_BUFFER lock = { NV_ENC_LOCK_INPUT_BUFFER_VER };
        lock.inputBuffer = input;
        NVENCSTATUS status = fn.nvEncLockInputBuffer(encoder, &lock);
        if (status != NV_ENC_SUCCESS) return false;
        for (int y = 0; y < height; y++)
            std::memcpy(static_cast<uint8_t*>(lock.bufferDataPtr) + size_t(y) * lock.pitch, frameData.data() + size_t(y) * width, width);
        uint8_t* uvDst = static_cast<uint8_t*>(lock.bufferDataPtr) + size_t(lock.pitch) * height;
        for (int y = 0; y < height / 2; y++)
            std::memcpy(uvDst + size_t(y) * lock.pitch, frameData.data() + size_t(width) * height + size_t(y) * width, width);
        fn.nvEncUnlockInputBuffer(encoder, input);

        NV_ENC_PIC_PARAMS pic = { NV_ENC_PIC_PARAMS_VER };
        pic.inputBuffer = input;
        pic.bufferFmt = NV_ENC_BUFFER_FORMAT_NV12;
        pic.inputWidth = uint32_t(width);
        pic.inputHeight = uint32_t(height);
        pic.inputPitch = lock.pitch;
        pic.pictureStruct = NV_ENC_PIC_STRUCT_FRAME;
        pic.frameIdx = uint32_t(frame++);
        pic.inputTimeStamp = uint64_t(pts);
        pic.outputBitstream = output;
        status = fn.nvEncEncodePicture(encoder, &pic);
        if (status != NV_ENC_SUCCESS) return false;

        NV_ENC_LOCK_BITSTREAM bits = { NV_ENC_LOCK_BITSTREAM_VER };
        bits.outputBitstream = output;
        status = fn.nvEncLockBitstream(encoder, &bits);
        if (status != NV_ENC_SUCCESS) return false;
        Packet packet;
        bool sync = false;
        NalList sps, pps;
        annexNals(static_cast<const uint8_t*>(bits.bitstreamBufferPtr), bits.bitstreamSizeInBytes, [&](const uint8_t* unit, size_t size) {
            if (!size) return;
            const int type = unit[0] & 31;
            if (type == 9) return;
            if (type == 7) sps.emplace_back(unit, unit + size);
            if (type == 8) pps.emplace_back(unit, unit + size);
            if (type == 5 || type == 7) sync = true;
            const uint8_t prefix[4] = { uint8_t(size >> 24), uint8_t(size >> 16), uint8_t(size >> 8), uint8_t(size) };
            packet.data.insert(packet.data.end(), prefix, prefix + 4);
            packet.data.insert(packet.data.end(), unit, unit + size);
        });
        fn.nvEncUnlockBitstream(encoder, output);
        if (configBytes.empty() && !sps.empty() && !pps.empty()) configBytes = buildAvcConfig(sps, pps);
        if (packet.data.empty()) return true;
        packet.pts = packet.dts = pts;
        packet.duration = uint32_t(std::max<int64_t>(0, duration));
        packet.sync = sync;
        sink(std::move(packet));
        return true;
    }

    bool finish(const PacketSink& sink) override {
        if (!encoder) return false;
        if (fruc && hasPrevious && !encodeNv12(previousFrame, previousPts, previousDuration, sink)) return false;
        hasPrevious = false;
        NV_ENC_PIC_PARAMS eos = { NV_ENC_PIC_PARAMS_VER };
        eos.encodePicFlags = NV_ENC_PIC_FLAG_EOS;
        fn.nvEncEncodePicture(encoder, &eos);
        return true;
    }
};

}

bool nvencAvailable() {
    HMODULE library = LoadLibraryExA("nvEncodeAPI64.dll", nullptr, LOAD_LIBRARY_SEARCH_SYSTEM32);
    if (!library) return false;
    auto getMax = (NVENCSTATUS(NVENCAPI*)(uint32_t*))GetProcAddress(library, "NvEncodeAPIGetMaxSupportedVersion");
    uint32_t version = 0;
    const bool ok = getMax && getMax(&version) == NV_ENC_SUCCESS && version >= ((NVENCAPI_MAJOR_VERSION << 4) | NVENCAPI_MINOR_VERSION);
    FreeLibrary(library);
    return ok;
}

std::unique_ptr<SoftEncoder> openNvencEncoder(const EncodeSpec& spec, std::string* error) {
    if (spec.hevc || spec.width <= 0 || spec.height <= 0 || (spec.width & 1) || (spec.height & 1)) return nullptr;
    auto encoder = std::make_unique<NvencEncoder>();
    encoder->spec = spec;
    if (!encoder->open(error)) return nullptr;
    return encoder;
}

}
