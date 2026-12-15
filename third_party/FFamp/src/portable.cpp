#include "portable.h"
#ifdef _WIN32
#include <sys/stat.h>
#include <windows.h>
#else
#include <sys/stat.h>
#include <cerrno>
#include <cstring>
#endif

namespace absent {

#ifdef _WIN32
namespace {

std::wstring wide(const std::string& text) {
    const int count = MultiByteToWideChar(CP_UTF8, 0, text.data(), int(text.size()), nullptr, 0);
    std::wstring out(size_t(count > 0 ? count : 0), L'\0');
    if (count > 0) MultiByteToWideChar(CP_UTF8, 0, text.data(), int(text.size()), out.data(), count);
    return out;
}

std::wstring native(const std::string& path) {
    const std::wstring given = wide(path);
    if (given.size() < 240 || given.rfind(L"\\\\?\\", 0) == 0) return given;
    const DWORD size = GetFullPathNameW(given.c_str(), 0, nullptr, nullptr);
    std::wstring full(size, L'\0');
    const DWORD made = size ? GetFullPathNameW(given.c_str(), size, full.data(), nullptr) : 0;
    if (!made || made >= size) return given;
    full.resize(made);
    if (full.rfind(L"\\\\", 0) == 0) return full[2] == L'?' || full[2] == L'.' ? full : L"\\\\?\\UNC\\" + full.substr(2);
    return full.size() > 2 && full[1] == L':' ? L"\\\\?\\" + full : given;
}

}

FILE* openFile(const std::string& path, const char* mode) {
    static const int streams = _getmaxstdio() < 8192 ? _setmaxstdio(8192) : _getmaxstdio();
    (void)streams;
    const std::wstring how = wide(mode);
    return _wfopen(native(path).c_str(), how.c_str());
}

void removeFile(const std::string& path) { _wremove(native(path).c_str()); }

bool renameFile(const std::string& from, const std::string& to) {
    const std::wstring source = native(from), target = native(to);
    for (int tries = 0;; ++tries) {
        if (MoveFileExW(source.c_str(), target.c_str(), MOVEFILE_REPLACE_EXISTING)) return true;
        const DWORD why = GetLastError();
        if (tries >= 40 || (why != ERROR_ACCESS_DENIED && why != ERROR_SHARING_VIOLATION && why != ERROR_LOCK_VIOLATION)) return false;
        Sleep(250);
    }
}

std::string systemProblem() { return "Windows error " + std::to_string(GetLastError()); }

bool sameFile(const std::string& a, const std::string& b) {
    if (a == b) return true;
    BY_HANDLE_FILE_INFORMATION info[2]{};
    const std::string* paths[2] = {&a, &b};
    for (int i = 0; i < 2; ++i) {
        HANDLE handle = CreateFileW(native(*paths[i]).c_str(), 0, FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE, nullptr, OPEN_EXISTING, FILE_FLAG_BACKUP_SEMANTICS, nullptr);
        if (handle == INVALID_HANDLE_VALUE) return false;
        const bool known = GetFileInformationByHandle(handle, &info[i]) != 0;
        CloseHandle(handle);
        if (!known) return false;
    }
    return info[0].dwVolumeSerialNumber == info[1].dwVolumeSerialNumber && info[0].nFileIndexHigh == info[1].nFileIndexHigh && info[0].nFileIndexLow == info[1].nFileIndexLow;
}

int64_t fileBytes(const std::string& path) {
    struct _stat64 status;
    return _wstat64(native(path).c_str(), &status) == 0 ? int64_t(status.st_size) : 0;
}

bool utcParts(time_t seconds, struct tm& parts) { return gmtime_s(&parts, &seconds) == 0; }
#else
FILE* openFile(const std::string& path, const char* mode) { return fopen(path.c_str(), mode); }

void removeFile(const std::string& path) { remove(path.c_str()); }

bool renameFile(const std::string& from, const std::string& to) { return rename(from.c_str(), to.c_str()) == 0; }

std::string systemProblem() { return std::strerror(errno); }

bool sameFile(const std::string& a, const std::string& b) {
    struct stat first, second;
    return a == b || (stat(a.c_str(), &first) == 0 && stat(b.c_str(), &second) == 0 && first.st_dev == second.st_dev && first.st_ino == second.st_ino);
}

int64_t fileBytes(const std::string& path) {
    struct stat status;
    return stat(path.c_str(), &status) == 0 ? int64_t(status.st_size) : 0;
}

bool utcParts(time_t seconds, struct tm& parts) { return gmtime_r(&seconds, &parts) != nullptr; }
#endif

}
