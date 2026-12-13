#include "../capture.h"
#include "mf.h"
#include <mfreadwrite.h>
#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdlib>
#include <memory>
#include <thread>

namespace absent {

namespace {

struct CaptureCalls {
    HRESULT(WINAPI* attributes)(IMFAttributes**, UINT32) = nullptr;
    HRESULT(WINAPI* devices)(IMFAttributes*, IMFActivate***, UINT32*) = nullptr;
    HRESULT(WINAPI* device)(IMFAttributes*, IMFMediaSource**) = nullptr;
    HRESULT(WINAPI* collection)(IMFCollection**) = nullptr;
    HRESULT(WINAPI* aggregate)(IMFCollection*, IMFMediaSource**) = nullptr;
    HRESULT(WINAPI* resolver)(IMFSourceResolver**) = nullptr;
    HRESULT(WINAPI* reader)(IMFMediaSource*, IMFAttributes*, IMFSourceReader**) = nullptr;
};

const CaptureCalls* captureCalls() {
    static CaptureCalls found;
    static bool ready = [] {
        if (!mediaFoundation()) return false;
        HMODULE libraries[3] = {LoadLibraryExW(L"mfplat.dll", nullptr, LOAD_LIBRARY_SEARCH_SYSTEM32), LoadLibraryExW(L"mf.dll", nullptr, LOAD_LIBRARY_SEARCH_SYSTEM32),
                                LoadLibraryExW(L"mfreadwrite.dll", nullptr, LOAD_LIBRARY_SEARCH_SYSTEM32)};
        auto take = [&](auto& slot, const char* name) {
            for (HMODULE library : libraries) {
                if (library && !slot) slot = reinterpret_cast<std::remove_reference_t<decltype(slot)>>(reinterpret_cast<void*>(GetProcAddress(library, name)));
            }
            return slot != nullptr;
        };
        bool all = take(found.attributes, "MFCreateAttributes");
        all = take(found.devices, "MFEnumDeviceSources") && all;
        all = take(found.device, "MFCreateDeviceSource") && all;
        all = take(found.collection, "MFCreateCollection") && all;
        all = take(found.aggregate, "MFCreateAggregateSource") && all;
        all = take(found.resolver, "MFCreateSourceResolver") && all;
        all = take(found.reader, "MFCreateSourceReaderFromMediaSource") && all;
        return all;
    }();
    return ready && comReady() ? &found : nullptr;
}

std::string utf8(const WCHAR* text, UINT32 length) {
    if (!text || !length) return {};
    const int size = WideCharToMultiByte(CP_UTF8, 0, text, int(length), nullptr, 0, nullptr, nullptr);
    std::string out(size_t(std::max(size, 0)), '\0');
    if (size > 0) WideCharToMultiByte(CP_UTF8, 0, text, int(length), out.data(), size, nullptr, nullptr);
    return out;
}

std::wstring wide(const std::string& text) {
    const int size = MultiByteToWideChar(CP_UTF8, 0, text.data(), int(text.size()), nullptr, 0);
    std::wstring out(size_t(std::max(size, 0)), L'\0');
    if (size > 0) MultiByteToWideChar(CP_UTF8, 0, text.data(), int(text.size()), out.data(), size);
    return out;
}

std::string text(IMFActivate* item, const GUID& key) {
    WCHAR* value = nullptr;
    UINT32 length = 0;
    if (FAILED(item->GetAllocatedString(key, &value, &length))) return {};
    std::string out = utf8(value, length);
    CoTaskMemFree(value);
    return out;
}

const GUID& idKey(bool video) { return video ? MF_DEVSOURCE_ATTRIBUTE_SOURCE_TYPE_VIDCAP_SYMBOLIC_LINK : MF_DEVSOURCE_ATTRIBUTE_SOURCE_TYPE_AUDCAP_ENDPOINT_ID; }

std::vector<CaptureDevice> listed(bool video) {
    std::vector<CaptureDevice> list;
    const CaptureCalls* mf = captureCalls();
    ComPtr<IMFAttributes> wanted;
    if (!mf || FAILED(mf->attributes(&wanted, 1))) return list;
    wanted->SetGUID(MF_DEVSOURCE_ATTRIBUTE_SOURCE_TYPE, video ? MF_DEVSOURCE_ATTRIBUTE_SOURCE_TYPE_VIDCAP_GUID : MF_DEVSOURCE_ATTRIBUTE_SOURCE_TYPE_AUDCAP_GUID);
    IMFActivate** items = nullptr;
    UINT32 count = 0;
    if (FAILED(mf->devices(wanted.Get(), &items, &count))) return list;
    for (UINT32 i = 0; i < count; ++i) {
        CaptureDevice device;
        device.id = text(items[i], idKey(video));
        device.name = text(items[i], MF_DEVSOURCE_ATTRIBUTE_FRIENDLY_NAME);
        device.video = video;
        if (!device.id.empty()) list.push_back(device);
        items[i]->Release();
    }
    CoTaskMemFree(items);
    return list;
}

bool denied(HRESULT result) { return result == E_ACCESSDENIED || result == HRESULT_FROM_WIN32(ERROR_ACCESS_DENIED); }

ComPtr<IMFMediaSource> openSource(const std::string& id, bool video, std::string& problem) {
    const CaptureCalls* mf = captureCalls();
    ComPtr<IMFMediaSource> source;
    if (!mf) {
        problem = "Media Foundation is not available on this system";
        return nullptr;
    }
    if (id.rfind("file:", 0) == 0 && std::getenv("FFAMP_CAPTURE_FILES")) {
        ComPtr<IMFSourceResolver> resolver;
        ComPtr<IUnknown> made;
        MF_OBJECT_TYPE type = MF_OBJECT_INVALID;
        if (FAILED(mf->resolver(&resolver)) || FAILED(resolver->CreateObjectFromURL(wide(id.substr(5)).c_str(), MF_RESOLUTION_MEDIASOURCE, nullptr, &type, &made)) ||
            FAILED(made.As(&source))) {
            problem = "the test file could not be opened";
            return nullptr;
        }
        return source;
    }
    std::string chosen = id;
    if (id == "default") {
        const std::vector<CaptureDevice> all = listed(video);
        if (all.empty()) {
            problem = video ? "no camera found" : "no microphone found";
            return nullptr;
        }
        chosen = all[0].id;
    }
    ComPtr<IMFAttributes> wanted;
    if (FAILED(mf->attributes(&wanted, 2))) return nullptr;
    wanted->SetGUID(MF_DEVSOURCE_ATTRIBUTE_SOURCE_TYPE, video ? MF_DEVSOURCE_ATTRIBUTE_SOURCE_TYPE_VIDCAP_GUID : MF_DEVSOURCE_ATTRIBUTE_SOURCE_TYPE_AUDCAP_GUID);
    wanted->SetString(idKey(video), wide(chosen).c_str());
    const HRESULT result = mf->device(wanted.Get(), &source);
    if (FAILED(result)) {
        problem = denied(result) ? (video ? "the camera refused access (it may be off in the Windows privacy settings)" : "the microphone refused access (it may be off in the Windows privacy settings)")
                                 : (video ? "no camera with the id " : "no microphone with the id ") + id;
        return nullptr;
    }
    return source;
}

bool pickVideo(IMFSourceReader* reader, DWORD stream, int& width, int& height, LONG& stride) {
    ComPtr<IMFMediaType> native, wanted, current;
    if (FAILED(reader->GetCurrentMediaType(stream, &native))) return false;
    const MediaFoundation* mf = mediaFoundation();
    if (FAILED(mf->mediaType(&wanted)) || FAILED(native->CopyAllItems(wanted.Get()))) return false;
    wanted->SetGUID(MF_MT_SUBTYPE, MFVideoFormat_NV12);
    wanted->DeleteItem(MF_MT_DEFAULT_STRIDE);
    if (FAILED(reader->SetCurrentMediaType(stream, nullptr, wanted.Get())) || FAILED(reader->GetCurrentMediaType(stream, &current))) return false;
    UINT32 w = 0, h = 0;
    if (FAILED(MFGetAttributeSize(current.Get(), MF_MT_FRAME_SIZE, &w, &h)) || !w || !h || w > 16384 || h > 16384) return false;
    width = int(w);
    height = int(h);
    UINT32 given = 0;
    stride = SUCCEEDED(current->GetUINT32(MF_MT_DEFAULT_STRIDE, &given)) ? LONG(int32_t(given)) : LONG(w);
    return true;
}

bool pickSound(IMFSourceReader* reader, DWORD stream, int& rate, int& channels, bool& floating) {
    ComPtr<IMFMediaType> native;
    if (FAILED(reader->GetNativeMediaType(stream, 0, &native))) return false;
    const MediaFoundation* mf = mediaFoundation();
    auto attempt = [&](UINT32 r, UINT32 c, bool f) {
        ComPtr<IMFMediaType> wanted, current;
        if (FAILED(mf->mediaType(&wanted))) return false;
        wanted->SetGUID(MF_MT_MAJOR_TYPE, MFMediaType_Audio);
        wanted->SetGUID(MF_MT_SUBTYPE, f ? MFAudioFormat_Float : MFAudioFormat_PCM);
        wanted->SetUINT32(MF_MT_AUDIO_SAMPLES_PER_SECOND, r);
        wanted->SetUINT32(MF_MT_AUDIO_NUM_CHANNELS, c);
        wanted->SetUINT32(MF_MT_AUDIO_BITS_PER_SAMPLE, f ? 32 : 16);
        wanted->SetUINT32(MF_MT_AUDIO_BLOCK_ALIGNMENT, c * (f ? 4 : 2));
        wanted->SetUINT32(MF_MT_AUDIO_AVG_BYTES_PER_SECOND, r * c * (f ? 4 : 2));
        if (FAILED(reader->SetCurrentMediaType(stream, nullptr, wanted.Get())) || FAILED(reader->GetCurrentMediaType(stream, &current))) return false;
        UINT32 gotRate = 0, gotChannels = 0;
        current->GetUINT32(MF_MT_AUDIO_SAMPLES_PER_SECOND, &gotRate);
        current->GetUINT32(MF_MT_AUDIO_NUM_CHANNELS, &gotChannels);
        if (!gotRate || !gotChannels) return false;
        rate = int(gotRate);
        channels = int(gotChannels);
        floating = f;
        return true;
    };
    UINT32 nativeRate = 48000, nativeChannels = 2;
    native->GetUINT32(MF_MT_AUDIO_SAMPLES_PER_SECOND, &nativeRate);
    native->GetUINT32(MF_MT_AUDIO_NUM_CHANNELS, &nativeChannels);
    return attempt(48000, 2, false) || attempt(nativeRate, std::min<UINT32>(nativeChannels, 2), false) || attempt(nativeRate, nativeChannels, false) ||
           attempt(nativeRate, nativeChannels, true);
}

std::string reason(HRESULT result) {
    char text[64];
    snprintf(text, sizeof text, "error 0x%08lX", static_cast<unsigned long>(result));
    return denied(result) ? "the device refused access (camera or microphone access may be off in the Windows privacy settings, or the device is not ready)" : text;
}

}

std::vector<CaptureDevice> captureDevices() {
    std::vector<CaptureDevice> list = listed(true);
    const std::vector<CaptureDevice> sound = listed(false);
    list.insert(list.end(), sound.begin(), sound.end());
    return list;
}

CaptureAccess captureAccess(bool) { return CaptureAccess::Authorized; }

namespace {

struct Wake {
    std::atomic<bool> stop{false};
    std::atomic<bool> ended{false};
};

}

struct CaptureSession::Impl {
    std::unique_ptr<CaptureRecorder> recorder;
    std::unique_ptr<TestSource> test;
    std::vector<ComPtr<IMFMediaSource>> sources;
    ComPtr<IMFMediaSource> joined;
    ComPtr<IMFSourceReader> reader;
    std::shared_ptr<Wake> wake = std::make_shared<Wake>();
    std::thread worker;
    int width = 0, height = 0, rate = 0, channels = 0;
    LONG stride = 0;
    bool floating = false;
    DWORD videoStream = DWORD(-1), soundStream = DWORD(-1);

    void run(const Wake& w, IMFSourceReader* source) {
        comReady();
        std::vector<int16_t> pcm;
        while (!w.stop) {
            DWORD index = 0, flags = 0;
            LONGLONG time = 0;
            ComPtr<IMFSample> sample;
            const HRESULT result = source->ReadSample(DWORD(MF_SOURCE_READER_ANY_STREAM), 0, &index, &flags, &time, &sample);
            if (w.stop) break;
            if (FAILED(result) || (flags & MF_SOURCE_READERF_ERROR)) {
                recorder->fail("the capture stopped: " + reason(result));
                break;
            }
            if (flags & MF_SOURCE_READERF_ENDOFSTREAM) {
                if (index == videoStream || videoStream == DWORD(-1)) break;
                continue;
            }
            if (!sample) continue;
            const double seconds = double(time) / 1e7;
            if (index == videoStream) {
                ComPtr<IMFMediaBuffer> buffer;
                ComPtr<IMF2DBuffer2> planes;
                BYTE* bytes = nullptr;
                BYTE* start = nullptr;
                DWORD size = 0;
                LONG pitch = stride ? std::abs(stride) : LONG(width);
                bool flat = false;
                if (SUCCEEDED(sample->GetBufferByIndex(0, &buffer)) && SUCCEEDED(buffer.As(&planes)) &&
                    SUCCEEDED(planes->Lock2DSize(MF2DBuffer_LockFlags_Read, &bytes, &pitch, &start, &size)) && pitch > 0) {
                    size -= DWORD(bytes - start);
                } else if (SUCCEEDED(sample->ConvertToContiguousBuffer(&buffer)) && SUCCEEDED(buffer->Lock(&bytes, nullptr, &size))) {
                    planes.Reset();
                    flat = true;
                } else {
                    continue;
                }
                const size_t rows = std::max<size_t>(size_t(height), size_t(size) / size_t(std::max<LONG>(pitch, 1)) * 2 / 3);
                const size_t luma = size_t(pitch) * rows;
                if (pitch >= width && size >= luma + size_t(pitch) * size_t((height + 1) / 2)) {
                    Picture p;
                    p.width = width;
                    p.height = height;
                    p.chromaWidth = (width + 1) / 2;
                    p.chromaHeight = (height + 1) / 2;
                    p.interleaved = true;
                    p.plane[0] = bytes;
                    p.plane[1] = bytes + luma;
                    p.stride[0] = p.stride[1] = size_t(pitch);
                    recorder->video(p, nullptr, seconds);
                }
                if (flat) buffer->Unlock();
                else planes->Unlock2D();
            } else if (index == soundStream && channels > 0) {
                ComPtr<IMFMediaBuffer> buffer;
                BYTE* bytes = nullptr;
                DWORD size = 0;
                if (FAILED(sample->ConvertToContiguousBuffer(&buffer)) || FAILED(buffer->Lock(&bytes, nullptr, &size))) continue;
                const size_t frames = size / size_t(channels * (floating ? 4 : 2));
                const int16_t* samples = reinterpret_cast<const int16_t*>(bytes);
                if (floating) {
                    pcm.resize(frames * size_t(channels));
                    const float* values = reinterpret_cast<const float*>(bytes);
                    for (size_t i = 0; i < pcm.size(); ++i) pcm[i] = int16_t(std::clamp(std::lround(values[i] * 32768.0f), -32768l, 32767l));
                    samples = pcm.data();
                }
                if (frames) recorder->audio(samples, frames, rate, channels, seconds);
                buffer->Unlock();
            }
        }
    }

    void halt() {
        test.reset();
        wake->stop = true;
        if (joined) joined->Shutdown();
        for (auto& source : sources) source->Shutdown();
        for (int waited = 0; worker.joinable() && !wake->ended && waited < 300; ++waited) std::this_thread::sleep_for(std::chrono::milliseconds(10));
        if (worker.joinable() && wake->ended) worker.join();
        else if (worker.joinable()) worker.detach();
        reader.Reset();
        joined.Reset();
        sources.clear();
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
    const CaptureCalls* mf = captureCalls();
    if (!mf) return fail("Media Foundation is not available on this system");
    std::string problem;
    if (pictures) {
        ComPtr<IMFMediaSource> camera = openSource(spec.video, true, problem);
        if (!camera) return fail(problem);
        s.sources.push_back(camera);
    }
    if (sound && !spec.record.empty()) {
        ComPtr<IMFMediaSource> microphone = openSource(spec.audio, false, problem);
        if (!microphone) return fail(problem);
        s.sources.push_back(microphone);
    }
    ComPtr<IMFMediaSource> source = s.sources[0];
    if (s.sources.size() > 1) {
        ComPtr<IMFCollection> both;
        if (FAILED(mf->collection(&both))) return fail("the capture could not be set up");
        for (auto& item : s.sources) both->AddElement(item.Get());
        if (FAILED(mf->aggregate(both.Get(), &source))) return fail("the camera and the microphone could not be opened together");
        s.joined = source;
    }
    ComPtr<IMFAttributes> settings;
    if (FAILED(mf->attributes(&settings, 2))) return fail("the capture could not be set up");
    settings->SetUINT32(MF_SOURCE_READER_ENABLE_VIDEO_PROCESSING, TRUE);
    const HRESULT made = mf->reader(source.Get(), settings.Get(), &s.reader);
    if (FAILED(made)) return fail("the capture could not be started: " + reason(made));
    s.reader->SetStreamSelection(DWORD(MF_SOURCE_READER_ALL_STREAMS), FALSE);
    for (DWORD index = 0; index < 64; ++index) {
        ComPtr<IMFMediaType> type;
        if (FAILED(s.reader->GetNativeMediaType(index, 0, &type))) break;
        GUID major = GUID_NULL;
        type->GetMajorType(&major);
        if (major == MFMediaType_Video && s.videoStream == DWORD(-1)) s.videoStream = index;
        if (major == MFMediaType_Audio) s.soundStream = index;
    }
    if (pictures) {
        if (s.videoStream == DWORD(-1) || FAILED(s.reader->SetStreamSelection(s.videoStream, TRUE)) || !pickVideo(s.reader.Get(), s.videoStream, s.width, s.height, s.stride)) {
            return fail("the camera pictures could not be read");
        }
    }
    if (sound && !spec.record.empty()) {
        if (s.soundStream == DWORD(-1) || FAILED(s.reader->SetStreamSelection(s.soundStream, TRUE)) || !pickSound(s.reader.Get(), s.soundStream, s.rate, s.channels, s.floating)) {
            return fail("the microphone sound could not be read");
        }
    } else {
        s.soundStream = DWORD(-1);
    }
    s.worker = std::thread([&s, wake = s.wake, held = s.reader] {
        s.run(*wake, held.Get());
        wake->ended = true;
    });
    return out;
}

bool CaptureSession::failed(std::string* error) const { return impl->recorder->failed(error); }
CaptureTotals CaptureSession::totals() const { return impl->recorder->totals(); }

bool CaptureSession::finish(std::string* error) {
    impl->halt();
    return impl->recorder->finish(error);
}

}
