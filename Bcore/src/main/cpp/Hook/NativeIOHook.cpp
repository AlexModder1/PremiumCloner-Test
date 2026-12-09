#include "NativeIOHook.h"
#include "CrashLogger.h"
#include "../IO.h"
#include "../Log.h"
#include "../SandHook/xdl.h"
#ifdef __aarch64__
#include "And64InlineHook/And64InlineHook.hpp"
#endif

#include <fcntl.h>
#include <sys/stat.h>
#include <sys/mman.h>
#include <sys/syscall.h>
#include <unistd.h>
#include <dirent.h>
#include <stdio.h>
#include <stdarg.h>
#include <errno.h>
#include <link.h>
#include <limits.h>
#include <elf.h>
#include <string.h>
#include <string>
#include <mutex>
#include <unordered_set>
#include <unordered_map>

#ifndef MFD_CLOEXEC
#define MFD_CLOEXEC 0x0001U
#endif

static std::mutex g_hook_mutex;
static bool g_native_io_initialized = false;
static std::unordered_set<uintptr_t> g_patched_bases;

static inline bool shouldRedirect(const char *path) {
    return path != nullptr && path[0] == '/';
}

static inline bool needsModeArg(int flags) {
    if (flags & O_CREAT) return true;
#ifdef O_TMPFILE
    if ((flags & O_TMPFILE) == O_TMPFILE) return true;
#endif
    return false;
}

static bool endsWith(const char *str, const char *suffix) {
    if (!str || !suffix) return false;
    size_t slen = strlen(str);
    size_t xlen = strlen(suffix);
    if (slen < xlen) return false;
    return memcmp(str + slen - xlen, suffix, xlen) == 0;
}

enum ProcFilterKind {
    PROC_NONE = 0,
    PROC_MAPS,
    PROC_SMAPS,
    PROC_STATUS,
    PROC_STAT,
    PROC_COMM
};

static ProcFilterKind getProcFilterKind(const char *path) {
    if (!path || strncmp(path, "/proc/", 6) != 0) return PROC_NONE;
    if (endsWith(path, "/smaps")) return PROC_SMAPS;
    if (endsWith(path, "/maps") || endsWith(path, "/mounts") || endsWith(path, "/mountinfo")) return PROC_MAPS;
    if (endsWith(path, "/status")) return PROC_STATUS;
    if (endsWith(path, "/stat")) return PROC_STAT;
    if (endsWith(path, "/comm")) return PROC_COMM;
    return PROC_NONE;
}

static std::string redirectProcCmdlineIfNeeded(const char *path) {
    if (path && strncmp(path, "/proc/", 6) == 0 && endsWith(path, "/cmdline")) {
        std::string r = IO::redirectPathStr("/proc/self/cmdline");
        if (r != "/proc/self/cmdline") return r;
    }
    return IO::redirectPathStr(path);
}

static bool isHiddenProcLine(const char *line, size_t len) {
    auto has = [&](const char *needle) {
        size_t nlen = strlen(needle);
        if (len < nlen) return false;
        for (size_t i = 0; i <= len - nlen; ++i) {
            if (memcmp(line + i, needle, nlen) == 0) return true;
        }
        return false;
    };
    if (has("libRIYAZcore")) return true;
    if (has("libblackbox")) return true;
    if (has("libsandhook")) return true;
    if (has("libpine")) return true;
    if (has("libdobby")) return true;
    if (has("com.google-")) return true;
    if (has("/com.google/")) return true;
    if (has("/com.google:")) return true;
    if (has("/SdCard/")) return true;
    if (has("/jit-cache") || has("memfd:jit-cache")) return true;
    if (len >= 7 && memcmp(line + len - 7, "/SdCard", 7) == 0) return true;
    return false;
}

static bool isSmapsHeader(const char *line, size_t len) {
    if (len < 4) return false;
    char c = line[0];
    bool isHex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
    if (!isHex) return false;
    for (size_t i = 1; i < len && i < 20; ++i) {
        if (line[i] == '-') return true;
        if (line[i] == ' ' || line[i] == ':') return false;
    }
    return false;
}

#include <atomic>
#include <dlfcn.h>

struct IoTraceEntry {
    pid_t tid;
    uintptr_t caller;
    char fn[20];
    char path[180];
};
static constexpr int kIoTraceCap = 64;
static IoTraceEntry g_io_trace[kIoTraceCap];
static std::atomic<uint32_t> g_io_trace_idx{0};

static constexpr int kSecTraceCap = 128;
static IoTraceEntry g_sec_trace[kSecTraceCap];
static std::atomic<uint32_t> g_sec_trace_idx{0};

static constexpr int kAnogsTraceCap = 128;
static IoTraceEntry g_anogs_trace[kAnogsTraceCap];
static std::atomic<uint32_t> g_anogs_trace_idx{0};

static std::atomic<uintptr_t> g_anogs_start{0};
static std::atomic<uintptr_t> g_anogs_end{0};

static inline void writeTraceEntry(IoTraceEntry &e, const char *fn, const char *path, void *retAddr) {
    e.tid = gettid();
    e.caller = (uintptr_t) retAddr;
    if (fn) {
        strncpy(e.fn, fn, sizeof(e.fn) - 1);
        e.fn[sizeof(e.fn) - 1] = '\0';
    } else {
        e.fn[0] = '\0';
    }
    if (path) {
        strncpy(e.path, path, sizeof(e.path) - 1);
        e.path[sizeof(e.path) - 1] = '\0';
    } else {
        e.path[0] = '\0';
    }
}

static bool isInterestingSecCall(const char *fn, const char *path, uintptr_t caller) {
    uintptr_t aStart = g_anogs_start.load(std::memory_order_relaxed);
    uintptr_t aEnd = g_anogs_end.load(std::memory_order_relaxed);
    if (aStart && caller >= aStart && caller < aEnd) {
        return true;
    }
    if (fn) {
        if (strcmp(fn, "dl_iterate_phdr") == 0 ||
            strcmp(fn, "readlink") == 0 ||
            strcmp(fn, "readlinkat") == 0 ||
            strcmp(fn, "realpath") == 0 ||
            strcmp(fn, "getcwd") == 0 ||
            strcmp(fn, "__system_property_get") == 0 ||
            strncmp(fn, "syscall", 7) == 0 ||
            strcmp(fn, "dlopen") == 0 ||
            strcmp(fn, "android_dlopen_ext") == 0) {
            return true;
        }
    }
    if (path) {
        if (strstr(path, ".pak") || strstr(path, "ProgramBinaryCache") ||
            strstr(path, "/Content/") || strstr(path, "/Saved/SaveGames")) {
            return false;
        }
        if (strncmp(path, "/proc/", 6) == 0 || strncmp(path, "/sys/", 5) == 0 ||
            strncmp(path, "/data/app/", 10) == 0 || strncmp(path, "/data/user/", 11) == 0 ||
            strncmp(path, "/data/data/", 11) == 0) {
            return true;
        }
    }
    return false;
}

static void recordIoTrace(const char *fn, const char *path, void *retAddr) {
    if (path && (strstr(path, ".pak") || strstr(path, "ProgramBinaryCache") ||
                 strstr(path, "/Content/") || strstr(path, "/Saved/SaveGames") ||
                 strncmp(path, "/proc/self/task/", 16) == 0)) {
        return;
    }
    uintptr_t ca = (uintptr_t) retAddr;
    uintptr_t aStart = g_anogs_start.load(std::memory_order_relaxed);
    uintptr_t aEnd = g_anogs_end.load(std::memory_order_relaxed);
    bool inAnogs = (aStart && ca >= aStart && ca < aEnd);
    if (inAnogs) {
        uint32_t aidx = g_anogs_trace_idx.fetch_add(1, std::memory_order_relaxed) % kAnogsTraceCap;
        writeTraceEntry(g_anogs_trace[aidx], fn, path, retAddr);
    }
    if (!inAnogs || (path && strstr(path, "/SdCard"))) {
        uint32_t idx = g_io_trace_idx.fetch_add(1, std::memory_order_relaxed) % kIoTraceCap;
        writeTraceEntry(g_io_trace[idx], fn, path, retAddr);
    }
    if (isInterestingSecCall(fn, path, ca)) {
        uint32_t sidx = g_sec_trace_idx.fetch_add(1, std::memory_order_relaxed) % kSecTraceCap;
        writeTraceEntry(g_sec_trace[sidx], fn, path, retAddr);
    }
}

static void dumpTraceRing(int fd, const char *header, const IoTraceEntry *ring, int cap, const std::atomic<uint32_t> &idxAtom) {
    uint32_t total = idxAtom.load(std::memory_order_relaxed);
    uint32_t count = total < (uint32_t) cap ? total : (uint32_t) cap;
    uint32_t start = total - count;
    char line[512];
    auto emit = [&](const char *s) {
        __android_log_print(ANDROID_LOG_ERROR, "NativeCrash", "%s", s);
        if (fd >= 0) {
            write(fd, s, strlen(s));
            write(fd, "\n", 1);
        }
    };
    emit(header);
    for (uint32_t i = 0; i < count; ++i) {
        const IoTraceEntry &e = ring[(start + i) % cap];
        Dl_info dl{};
        if (e.caller && dladdr((void *) e.caller, &dl) && dl.dli_fname) {
            uintptr_t off = e.caller - (uintptr_t) dl.dli_fbase;
            const char *baseName = strrchr(dl.dli_fname, '/');
            baseName = baseName ? baseName + 1 : dl.dli_fname;
            snprintf(line, sizeof(line), "  [tid=%d] %s(%s) <- %s + 0x%lx",
                     e.tid, e.fn, e.path, baseName, (unsigned long) off);
        } else {
            snprintf(line, sizeof(line), "  [tid=%d] %s(%s) <- 0x%lx",
                     e.tid, e.fn, e.path, (unsigned long) e.caller);
        }
        emit(line);
    }
}

void NativeIOHook::dumpRecentCalls(int fd) {
    dumpTraceRing(fd, "--- RECENT IO CALLS (oldest -> newest) ---", g_io_trace, kIoTraceCap, g_io_trace_idx);
    dumpTraceRing(fd, "--- SECURITY / ANOGS / PROC / PROP TRACE (oldest -> newest) ---", g_sec_trace, kSecTraceCap, g_sec_trace_idx);
    dumpTraceRing(fd, "--- LIBANOGS ONLY TRACE (oldest -> newest) ---", g_anogs_trace, kAnogsTraceCap, g_anogs_trace_idx);
}

// --- Original function pointers (resolved directly from libc.so) ---
static int (*orig_open)(const char *, int, ...) = nullptr;
static int (*orig_open_2)(const char *, int) = nullptr;
static int (*orig_openat)(int, const char *, int, ...) = nullptr;
static int (*orig_openat_2)(int, const char *, int) = nullptr;
static int (*orig_access)(const char *, int) = nullptr;
static int (*orig_faccessat)(int, const char *, int, int) = nullptr;
static int (*orig_mkdir)(const char *, mode_t) = nullptr;
static int (*orig_mkdirat)(int, const char *, mode_t) = nullptr;
static int (*orig_stat)(const char *, struct stat *) = nullptr;
static int (*orig_lstat)(const char *, struct stat *) = nullptr;
static int (*orig_fstatat)(int, const char *, struct stat *, int) = nullptr;
static int (*orig_statfs)(const char *, void *) = nullptr;
static int (*orig_statfs64)(const char *, void *) = nullptr;
static int (*orig_statvfs)(const char *, void *) = nullptr;
static int (*orig_statvfs64)(const char *, void *) = nullptr;
static int (*orig_rename)(const char *, const char *) = nullptr;
static int (*orig_renameat)(int, const char *, int, const char *) = nullptr;
static int (*orig_unlink)(const char *) = nullptr;
static int (*orig_unlinkat)(int, const char *, int) = nullptr;
static int (*orig_remove)(const char *) = nullptr;
static int (*orig_rmdir)(const char *) = nullptr;
static int (*orig_chmod)(const char *, mode_t) = nullptr;
static DIR *(*orig_opendir)(const char *) = nullptr;
static FILE *(*orig_fopen)(const char *, const char *) = nullptr;
static ssize_t (*orig_readlink)(const char *, char *, size_t) = nullptr;
static ssize_t (*orig_readlinkat)(int, const char *, char *, size_t) = nullptr;
static int (*orig_dl_iterate_phdr)(int (*)(struct dl_phdr_info *, size_t, void *), void *) = nullptr;
static char *(*orig_realpath)(const char *, char *) = nullptr;
static char *(*orig_getcwd)(char *, size_t) = nullptr;
static int (*orig___system_property_get)(const char *, char *) = nullptr;
static void *(*orig_dlopen)(const char *, int) = nullptr;
static void *(*orig_android_dlopen_ext)(const char *, int, const void *) = nullptr;
static long (*orig_syscall)(long, long, long, long, long, long, long) = nullptr;
static void (*orig_free)(void *) = nullptr;

#ifdef __aarch64__
extern "C" {
    uintptr_t g_anogs_kill_sleep_ret __attribute__((visibility("hidden"))) = 0;
    uintptr_t g_anogs_kill_epilogue __attribute__((visibility("hidden"))) = 0;
    void *g_orig_sleep_ptr __attribute__((visibility("hidden"))) = nullptr;
}
static std::atomic<uintptr_t> g_anogs_bad_free_ret{0};

__attribute__((naked)) static unsigned int new_anogs_sleep(unsigned int) {
    __asm__ __volatile__(
        "adrp x9, g_anogs_kill_sleep_ret\n"
        "ldr x9, [x9, :lo12:g_anogs_kill_sleep_ret]\n"
        "cbz x9, 1f\n"
        "cmp x30, x9\n"
        "b.ne 1f\n"
        "adrp x10, g_anogs_kill_epilogue\n"
        "ldr x10, [x10, :lo12:g_anogs_kill_epilogue]\n"
        "br x10\n"
        "1:\n"
        "adrp x11, g_orig_sleep_ptr\n"
        "ldr x11, [x11, :lo12:g_orig_sleep_ptr]\n"
        "br x11\n"
    );
}

static void new_anogs_free(void *ptr) {
    uintptr_t badRet = g_anogs_bad_free_ret.load(std::memory_order_relaxed);
    if (badRet && (uintptr_t) __builtin_return_address(0) == badRet) {
        return;
    }
    if (orig_free) {
        orig_free(ptr);
    }
}
#endif

static int maybeOpenFilteredProc(const char *pathname, int flags) {
    ProcFilterKind kind = getProcFilterKind(pathname);
    if ((flags & O_ACCMODE) != O_RDONLY || kind == PROC_NONE) {
        return -1;
    }
#ifdef __aarch64__
    if (g_anogs_kill_sleep_ret == 0) {
        NativeIOHook::refresh();
    }
#endif
    if (!orig_openat) return -1;

    int origFd = orig_openat(AT_FDCWD, pathname, flags);
    if (origFd < 0) return -1;

#ifdef __NR_memfd_create
    unsigned int mfdFlags = (flags & O_CLOEXEC) ? MFD_CLOEXEC : 0;
    int mfd = (int) syscall(__NR_memfd_create, "jit-cache", mfdFlags);
#else
    int mfd = -1;
#endif
    if (mfd < 0) {
        return origFd;
    }

    char readBuf[4096];
    std::string line;
    bool skipSmapsBlock = false;

    auto flushLine = [&](const std::string &ln, bool addNl) {
        if (kind == PROC_STATUS) {
            if (ln.compare(0, 5, "Name:") == 0 && ln.find("com.google") != std::string::npos) {
                static const char kRepl[] = "Name:\tcom.pubg.imobile";
                write(mfd, kRepl, sizeof(kRepl) - 1);
                if (addNl) write(mfd, "\n", 1);
                return;
            }
            if (!ln.empty()) write(mfd, ln.data(), ln.size());
            if (addNl) write(mfd, "\n", 1);
            return;
        }
        if (kind == PROC_STAT) {
            size_t lp = ln.find('(');
            size_t rp = ln.rfind(')');
            if (lp != std::string::npos && rp != std::string::npos && rp > lp) {
                std::string comm = ln.substr(lp + 1, rp - lp - 1);
                if (comm.find("com.google") != std::string::npos) {
                    write(mfd, ln.data(), lp + 1);
                    static const char kPkg[] = "com.pubg.imobile";
                    write(mfd, kPkg, sizeof(kPkg) - 1);
                    write(mfd, ln.data() + rp, ln.size() - rp);
                    if (addNl) write(mfd, "\n", 1);
                    return;
                }
            }
            if (!ln.empty()) write(mfd, ln.data(), ln.size());
            if (addNl) write(mfd, "\n", 1);
            return;
        }
        if (kind == PROC_COMM) {
            if (ln.find("com.google") != std::string::npos) {
                static const char kPkg[] = "com.pubg.imobile";
                write(mfd, kPkg, sizeof(kPkg) - 1);
                if (addNl) write(mfd, "\n", 1);
                return;
            }
            if (!ln.empty()) write(mfd, ln.data(), ln.size());
            if (addNl) write(mfd, "\n", 1);
            return;
        }
        bool hide = false;
        if (kind == PROC_SMAPS) {
            if (isSmapsHeader(ln.data(), ln.size())) {
                skipSmapsBlock = isHiddenProcLine(ln.data(), ln.size());
                hide = skipSmapsBlock;
            } else {
                hide = skipSmapsBlock;
            }
        } else {
            hide = isHiddenProcLine(ln.data(), ln.size());
        }
        if (!hide && !ln.empty()) {
            write(mfd, ln.data(), ln.size());
        }
        if (!hide && addNl) {
            write(mfd, "\n", 1);
        }
    };

    for (;;) {
        ssize_t n = read(origFd, readBuf, sizeof(readBuf));
        if (n <= 0) break;
        for (ssize_t i = 0; i < n; ++i) {
            if (readBuf[i] == '\n') {
                flushLine(line, true);
                line.clear();
            } else {
                line.push_back(readBuf[i]);
            }
        }
    }
    if (!line.empty()) {
        flushLine(line, false);
    }

    close(origFd);
    lseek(mfd, 0, SEEK_SET);
    return mfd;
}

static ssize_t sanitizeReadlinkBuf(char *buf, ssize_t len, size_t bufsiz) {
    if (len <= 0 || !buf || bufsiz == 0) return len;
    std::string s(buf, (size_t) len);
    static const char kHostDataPrefix[] = "/data/user/0/com.google/files/data/user/0/com.pubg.imobile";
    static const char kRealDataPrefix[] = "/data/user/0/com.pubg.imobile";
    static const char kHostSdPrefix[]   = "/storage/emulated/0/SdCard";
    static const char kRealSdPrefix[]   = "/storage/emulated/0";

    if (s.compare(0, sizeof(kHostDataPrefix) - 1, kHostDataPrefix) == 0) {
        s.replace(0, sizeof(kHostDataPrefix) - 1, kRealDataPrefix);
    } else if (s.compare(0, sizeof(kHostSdPrefix) - 1, kHostSdPrefix) == 0) {
        s.replace(0, sizeof(kHostSdPrefix) - 1, kRealSdPrefix);
    } else {
        return len;
    }

    size_t copyLen = s.size() < bufsiz ? s.size() : bufsiz;
    memcpy(buf, s.data(), copyLen);
    return (ssize_t) copyLen;
}

static bool isHiddenReadlinkTarget(const char *buf, ssize_t len) {
    if (len <= 0 || !buf) return false;
    std::string s(buf, (size_t) len);
    return s.find("libRIYAZcore") != std::string::npos ||
           s.find("libblackbox") != std::string::npos ||
           s.find("libsandhook") != std::string::npos ||
           s.find("libpine") != std::string::npos ||
           s.find("libdobby") != std::string::npos ||
           s.find("libHASAD") != std::string::npos ||
           s.find("jit-cache") != std::string::npos ||
           s.find("com.google-") != std::string::npos ||
           s.find("/com.google/") != std::string::npos ||
           s.find("/com.google:") != std::string::npos;
}

// --- Hook implementations ---
static int new_open(const char *pathname, int flags, ...) {
    recordIoTrace("open", pathname, __builtin_return_address(0));
    mode_t mode = 0;
    bool hasMode = needsModeArg(flags);
    if (hasMode) {
        va_list args;
        va_start(args, flags);
        mode = (mode_t) va_arg(args, int);
        va_end(args);
    }
    if (shouldRedirect(pathname)) {
        int mfd = maybeOpenFilteredProc(pathname, flags);
        if (mfd >= 0) return mfd;
        std::string r = redirectProcCmdlineIfNeeded(pathname);
        if (hasMode) {
            return orig_open(r.c_str(), flags, mode);
        }
        return orig_open(r.c_str(), flags);
    }
    if (hasMode) {
        return orig_open(pathname, flags, mode);
    }
    return orig_open(pathname, flags);
}

static int new_open_2(const char *pathname, int flags) {
    recordIoTrace("__open_2", pathname, __builtin_return_address(0));
    if (shouldRedirect(pathname)) {
        int mfd = maybeOpenFilteredProc(pathname, flags);
        if (mfd >= 0) return mfd;
        std::string r = redirectProcCmdlineIfNeeded(pathname);
        return orig_open_2(r.c_str(), flags);
    }
    return orig_open_2(pathname, flags);
}

static int new_openat(int dirfd, const char *pathname, int flags, ...) {
    recordIoTrace("openat", pathname, __builtin_return_address(0));
    mode_t mode = 0;
    bool hasMode = needsModeArg(flags);
    if (hasMode) {
        va_list args;
        va_start(args, flags);
        mode = (mode_t) va_arg(args, int);
        va_end(args);
    }
    if (shouldRedirect(pathname)) {
        int mfd = maybeOpenFilteredProc(pathname, flags);
        if (mfd >= 0) return mfd;
        std::string r = redirectProcCmdlineIfNeeded(pathname);
        if (hasMode) {
            return orig_openat(dirfd, r.c_str(), flags, mode);
        }
        return orig_openat(dirfd, r.c_str(), flags);
    }
    if (hasMode) {
        return orig_openat(dirfd, pathname, flags, mode);
    }
    return orig_openat(dirfd, pathname, flags);
}

static int new_openat_2(int dirfd, const char *pathname, int flags) {
    recordIoTrace("__openat_2", pathname, __builtin_return_address(0));
    if (shouldRedirect(pathname)) {
        int mfd = maybeOpenFilteredProc(pathname, flags);
        if (mfd >= 0) return mfd;
        std::string r = redirectProcCmdlineIfNeeded(pathname);
        return orig_openat_2(dirfd, r.c_str(), flags);
    }
    return orig_openat_2(dirfd, pathname, flags);
}

static int new_access(const char *pathname, int mode) {
    recordIoTrace("access", pathname, __builtin_return_address(0));
    if (shouldRedirect(pathname)) {
        std::string r = redirectProcCmdlineIfNeeded(pathname);
        return orig_access(r.c_str(), mode);
    }
    return orig_access(pathname, mode);
}

static int new_faccessat(int dirfd, const char *pathname, int mode, int flags) {
    recordIoTrace("faccessat", pathname, __builtin_return_address(0));
    if (shouldRedirect(pathname)) {
        std::string r = redirectProcCmdlineIfNeeded(pathname);
        return orig_faccessat(dirfd, r.c_str(), mode, flags);
    }
    return orig_faccessat(dirfd, pathname, mode, flags);
}

static int new_mkdir(const char *pathname, mode_t mode) {
    if (shouldRedirect(pathname)) {
        std::string r = redirectProcCmdlineIfNeeded(pathname);
        return orig_mkdir(r.c_str(), mode);
    }
    return orig_mkdir(pathname, mode);
}

static int new_mkdirat(int dirfd, const char *pathname, mode_t mode) {
    if (shouldRedirect(pathname)) {
        std::string r = redirectProcCmdlineIfNeeded(pathname);
        return orig_mkdirat(dirfd, r.c_str(), mode);
    }
    return orig_mkdirat(dirfd, pathname, mode);
}

static int new_stat(const char *pathname, struct stat *statbuf) {
    recordIoTrace("stat", pathname, __builtin_return_address(0));
    if (shouldRedirect(pathname)) {
        std::string r = redirectProcCmdlineIfNeeded(pathname);
        return orig_stat(r.c_str(), statbuf);
    }
    return orig_stat(pathname, statbuf);
}

static int new_statfs(const char *pathname, void *buf) {
    recordIoTrace("statfs", pathname, __builtin_return_address(0));
    if (shouldRedirect(pathname)) {
        std::string r = redirectProcCmdlineIfNeeded(pathname);
        return orig_statfs(r.c_str(), buf);
    }
    return orig_statfs(pathname, buf);
}

static int new_statfs64(const char *pathname, void *buf) {
    recordIoTrace("statfs64", pathname, __builtin_return_address(0));
    if (shouldRedirect(pathname)) {
        std::string r = redirectProcCmdlineIfNeeded(pathname);
        return orig_statfs64(r.c_str(), buf);
    }
    return orig_statfs64(pathname, buf);
}

static int new_statvfs(const char *pathname, void *buf) {
    recordIoTrace("statvfs", pathname, __builtin_return_address(0));
    if (shouldRedirect(pathname)) {
        std::string r = redirectProcCmdlineIfNeeded(pathname);
        return orig_statvfs(r.c_str(), buf);
    }
    return orig_statvfs(pathname, buf);
}

static int new_statvfs64(const char *pathname, void *buf) {
    recordIoTrace("statvfs64", pathname, __builtin_return_address(0));
    if (shouldRedirect(pathname)) {
        std::string r = redirectProcCmdlineIfNeeded(pathname);
        return orig_statvfs64(r.c_str(), buf);
    }
    return orig_statvfs64(pathname, buf);
}

static int new_lstat(const char *pathname, struct stat *statbuf) {
    recordIoTrace("lstat", pathname, __builtin_return_address(0));
    if (shouldRedirect(pathname)) {
        std::string r = redirectProcCmdlineIfNeeded(pathname);
        return orig_lstat(r.c_str(), statbuf);
    }
    return orig_lstat(pathname, statbuf);
}

static int new_fstatat(int dirfd, const char *pathname, struct stat *statbuf, int flags) {
    recordIoTrace("fstatat", pathname, __builtin_return_address(0));
    if (shouldRedirect(pathname)) {
        std::string r = redirectProcCmdlineIfNeeded(pathname);
        return orig_fstatat(dirfd, r.c_str(), statbuf, flags);
    }
    return orig_fstatat(dirfd, pathname, statbuf, flags);
}

static int new_rename(const char *oldpath, const char *newpath) {
    std::string ro = shouldRedirect(oldpath) ? IO::redirectPathStr(oldpath) : (oldpath ? oldpath : "");
    std::string rn = shouldRedirect(newpath) ? IO::redirectPathStr(newpath) : (newpath ? newpath : "");
    return orig_rename(oldpath ? ro.c_str() : nullptr, newpath ? rn.c_str() : nullptr);
}

static int new_renameat(int olddirfd, const char *oldpath, int newdirfd, const char *newpath) {
    std::string ro = shouldRedirect(oldpath) ? IO::redirectPathStr(oldpath) : (oldpath ? oldpath : "");
    std::string rn = shouldRedirect(newpath) ? IO::redirectPathStr(newpath) : (newpath ? newpath : "");
    return orig_renameat(olddirfd, oldpath ? ro.c_str() : nullptr, newdirfd, newpath ? rn.c_str() : nullptr);
}

static int new_unlink(const char *pathname) {
    if (shouldRedirect(pathname)) {
        std::string r = redirectProcCmdlineIfNeeded(pathname);
        return orig_unlink(r.c_str());
    }
    return orig_unlink(pathname);
}

static int new_unlinkat(int dirfd, const char *pathname, int flags) {
    if (shouldRedirect(pathname)) {
        std::string r = redirectProcCmdlineIfNeeded(pathname);
        return orig_unlinkat(dirfd, r.c_str(), flags);
    }
    return orig_unlinkat(dirfd, pathname, flags);
}

static int new_remove(const char *pathname) {
    if (shouldRedirect(pathname)) {
        std::string r = redirectProcCmdlineIfNeeded(pathname);
        return orig_remove(r.c_str());
    }
    return orig_remove(pathname);
}

static int new_rmdir(const char *pathname) {
    if (shouldRedirect(pathname)) {
        std::string r = redirectProcCmdlineIfNeeded(pathname);
        return orig_rmdir(r.c_str());
    }
    return orig_rmdir(pathname);
}

static int new_chmod(const char *pathname, mode_t mode) {
    if (shouldRedirect(pathname)) {
        std::string r = redirectProcCmdlineIfNeeded(pathname);
        return orig_chmod(r.c_str(), mode);
    }
    return orig_chmod(pathname, mode);
}

static DIR *new_opendir(const char *name) {
    recordIoTrace("opendir", name, __builtin_return_address(0));
    if (shouldRedirect(name)) {
        std::string r = IO::redirectPathStr(name);
        return orig_opendir(r.c_str());
    }
    return orig_opendir(name);
}

static FILE *new_fopen(const char *pathname, const char *mode) {
    recordIoTrace("fopen", pathname, __builtin_return_address(0));
    if (shouldRedirect(pathname)) {
        if (mode && mode[0] == 'r' && strchr(mode, '+') == nullptr) {
            int mfd = maybeOpenFilteredProc(pathname, O_RDONLY | O_CLOEXEC);
            if (mfd >= 0) {
                FILE *fp = fdopen(mfd, mode);
                if (fp) return fp;
                close(mfd);
            }
        }
        std::string r = redirectProcCmdlineIfNeeded(pathname);
        return orig_fopen(r.c_str(), mode);
    }
    return orig_fopen(pathname, mode);
}

static ssize_t new_readlink(const char *pathname, char *buf, size_t bufsiz) {
    recordIoTrace("readlink", pathname, __builtin_return_address(0));
    ssize_t res;
    if (shouldRedirect(pathname)) {
        std::string r = redirectProcCmdlineIfNeeded(pathname);
        res = orig_readlink(r.c_str(), buf, bufsiz);
    } else {
        res = orig_readlink(pathname, buf, bufsiz);
    }
    res = sanitizeReadlinkBuf(buf, res, bufsiz);
    if (res > 0 && isHiddenReadlinkTarget(buf, res)) {
        errno = ENOENT;
        return -1;
    }
    return res;
}

static ssize_t new_readlinkat(int dirfd, const char *pathname, char *buf, size_t bufsiz) {
    recordIoTrace("readlinkat", pathname, __builtin_return_address(0));
    ssize_t res;
    if (shouldRedirect(pathname)) {
        std::string r = redirectProcCmdlineIfNeeded(pathname);
        res = orig_readlinkat(dirfd, r.c_str(), buf, bufsiz);
    } else {
        res = orig_readlinkat(dirfd, pathname, buf, bufsiz);
    }
    res = sanitizeReadlinkBuf(buf, res, bufsiz);
    if (res > 0 && isHiddenReadlinkTarget(buf, res)) {
        errno = ENOENT;
        return -1;
    }
    return res;
}

struct DlFilterCtx {
    int (*orig_cb)(struct dl_phdr_info *, size_t, void *);
    void *orig_data;
};

static int filteredDlCallback(struct dl_phdr_info *info, size_t size, void *data) {
    auto *ctx = static_cast<DlFilterCtx *>(data);
    if (info && info->dlpi_name) {
        const char *n = info->dlpi_name;
        if (strstr(n, "libRIYAZcore") || strstr(n, "libblackbox") ||
            strstr(n, "libsandhook") || strstr(n, "libpine") ||
            strstr(n, "libdobby") || strstr(n, "libHASAD") ||
            strstr(n, "com.google-") || strstr(n, "/com.google/")) {
            return 0;
        }
    }
    return ctx->orig_cb(info, size, ctx->orig_data);
}

static int new_dl_iterate_phdr(int (*callback)(struct dl_phdr_info *, size_t, void *), void *data) {
    recordIoTrace("dl_iterate_phdr", "", __builtin_return_address(0));
#ifdef __aarch64__
    if (g_anogs_kill_sleep_ret == 0) {
        NativeIOHook::refresh();
    }
#endif
    if (!callback || !orig_dl_iterate_phdr) return 0;
    DlFilterCtx ctx{callback, data};
    return orig_dl_iterate_phdr(filteredDlCallback, &ctx);
}

static void sanitizeVirtualCStringInPlace(char *buf) {
    if (!buf) return;
    size_t len = strlen(buf);
    ssize_t newLen = sanitizeReadlinkBuf(buf, (ssize_t) len, len + 1);
    if (newLen >= 0 && (size_t) newLen <= len) {
        buf[newLen] = '\0';
    }
}

static char *new_realpath(const char *path, char *resolved_path) {
    recordIoTrace("realpath", path, __builtin_return_address(0));
    char *res;
    if (shouldRedirect(path)) {
        std::string r = redirectProcCmdlineIfNeeded(path);
        res = orig_realpath(r.c_str(), resolved_path);
    } else {
        res = orig_realpath(path, resolved_path);
    }
    if (res) {
        sanitizeVirtualCStringInPlace(res);
    }
    return res;
}

static char *new_getcwd(char *buf, size_t size) {
    recordIoTrace("getcwd", "", __builtin_return_address(0));
    char *res = orig_getcwd(buf, size);
    if (res) {
        sanitizeVirtualCStringInPlace(res);
    }
    return res;
}

static int new___system_property_get(const char *name, char *value) {
    recordIoTrace("__system_property_get", name, __builtin_return_address(0));
    return orig___system_property_get(name, value);
}

static void *new_dlopen(const char *filename, int flag) {
    recordIoTrace("dlopen", filename, __builtin_return_address(0));
    void *res = orig_dlopen(filename, flag);
    if (res) {
        NativeIOHook::refresh();
    }
    return res;
}

static void *new_android_dlopen_ext(const char *filename, int flag, const void *extinfo) {
    recordIoTrace("android_dlopen_ext", filename, __builtin_return_address(0));
    void *res = orig_android_dlopen_ext(filename, flag, extinfo);
    if (res) {
        NativeIOHook::refresh();
    }
    return res;
}

static long new_syscall(long number, long a0, long a1, long a2, long a3, long a4, long a5) {
    void *retAddr = __builtin_return_address(0);
#ifdef __NR_openat
    if (number == __NR_openat) {
        const char *p = (const char *) a1;
        recordIoTrace("syscall(openat)", p, retAddr);
        if (shouldRedirect(p)) {
            int flags = (int) a2;
            int mfd = maybeOpenFilteredProc(p, flags);
            if (mfd >= 0) return (long) mfd;
            std::string r = redirectProcCmdlineIfNeeded(p);
            if (needsModeArg(flags)) {
                return (long) orig_openat((int) a0, r.c_str(), flags, (mode_t) a3);
            }
            return (long) orig_openat((int) a0, r.c_str(), flags);
        }
        return orig_syscall(number, a0, a1, a2, a3, a4, a5);
    }
#endif
#ifdef __NR_faccessat
    if (number == __NR_faccessat) {
        const char *p = (const char *) a1;
        recordIoTrace("syscall(faccessat)", p, retAddr);
        if (shouldRedirect(p)) {
            std::string r = redirectProcCmdlineIfNeeded(p);
            return (long) orig_faccessat((int) a0, r.c_str(), (int) a2, (int) a3);
        }
        return orig_syscall(number, a0, a1, a2, a3, a4, a5);
    }
#endif
#ifdef __NR_newfstatat
    if (number == __NR_newfstatat) {
        const char *p = (const char *) a1;
        recordIoTrace("syscall(fstatat)", p, retAddr);
        if (shouldRedirect(p)) {
            std::string r = redirectProcCmdlineIfNeeded(p);
            return (long) orig_fstatat((int) a0, r.c_str(), (struct stat *) a2, (int) a3);
        }
        return orig_syscall(number, a0, a1, a2, a3, a4, a5);
    }
#endif
#ifdef __NR_readlinkat
    if (number == __NR_readlinkat) {
        const char *p = (const char *) a1;
        char *buf = (char *) a2;
        size_t bufsiz = (size_t) a3;
        recordIoTrace("syscall(readlinkat)", p, retAddr);
        ssize_t res;
        if (shouldRedirect(p)) {
            std::string r = redirectProcCmdlineIfNeeded(p);
            res = orig_readlinkat((int) a0, r.c_str(), buf, bufsiz);
        } else {
            res = orig_readlinkat((int) a0, p, buf, bufsiz);
        }
        res = sanitizeReadlinkBuf(buf, res, bufsiz);
        if (res > 0 && isHiddenReadlinkTarget(buf, res)) {
            errno = ENOENT;
            return -1;
        }
        return (long) res;
    }
#endif
    uintptr_t aStart = g_anogs_start.load(std::memory_order_relaxed);
    uintptr_t aEnd = g_anogs_end.load(std::memory_order_relaxed);
    if (aStart && (uintptr_t) retAddr >= aStart && (uintptr_t) retAddr < aEnd) {
        char nrBuf[32];
        snprintf(nrBuf, sizeof(nrBuf), "nr=%ld", number);
        recordIoTrace("syscall", nrBuf, retAddr);
    }
    return orig_syscall(number, a0, a1, a2, a3, a4, a5);
}

struct HookEntry {
    const char *name;
    void *replacement;
};

static const HookEntry g_hook_entries[] = {
    {"open", (void *) new_open},
    {"open64", (void *) new_open},
    {"__open_2", (void *) new_open_2},
    {"openat", (void *) new_openat},
    {"openat64", (void *) new_openat},
    {"__openat_2", (void *) new_openat_2},
    {"access", (void *) new_access},
    {"faccessat", (void *) new_faccessat},
    {"mkdir", (void *) new_mkdir},
    {"mkdirat", (void *) new_mkdirat},
    {"stat", (void *) new_stat},
    {"stat64", (void *) new_stat},
    {"statfs", (void *) new_statfs},
    {"statfs64", (void *) new_statfs64},
    {"statvfs", (void *) new_statvfs},
    {"statvfs64", (void *) new_statvfs64},
    {"lstat", (void *) new_lstat},
    {"lstat64", (void *) new_lstat},
    {"fstatat", (void *) new_fstatat},
    {"fstatat64", (void *) new_fstatat},
    {"rename", (void *) new_rename},
    {"renameat", (void *) new_renameat},
    {"unlink", (void *) new_unlink},
    {"unlinkat", (void *) new_unlinkat},
    {"remove", (void *) new_remove},
    {"rmdir", (void *) new_rmdir},
    {"chmod", (void *) new_chmod},
    {"opendir", (void *) new_opendir},
    {"fopen", (void *) new_fopen},
    {"fopen64", (void *) new_fopen},
    {"readlink", (void *) new_readlink},
    {"readlinkat", (void *) new_readlinkat},
    {"dl_iterate_phdr", (void *) new_dl_iterate_phdr},
    {"realpath", (void *) new_realpath},
    {"getcwd", (void *) new_getcwd},
    {"__system_property_get", (void *) new___system_property_get},
    {"syscall", (void *) new_syscall},
};

static bool shouldSkipLibrary(const char *name) {
    if (!name || name[0] == '\0') return true;
    if (strstr(name, "libRIYAZcore.so")) return true;
    if (strstr(name, "libtersafe.so")) return true;
    if (strstr(name, "libanort.so")) return true;
    if (strstr(name, "libhdmpve")) return true;
    if (strstr(name, "libTBlueData.so")) return true;
    if (strstr(name, "[vdso]")) return true;
    if (strstr(name, "com.google.android.webview")) return true;
    if (strstr(name, "libwebviewchromium.so")) return true;
    if (strstr(name, "com.premiumcloner")) return true;
    if (strstr(name, "com.google-")) return true;
    if (strstr(name, "/com.google/")) return true;
    if (strstr(name, "/linker64") || strcmp(name, "linker64") == 0) return true;
    // Allow-list SQLite and Java NIO/Posix runtime libs so SQLiteConnection and
    // java.nio.file.Files (used by Play Store & GMS) get sandbox IO redirection.
    if (strstr(name, "/libsqlite.so")
            || strstr(name, "/libopenjdk.so")
            || strstr(name, "/libjavacore.so")
            || strstr(name, "/libandroid_runtime.so")) {
        return false;
    }
    if (strncmp(name, "/system/", 8) == 0) return true;
    if (strncmp(name, "/apex/", 6) == 0) return true;
    if (strncmp(name, "/vendor/", 8) == 0) return true;
    if (strncmp(name, "/product/", 9) == 0) return true;
    if (strncmp(name, "/system_ext/", 12) == 0) return true;
    if (strncmp(name, "/odm/", 5) == 0) return true;
    return false;
}

static inline uintptr_t resolveDynPtr(uintptr_t base, uintptr_t val) {
    return (val < base) ? (base + val) : val;
}

static void patchGotSlot(void **slot,
                         void *replacement,
                         uintptr_t relroStart,
                         uintptr_t relroEnd,
                         uintptr_t pageSize) {
    if (!slot || !replacement) return;
    if (*slot == replacement) return;

    uintptr_t addr = (uintptr_t) slot;
    uintptr_t pageStart = addr & ~(pageSize - 1);
    if (mprotect((void *) pageStart, pageSize, PROT_READ | PROT_WRITE) != 0) {
        return;
    }
    *slot = replacement;
    __builtin___clear_cache((char *) slot, (char *) (slot + 1));

    if (relroStart && relroEnd && addr >= relroStart && addr < relroEnd) {
        uintptr_t rStart = relroStart & ~(pageSize - 1);
        uintptr_t rEnd = (relroEnd + pageSize - 1) & ~(pageSize - 1);
        if (pageStart >= rStart && pageStart + pageSize <= rEnd) {
            mprotect((void *) pageStart, pageSize, PROT_READ);
        }
    }
}

static void *findReplacement(const char *symName) {
    if (!symName) return nullptr;
    for (const auto &entry : g_hook_entries) {
        if (strcmp(symName, entry.name) == 0) {
            if ((strcmp(symName, "open") == 0 || strcmp(symName, "open64") == 0) && !orig_open) return nullptr;
            if (strcmp(symName, "__open_2") == 0 && !orig_open_2) return nullptr;
            if ((strcmp(symName, "openat") == 0 || strcmp(symName, "openat64") == 0) && !orig_openat) return nullptr;
            if (strcmp(symName, "__openat_2") == 0 && !orig_openat_2) return nullptr;
            if (strcmp(symName, "access") == 0 && !orig_access) return nullptr;
            if (strcmp(symName, "faccessat") == 0 && !orig_faccessat) return nullptr;
            if (strcmp(symName, "mkdir") == 0 && !orig_mkdir) return nullptr;
            if (strcmp(symName, "mkdirat") == 0 && !orig_mkdirat) return nullptr;
            if ((strcmp(symName, "stat") == 0 || strcmp(symName, "stat64") == 0) && !orig_stat) return nullptr;
            if (strcmp(symName, "statfs") == 0 && !orig_statfs) return nullptr;
            if (strcmp(symName, "statfs64") == 0 && !orig_statfs64) return nullptr;
            if (strcmp(symName, "statvfs") == 0 && !orig_statvfs) return nullptr;
            if (strcmp(symName, "statvfs64") == 0 && !orig_statvfs64) return nullptr;
            if ((strcmp(symName, "lstat") == 0 || strcmp(symName, "lstat64") == 0) && !orig_lstat) return nullptr;
            if ((strcmp(symName, "fstatat") == 0 || strcmp(symName, "fstatat64") == 0) && !orig_fstatat) return nullptr;
            if (strcmp(symName, "rename") == 0 && !orig_rename) return nullptr;
            if (strcmp(symName, "renameat") == 0 && !orig_renameat) return nullptr;
            if (strcmp(symName, "unlink") == 0 && !orig_unlink) return nullptr;
            if (strcmp(symName, "unlinkat") == 0 && !orig_unlinkat) return nullptr;
            if (strcmp(symName, "remove") == 0 && !orig_remove) return nullptr;
            if (strcmp(symName, "rmdir") == 0 && !orig_rmdir) return nullptr;
            if (strcmp(symName, "chmod") == 0 && !orig_chmod) return nullptr;
            if (strcmp(symName, "opendir") == 0 && !orig_opendir) return nullptr;
            if ((strcmp(symName, "fopen") == 0 || strcmp(symName, "fopen64") == 0) && !orig_fopen) return nullptr;
            if (strcmp(symName, "readlink") == 0 && !orig_readlink) return nullptr;
            if (strcmp(symName, "readlinkat") == 0 && !orig_readlinkat) return nullptr;
            if (strcmp(symName, "dl_iterate_phdr") == 0 && !orig_dl_iterate_phdr) return nullptr;
            if (strcmp(symName, "realpath") == 0 && !orig_realpath) return nullptr;
            if (strcmp(symName, "getcwd") == 0 && !orig_getcwd) return nullptr;
            if (strcmp(symName, "__system_property_get") == 0 && !orig___system_property_get) return nullptr;
            if (strcmp(symName, "dlopen") == 0 && !orig_dlopen) return nullptr;
            if (strcmp(symName, "android_dlopen_ext") == 0 && !orig_android_dlopen_ext) return nullptr;
            if (strcmp(symName, "syscall") == 0 && !orig_syscall) return nullptr;
            return entry.replacement;
        }
    }
    return nullptr;
}

static bool isAnogsReadSpoofHook(const char *symName) {
    return strcmp(symName, "open") == 0
        || strcmp(symName, "open64") == 0
        || strcmp(symName, "__open_2") == 0
        || strcmp(symName, "openat") == 0
        || strcmp(symName, "openat64") == 0
        || strcmp(symName, "__openat_2") == 0
        || strcmp(symName, "access") == 0
        || strcmp(symName, "faccessat") == 0
        || strcmp(symName, "stat") == 0
        || strcmp(symName, "stat64") == 0
        || strcmp(symName, "lstat") == 0
        || strcmp(symName, "lstat64") == 0
        || strcmp(symName, "fstatat") == 0
        || strcmp(symName, "fstatat64") == 0
        || strcmp(symName, "opendir") == 0
        || strcmp(symName, "fopen") == 0
        || strcmp(symName, "fopen64") == 0
        || strcmp(symName, "readlink") == 0
        || strcmp(symName, "readlinkat") == 0
        || strcmp(symName, "dl_iterate_phdr") == 0
        || strcmp(symName, "realpath") == 0
        || strcmp(symName, "getcwd") == 0
        || strcmp(symName, "__system_property_get") == 0;
}

static bool isUe4IoOnlySkip(const char *symName) {
    return strcmp(symName, "dl_iterate_phdr") == 0
        || strcmp(symName, "syscall") == 0
        || strcmp(symName, "__system_property_get") == 0;
}

static void patchRelaTable(uintptr_t base,
                           const ElfW(Rela) *relaTable,
                           size_t tableBytes,
                           const ElfW(Sym) *symtab,
                           const char *strtab,
                           uintptr_t relroStart,
                           uintptr_t relroEnd,
                           uintptr_t pageSize,
                           bool isAnogs,
                           bool isUe4,
                           int &patchedCount) {
    if (!relaTable || tableBytes == 0 || !symtab || !strtab) return;
    size_t count = tableBytes / sizeof(ElfW(Rela));
    for (size_t i = 0; i < count; ++i) {
        const ElfW(Rela) &rela = relaTable[i];
        uint32_t type = ELF64_R_TYPE(rela.r_info);
        if (type != R_AARCH64_JUMP_SLOT && type != R_AARCH64_GLOB_DAT) {
            continue;
        }
        uint32_t symIdx = ELF64_R_SYM(rela.r_info);
        const char *symName = strtab + symtab[symIdx].st_name;
        void *replacement = nullptr;
        if (isAnogs) {
            if (strcmp(symName, "sleep") == 0 && g_orig_sleep_ptr) {
                replacement = (void *) new_anogs_sleep;
            } else if (strcmp(symName, "free") == 0 && orig_free) {
                replacement = (void *) new_anogs_free;
            } else if (isAnogsReadSpoofHook(symName)) {
                replacement = findReplacement(symName);
            }
        } else if (isUe4 && isUe4IoOnlySkip(symName)) {
            continue;
        } else {
            replacement = findReplacement(symName);
        }
        if (!replacement) continue;

        void **gotSlot = (void **) (base + rela.r_offset);
        patchGotSlot(gotSlot, replacement, relroStart, relroEnd, pageSize);
        ++patchedCount;
    }
}

static int dlIterateCallback(struct dl_phdr_info *info, size_t size, void *data) {
    (void) size;
    (void) data;
#ifdef __aarch64__
    if (!info || info->dlpi_addr == 0) return 0;
    bool isAnogs = (info->dlpi_name && strstr(info->dlpi_name, "libanogs.so") != nullptr);
    if (isAnogs) {
        uintptr_t minAddr = UINTPTR_MAX;
        uintptr_t maxAddr = 0;
        for (ElfW(Half) i = 0; i < info->dlpi_phnum; ++i) {
            const ElfW(Phdr) &ph = info->dlpi_phdr[i];
            if (ph.p_type == PT_LOAD) {
                uintptr_t s = (uintptr_t) info->dlpi_addr + ph.p_vaddr;
                uintptr_t e = s + ph.p_memsz;
                if (s < minAddr) minAddr = s;
                if (e > maxAddr) maxAddr = e;
            }
        }
        if (minAddr < maxAddr) {
            g_anogs_start.store(minAddr, std::memory_order_relaxed);
            g_anogs_end.store(maxAddr, std::memory_order_relaxed);
            g_anogs_kill_sleep_ret = (uintptr_t) info->dlpi_addr + 0x47e6f4;
            g_anogs_kill_epilogue = (uintptr_t) info->dlpi_addr + 0x47e6d8;
            g_anogs_bad_free_ret.store((uintptr_t) info->dlpi_addr + 0x4805f0, std::memory_order_relaxed);
        }
    }
    if (shouldSkipLibrary(info->dlpi_name)) return 0;
    if (g_patched_bases.count((uintptr_t) info->dlpi_addr)) return 0;

    uintptr_t base = (uintptr_t) info->dlpi_addr;
    const ElfW(Dyn) *dyn = nullptr;
    uintptr_t relroStart = 0;
    uintptr_t relroEnd = 0;
    for (ElfW(Half) i = 0; i < info->dlpi_phnum; ++i) {
        const ElfW(Phdr) &ph = info->dlpi_phdr[i];
        if (ph.p_type == PT_DYNAMIC) {
            dyn = (const ElfW(Dyn) *) (base + ph.p_vaddr);
        } else if (ph.p_type == PT_GNU_RELRO) {
            relroStart = base + ph.p_vaddr;
            relroEnd = relroStart + ph.p_memsz;
        }
    }
    if (!dyn) {
        g_patched_bases.insert(base);
        return 0;
    }

    const char *strtab = nullptr;
    const ElfW(Sym) *symtab = nullptr;
    const ElfW(Rela) *jmprel = nullptr;
    size_t jmprelSz = 0;
    ElfW(Sxword) pltrelType = 0;
    const ElfW(Rela) *rela = nullptr;
    size_t relaSz = 0;

    for (const ElfW(Dyn) *d = dyn; d->d_tag != DT_NULL; ++d) {
        switch (d->d_tag) {
            case DT_STRTAB:
                strtab = (const char *) resolveDynPtr(base, d->d_un.d_ptr);
                break;
            case DT_SYMTAB:
                symtab = (const ElfW(Sym) *) resolveDynPtr(base, d->d_un.d_ptr);
                break;
            case DT_JMPREL:
                jmprel = (const ElfW(Rela) *) resolveDynPtr(base, d->d_un.d_ptr);
                break;
            case DT_PLTRELSZ:
                jmprelSz = (size_t) d->d_un.d_val;
                break;
            case DT_PLTREL:
                pltrelType = (ElfW(Sxword)) d->d_un.d_val;
                break;
            case DT_RELA:
                rela = (const ElfW(Rela) *) resolveDynPtr(base, d->d_un.d_ptr);
                break;
            case DT_RELASZ:
                relaSz = (size_t) d->d_un.d_val;
                break;
            default:
                break;
        }
    }

    g_patched_bases.insert(base);

    if (!strtab || !symtab) return 0;

    uintptr_t pageSize = (uintptr_t) sysconf(_SC_PAGESIZE);
    if (pageSize == 0) pageSize = 4096;

    bool isUe4 = (info->dlpi_name && strstr(info->dlpi_name, "libUE4.so") != nullptr);
    int patchedCount = 0;
    if (jmprel && jmprelSz > 0 && pltrelType == DT_RELA) {
        patchRelaTable(base, jmprel, jmprelSz, symtab, strtab, relroStart, relroEnd, pageSize, isAnogs, isUe4, patchedCount);
    }
    if (rela && relaSz > 0) {
        patchRelaTable(base, rela, relaSz, symtab, strtab, relroStart, relroEnd, pageSize, isAnogs, isUe4, patchedCount);
    }
    if (patchedCount > 0) {
        ALOGD("NativeIOHook: GOT-patched %d slots in %s", patchedCount, info->dlpi_name);
    }
#endif
    return 0;
}

template <typename Fn>
static void resolveSym(void *handle, const char *name, Fn &out) {
    if (!handle || out != nullptr) return;
    void *sym = xdl_sym(handle, name, nullptr);
    if (sym) {
        out = reinterpret_cast<Fn>(sym);
    }
}

void NativeIOHook::init() {
#ifdef __aarch64__
    {
        std::lock_guard<std::mutex> lock(g_hook_mutex);
        if (g_native_io_initialized) return;
        g_native_io_initialized = true;

        void *libc = xdl_open("libc.so", XDL_DEFAULT);
        if (!libc) {
            ALOGE("NativeIOHook: failed to open libc.so");
            return;
        }

        resolveSym(libc, "open", orig_open);
        resolveSym(libc, "__open_2", orig_open_2);
        resolveSym(libc, "openat", orig_openat);
        resolveSym(libc, "__openat_2", orig_openat_2);
        resolveSym(libc, "access", orig_access);
        resolveSym(libc, "faccessat", orig_faccessat);
        resolveSym(libc, "mkdir", orig_mkdir);
        resolveSym(libc, "mkdirat", orig_mkdirat);
        resolveSym(libc, "stat", orig_stat);
        resolveSym(libc, "statfs", orig_statfs);
        resolveSym(libc, "statfs64", orig_statfs64);
        resolveSym(libc, "statvfs", orig_statvfs);
        resolveSym(libc, "statvfs64", orig_statvfs64);
        resolveSym(libc, "lstat", orig_lstat);
        resolveSym(libc, "fstatat", orig_fstatat);
        resolveSym(libc, "rename", orig_rename);
        resolveSym(libc, "renameat", orig_renameat);
        resolveSym(libc, "unlink", orig_unlink);
        resolveSym(libc, "unlinkat", orig_unlinkat);
        resolveSym(libc, "remove", orig_remove);
        resolveSym(libc, "rmdir", orig_rmdir);
        resolveSym(libc, "chmod", orig_chmod);
        resolveSym(libc, "opendir", orig_opendir);
        resolveSym(libc, "fopen", orig_fopen);
        resolveSym(libc, "readlink", orig_readlink);
        resolveSym(libc, "readlinkat", orig_readlinkat);
        resolveSym(libc, "realpath", orig_realpath);
        resolveSym(libc, "getcwd", orig_getcwd);
        resolveSym(libc, "__system_property_get", orig___system_property_get);
        resolveSym(libc, "syscall", orig_syscall);
        resolveSym(libc, "free", orig_free);
        g_orig_sleep_ptr = xdl_sym(libc, "sleep", nullptr);
        xdl_close(libc);

        void *libdl = xdl_open("libdl.so", XDL_DEFAULT);
        if (libdl) {
            resolveSym(libdl, "dl_iterate_phdr", orig_dl_iterate_phdr);
            resolveSym(libdl, "dlopen", orig_dlopen);
            resolveSym(libdl, "android_dlopen_ext", orig_android_dlopen_ext);
            xdl_close(libdl);
        }
        if (!orig_dl_iterate_phdr) {
            orig_dl_iterate_phdr = (int (*)(int (*)(struct dl_phdr_info *, size_t, void *), void *)) dlsym(RTLD_DEFAULT, "dl_iterate_phdr");
        }
    }

    ALOGD("NativeIOHook initialized (libc/libdl inline mode, zero GOT patches)");
#endif
    enableLibcInline();
    refresh();
}

#ifdef __aarch64__
static int findAnogsCallback(struct dl_phdr_info *info, size_t, void *) {
    if (!info || !info->dlpi_name) return 0;
    if (!strstr(info->dlpi_name, "libanogs.so")) return 0;
    uintptr_t minAddr = UINTPTR_MAX;
    uintptr_t maxAddr = 0;
    for (ElfW(Half) i = 0; i < info->dlpi_phnum; ++i) {
        const ElfW(Phdr) &ph = info->dlpi_phdr[i];
        if (ph.p_type == PT_LOAD) {
            uintptr_t s = (uintptr_t) info->dlpi_addr + ph.p_vaddr;
            uintptr_t e = s + ph.p_memsz;
            if (s < minAddr) minAddr = s;
            if (e > maxAddr) maxAddr = e;
        }
    }
    if (minAddr < maxAddr) {
        g_anogs_start.store(minAddr, std::memory_order_relaxed);
        g_anogs_end.store(maxAddr, std::memory_order_relaxed);
        g_anogs_kill_sleep_ret = (uintptr_t) info->dlpi_addr + 0x47e6f4;
        g_anogs_kill_epilogue = (uintptr_t) info->dlpi_addr + 0x47e6d8;
        g_anogs_bad_free_ret.store((uintptr_t) info->dlpi_addr + 0x4805f0, std::memory_order_relaxed);
    }
    return 1;
}
#endif

void NativeIOHook::refresh() {
#ifdef __aarch64__
    if (g_anogs_kill_sleep_ret != 0 || !orig_dl_iterate_phdr) return;
    orig_dl_iterate_phdr(findAnogsCallback, nullptr);
#endif
}

#ifdef __aarch64__
static std::unordered_map<void *, void *> g_inline_trampolines;
#endif

template <typename Fn>
static void inlineHookLibcSym(void *libc, const char *name, Fn replacement, Fn &origOut) {
#ifdef __aarch64__
    size_t sym_size = 0;
    void *sym = xdl_sym(libc, name, &sym_size);
    if (!sym) return;

    auto it = g_inline_trampolines.find(sym);
    if (it != g_inline_trampolines.end()) {
        if (it->second) {
            origOut = reinterpret_cast<Fn>(it->second);
        }
        return;
    }

    size_t needed = ((reinterpret_cast<uint64_t>(sym) + 8u) & 7u) != 0u ? 20u : 16u;
    if (sym_size > 0 && sym_size < needed) {
        ALOGD("NativeIOHook: skipping short symbol %s (size=%zu < %zu)", name, sym_size, needed);
        return;
    }

    void *orig = nullptr;
    A64HookFunction(sym, (void *) replacement, &orig);
    if (orig) {
        g_inline_trampolines[sym] = orig;
        origOut = reinterpret_cast<Fn>(orig);
    }
#else
    (void) libc;
    (void) name;
    (void) replacement;
    (void) origOut;
#endif
}

void NativeIOHook::enableLibcInline() {
#ifdef __aarch64__
    static bool g_libc_inline_done = false;
    std::lock_guard<std::mutex> lock(g_hook_mutex);
    if (g_libc_inline_done) return;
    g_libc_inline_done = true;

    void *libc = xdl_open("libc.so", XDL_DEFAULT);
    if (!libc) {
        ALOGE("NativeIOHook: enableLibcInline failed to open libc.so");
        return;
    }

    inlineHookLibcSym(libc, "openat", new_openat, orig_openat);
    inlineHookLibcSym(libc, "__openat_2", new_openat_2, orig_openat_2);
    inlineHookLibcSym(libc, "faccessat", new_faccessat, orig_faccessat);
    inlineHookLibcSym(libc, "mkdirat", new_mkdirat, orig_mkdirat);
    inlineHookLibcSym(libc, "fstatat", new_fstatat, orig_fstatat);
    inlineHookLibcSym(libc, "unlinkat", new_unlinkat, orig_unlinkat);
    inlineHookLibcSym(libc, "readlinkat", new_readlinkat, orig_readlinkat);
    inlineHookLibcSym(libc, "opendir", new_opendir, orig_opendir);
    inlineHookLibcSym(libc, "fopen", new_fopen, orig_fopen);
    inlineHookLibcSym(libc, "chmod", new_chmod, orig_chmod);
    inlineHookLibcSym(libc, "open", new_open, orig_open);
    inlineHookLibcSym(libc, "access", new_access, orig_access);
    inlineHookLibcSym(libc, "mkdir", new_mkdir, orig_mkdir);
    inlineHookLibcSym(libc, "stat", new_stat, orig_stat);
    inlineHookLibcSym(libc, "statfs", new_statfs, orig_statfs);
    inlineHookLibcSym(libc, "statfs64", new_statfs64, orig_statfs64);
    inlineHookLibcSym(libc, "statvfs", new_statvfs, orig_statvfs);
    inlineHookLibcSym(libc, "statvfs64", new_statvfs64, orig_statvfs64);
    inlineHookLibcSym(libc, "lstat", new_lstat, orig_lstat);
    inlineHookLibcSym(libc, "rename", new_rename, orig_rename);
    inlineHookLibcSym(libc, "unlink", new_unlink, orig_unlink);
    inlineHookLibcSym(libc, "remove", new_remove, orig_remove);
    inlineHookLibcSym(libc, "rmdir", new_rmdir, orig_rmdir);
    inlineHookLibcSym(libc, "readlink", new_readlink, orig_readlink);
    inlineHookLibcSym(libc, "realpath", new_realpath, orig_realpath);
    inlineHookLibcSym(libc, "getcwd", new_getcwd, orig_getcwd);
    inlineHookLibcSym(libc, "__system_property_get", new___system_property_get, orig___system_property_get);

    unsigned int (*orig_sleep_fn)(unsigned int) = nullptr;
    inlineHookLibcSym(libc, "sleep", (unsigned int (*)(unsigned int)) new_anogs_sleep, orig_sleep_fn);
    if (orig_sleep_fn) {
        g_orig_sleep_ptr = (void *) orig_sleep_fn;
    }
    inlineHookLibcSym(libc, "free", new_anogs_free, orig_free);

    xdl_close(libc);

    void *libdl = xdl_open("libdl.so", XDL_DEFAULT);
    if (libdl) {
        inlineHookLibcSym(libdl, "dl_iterate_phdr", new_dl_iterate_phdr, orig_dl_iterate_phdr);
        xdl_close(libdl);
    }
    ALOGD("NativeIOHook: libc inline hooks enabled for Google/GMS process");
#endif
}
