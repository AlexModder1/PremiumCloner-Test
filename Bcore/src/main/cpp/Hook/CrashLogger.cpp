#include "CrashLogger.h"
#include "NativeIOHook.h"
#include "Log.h"

#include <link.h>
#include <elf.h>
#include <dlfcn.h>
#include <unwind.h>
#include <signal.h>
#include <ucontext.h>
#include <pthread.h>
#include <fcntl.h>
#include <sys/mman.h>
#include <unistd.h>
#include <sys/syscall.h>
#include <sys/system_properties.h>
#include <time.h>
#include <string.h>
#include <stdint.h>
#include <stdio.h>
#include <chrono>
#include <mutex>
#include <thread>

#if defined(__aarch64__)
#define ElfW_Ehdr Elf64_Ehdr
#define ElfW_Phdr Elf64_Phdr
#define ElfW_Dyn  Elf64_Dyn
#define ElfW_Sym  Elf64_Sym
#define ElfW_Rela Elf64_Rela
#define ELFW_R_SYM(x) ELF64_R_SYM(x)
#define ELFW_R_TYPE(x) ELF64_R_TYPE(x)
#define R_JUMP_SLOT_TYPE R_AARCH64_JUMP_SLOT
#define R_GLOB_DAT_TYPE  R_AARCH64_GLOB_DAT
#elif defined(__arm__)
#define ElfW_Ehdr Elf32_Ehdr
#define ElfW_Phdr Elf32_Phdr
#define ElfW_Dyn  Elf32_Dyn
#define ElfW_Sym  Elf32_Sym
#define ElfW_Rela Elf32_Rel
#define ELFW_R_SYM(x) ELF32_R_SYM(x)
#define ELFW_R_TYPE(x) ELF32_R_TYPE(x)
#define R_JUMP_SLOT_TYPE R_ARM_JUMP_SLOT
#define R_GLOB_DAT_TYPE  R_ARM_GLOB_DAT
#endif

static struct sigaction sOldSigBus{};
static struct sigaction sOldSigSegv{};
static struct sigaction sOldSigAbrt{};
static struct sigaction sOldSigIll{};
static volatile sig_atomic_t sInCrashHandler = 0;

// Pre-built device description, cached at init() so the crash handler only has
// to memcpy a static string (no allocations / property lookups in the handler).
static char sDeviceInfoLine[384] = {0};
static char sBuildInfoLine[512] = {0};

static void read_prop(const char *key, char *out, size_t out_sz) {
    out[0] = '\0';
    __system_property_get(key, out);
    if (out[0] == '\0') {
        snprintf(out, out_sz, "?");
    }
}

static void build_device_info() {
    char manufacturer[96];
    char model[96];
    char device[96];
    char release[64];
    char sdk[16];
    char fingerprint[256];
    char hardware[96];

    read_prop("ro.product.manufacturer", manufacturer, sizeof(manufacturer));
    read_prop("ro.product.model", model, sizeof(model));
    read_prop("ro.product.device", device, sizeof(device));
    read_prop("ro.build.version.release", release, sizeof(release));
    read_prop("ro.build.version.sdk", sdk, sizeof(sdk));
    read_prop("ro.build.fingerprint", fingerprint, sizeof(fingerprint));
    read_prop("ro.hardware", hardware, sizeof(hardware));

#if defined(__aarch64__)
    const char *abi = "arm64-v8a";
#elif defined(__arm__)
    const char *abi = "armeabi-v7a";
#elif defined(__x86_64__)
    const char *abi = "x86_64";
#elif defined(__i386__)
    const char *abi = "x86";
#else
    const char *abi = "?";
#endif

    snprintf(sDeviceInfoLine, sizeof(sDeviceInfoLine),
             "  DEVICE: %s %s (%s) | ANDROID: %s (API %s) | ABI: %s",
             manufacturer, model, device, release, sdk, abi);
    snprintf(sBuildInfoLine, sizeof(sBuildInfoLine),
             "  BUILD: %s | HW: %s", fingerprint, hardware);
}

static int (*orig_sigaction)(int sig, const struct sigaction *act, struct sigaction *oldact) = nullptr;
static void *(*orig_dlopen)(const char *filename, int flags) = nullptr;
static void *(*orig_android_dlopen_ext)(const char *filename, int flags, const void *extinfo) = nullptr;
typedef const char *(*GetAbortMessageFn_t)(void);
static GetAbortMessageFn_t sGetAbortMessage = nullptr;
static void (*orig_android_set_abort_message)(const char *msg) = nullptr;
static char sAbortMsg[1024] = {0};

struct ALogMessageShim {
    size_t struct_size;
    int32_t buffer_id;
    int32_t priority;
    const char *tag;
    const char *file;
    uint32_t line;
    const char *message;
};

static int (*orig_android_log_write)(int prio, const char *tag, const char *text) = nullptr;
static int (*orig_android_log_buf_write)(int bufID, int prio, const char *tag, const char *text) = nullptr;
static void (*orig_android_log_log_message)(ALogMessageShim *msg) = nullptr;

static void capture_fatal_log(int prio, const char *tag, const char *text) {
    if (!text) return;
    if (prio >= ANDROID_LOG_FATAL ||
        strstr(text, "JNI ERROR") != nullptr ||
        strstr(text, "Aborting") != nullptr ||
        strstr(text, "weak global") != nullptr ||
        strstr(text, "global reference") != nullptr) {
        snprintf(sAbortMsg, sizeof(sAbortMsg), "[%s] %.960s", tag ? tag : "?", text);
    }
}

static int hook_android_log_write(int prio, const char *tag, const char *text) {
    capture_fatal_log(prio, tag, text);
    return orig_android_log_write ? orig_android_log_write(prio, tag, text) : 0;
}

static int hook_android_log_buf_write(int bufID, int prio, const char *tag, const char *text) {
    capture_fatal_log(prio, tag, text);
    return orig_android_log_buf_write ? orig_android_log_buf_write(bufID, prio, tag, text) : 0;
}

static void hook_android_log_log_message(ALogMessageShim *msg) {
    if (msg && msg->message) {
        capture_fatal_log(msg->priority, msg->tag, msg->message);
    }
    if (orig_android_log_log_message) {
        orig_android_log_log_message(msg);
    }
}

static void hook_android_set_abort_message(const char *msg) {
    if (msg) {
        size_t len = strnlen(msg, sizeof(sAbortMsg) - 1);
        memcpy(sAbortMsg, msg, len);
        sAbortMsg[len] = '\0';
    }
    if (orig_android_set_abort_message) {
        orig_android_set_abort_message(msg);
    }
}

static std::mutex sPatchMutex;
static std::mutex sSigMutex;
static std::once_flag sInitOnce;

struct SigchainAction {
    bool (*sc_sigaction)(int, siginfo_t *, void *);
    sigset_t sc_mask;
    uint64_t sc_flags;
};
typedef void (*AddSpecialSignalHandlerFn_t)(int signal, SigchainAction *sa);
static constexpr uint64_t kSigchainAllowNoReturn = 0x1ULL;

struct KernelSigaction {
    void *k_sa_handler;
    unsigned long k_sa_flags;
    void *k_sa_restorer;
    uint64_t k_sa_mask;
};
static void *sExpectedKernelHandler[4] = {nullptr, nullptr, nullptr, nullptr};

struct BacktraceState {
    uintptr_t frames[32];
    int count;
};

static _Unwind_Reason_Code unwind_cb(struct _Unwind_Context *context, void *arg) {
    auto *state = static_cast<BacktraceState *>(arg);
    uintptr_t pc = _Unwind_GetIP(context);
    if (pc && state->count < 32) {
        state->frames[state->count++] = pc;
    }
    return (state->count >= 32) ? _URC_END_OF_STACK : _URC_NO_REASON;
}

static int open_crash_log_fd() {
    int fd = open("/sdcard/Download/bcore_crash.txt", O_WRONLY | O_CREAT | O_APPEND, 0644);
    if (fd >= 0) return fd;

    fd = open("/sdcard/bcore_crash.txt", O_WRONLY | O_CREAT | O_APPEND, 0644);
    if (fd >= 0) return fd;

    char cmdline[256] = {0};
    int cfd = open("/proc/self/cmdline", O_RDONLY);
    if (cfd >= 0) {
        ssize_t n = read(cfd, cmdline, sizeof(cmdline) - 1);
        close(cfd);
        if (n > 0) {
            cmdline[n] = '\0';
            char *colon = strchr(cmdline, ':');
            if (colon) *colon = '\0';
            char path[384];
            snprintf(path, sizeof(path), "/sdcard/Android/data/%s/files/bcore_crash.txt", cmdline);
            fd = open(path, O_WRONLY | O_CREAT | O_APPEND, 0644);
            if (fd >= 0) return fd;

            snprintf(path, sizeof(path), "/data/user/0/%s/files/bcore_crash.txt", cmdline);
            fd = open(path, O_WRONLY | O_CREAT | O_APPEND, 0644);
        }
    }
    return fd;
}

static void log_crash_line(int fd, const char *line) {
    __android_log_print(ANDROID_LOG_ERROR, "NativeCrash", "%s", line);
    if (fd >= 0) {
        write(fd, line, strlen(line));
        write(fd, "\n", 1);
    }
}

static void read_thread_comm(int tid, char *out, size_t out_sz) {
    out[0] = '\0';
    char path[96];
    snprintf(path, sizeof(path), "/proc/self/task/%d/comm", tid);
    int cfd = open(path, O_RDONLY);
    if (cfd >= 0) {
        ssize_t n = read(cfd, out, out_sz - 1);
        close(cfd);
        if (n > 0) {
            out[n] = '\0';
            for (ssize_t i = n - 1; i >= 0; --i) {
                if (out[i] == '\n' || out[i] == '\r') out[i] = '\0';
                else break;
            }
        }
    }
    if (out[0] == '\0') {
        snprintf(out, out_sz, "?");
    }
}

static bool is_interesting_stack_lib(const char *fname) {
    if (!fname) return false;
    if (strstr(fname, "libRIYAZcore.so") != nullptr) return false;
    if (strstr(fname, "libsigchain.so") != nullptr) return false;
    if (strstr(fname, "libart.so") != nullptr) return false;
    if (strstr(fname, "libanogs.so") != nullptr ||
        strstr(fname, "libUE4.so") != nullptr ||
        strstr(fname, "libanort.so") != nullptr ||
        strstr(fname, "libtersafe.so") != nullptr ||
        strstr(fname, "libhdmpve") != nullptr ||
        strstr(fname, "libTBlueData.so") != nullptr ||
        strstr(fname, "libCrashKit.so") != nullptr ||
        strstr(fname, "libsigner.so") != nullptr ||
        strstr(fname, "libHASAD.so") != nullptr ||
        strstr(fname, "libc.so") != nullptr ||
        strstr(fname, "/data/app/") != nullptr ||
        strstr(fname, "/data/user/") != nullptr ||
        strstr(fname, "/data/data/") != nullptr) {
        return true;
    }
    return false;
}

static void dump_crash_info(int sig, siginfo_t *info, void *ucontext) {
    int fd = open_crash_log_fd();
    char buf[512];
    int pid = getpid();
    int tid = gettid();
    char comm[64];
    read_thread_comm(tid, comm, sizeof(comm));

    uintptr_t pc = 0, lr = 0, sp = 0;
#if defined(__aarch64__)
    uintptr_t fp = 0;
    uint64_t pstate = 0;
    uint64_t regs[31] = {0};
    bool has_uc = false;
    if (ucontext) {
        auto *uc = static_cast<ucontext_t *>(ucontext);
        pc = (uintptr_t) uc->uc_mcontext.pc;
        lr = (uintptr_t) uc->uc_mcontext.regs[30];
        fp = (uintptr_t) uc->uc_mcontext.regs[29];
        sp = (uintptr_t) uc->uc_mcontext.sp;
        pstate = uc->uc_mcontext.pstate;
        for (int i = 0; i < 31; ++i) {
            regs[i] = uc->uc_mcontext.regs[i];
        }
        has_uc = true;
    }
#elif defined(__arm__)
    uintptr_t fp = 0;
    bool has_uc = false;
    if (ucontext) {
        auto *uc = static_cast<ucontext_t *>(ucontext);
        pc = (uintptr_t) uc->uc_mcontext.arm_pc;
        lr = (uintptr_t) uc->uc_mcontext.arm_lr;
        fp = (uintptr_t) uc->uc_mcontext.arm_fp;
        sp = (uintptr_t) uc->uc_mcontext.arm_sp;
        has_uc = true;
    }
#endif

    snprintf(buf, sizeof(buf),
             "=== NATIVE CRASH sig=%d code=%d addr=%p pid=%d tid=%d (%s) ===",
             sig, info ? info->si_code : 0, info ? info->si_addr : nullptr, pid, tid, comm);
    log_crash_line(fd, buf);

    // Device identification so every report is attributable to a phone model.
    if (sDeviceInfoLine[0] == '\0') {
        build_device_info();
    }
    log_crash_line(fd, sDeviceInfoLine);
    log_crash_line(fd, sBuildInfoLine);
    {
        char time_buf[64];
        time_t now = time(nullptr);
        struct tm tm_now;
        if (gmtime_r(&now, &tm_now) != nullptr &&
            strftime(time_buf, sizeof(time_buf), "  TIME: %Y-%m-%dT%H:%M:%SZ", &tm_now) > 0) {
            log_crash_line(fd, time_buf);
        }
    }
    {
        char proc[256] = {0};
        int cfd = open("/proc/self/cmdline", O_RDONLY);
        if (cfd >= 0) {
            ssize_t n = read(cfd, proc, sizeof(proc) - 1);
            close(cfd);
            if (n > 0) proc[n] = '\0';
        }
        snprintf(buf, sizeof(buf), "  PROCESS: %s", proc[0] ? proc : "unknown");
        log_crash_line(fd, buf);
    }
    if (sig == SIGABRT) {
        const char *amsg = sGetAbortMessage ? sGetAbortMessage() : nullptr;
        if ((!amsg || amsg[0] == '\0') && sAbortMsg[0] != '\0') {
            amsg = sAbortMsg;
        }
        if (amsg && amsg[0] != '\0') {
            char abuf[1088];
            snprintf(abuf, sizeof(abuf), "  ABORT_MSG: %.1023s", amsg);
            log_crash_line(fd, abuf);
        }
    }

    auto log_addr = [&](const char *tag, uintptr_t addr) {
        Dl_info dl{};
        if (addr >= 0x10000 && dladdr((void *) addr, &dl) && dl.dli_fname) {
            uintptr_t off = addr - (uintptr_t) dl.dli_fbase;
            snprintf(buf, sizeof(buf), "  %s: 0x%lx -> %s + 0x%lx (%s)",
                     tag, (unsigned long) addr, dl.dli_fname, (unsigned long) off,
                     dl.dli_sname ? dl.dli_sname : "?");
        } else {
            snprintf(buf, sizeof(buf), "  %s: 0x%lx -> <unknown>", tag, (unsigned long) addr);
        }
        log_crash_line(fd, buf);
    };

    log_addr("PC", pc);
    log_addr("LR", lr);
#if defined(__aarch64__)
    snprintf(buf, sizeof(buf), "  SP: 0x%lx  FP(x29): 0x%lx  PSTATE: 0x%llx",
             (unsigned long) sp, (unsigned long) fp, (unsigned long long) pstate);
#else
    snprintf(buf, sizeof(buf), "  SP: 0x%lx  FP: 0x%lx", (unsigned long) sp, (unsigned long) fp);
#endif
    log_crash_line(fd, buf);

#if defined(__aarch64__)
    if (has_uc) {
        log_crash_line(fd, "  --- Registers (x0..x29) ---");
        for (int i = 0; i < 30; i += 2) {
            snprintf(buf, sizeof(buf), "  x%02d: 0x%016llx   x%02d: 0x%016llx",
                     i, (unsigned long long) regs[i],
                     i + 1, (unsigned long long) regs[i + 1]);
            log_crash_line(fd, buf);
        }
        for (int i = 0; i < 30; ++i) {
            if (regs[i] >= 0x100000000ULL) {
                Dl_info rdl{};
                if (dladdr((void *) (uintptr_t) regs[i], &rdl) && rdl.dli_fname) {
                    uintptr_t off = (uintptr_t) regs[i] - (uintptr_t) rdl.dli_fbase;
                    snprintf(buf, sizeof(buf), "  REG_SYM x%02d: 0x%llx -> %s + 0x%lx (%s)",
                             i, (unsigned long long) regs[i], rdl.dli_fname,
                             (unsigned long) off, rdl.dli_sname ? rdl.dli_sname : "?");
                    log_crash_line(fd, buf);
                }
            }
        }
    }
#endif

    log_crash_line(fd, "  --- Unwind Backtrace ---");
    BacktraceState state{};
    _Unwind_Backtrace(unwind_cb, &state);
    for (int i = 0; i < state.count; ++i) {
        char tag[16];
        snprintf(tag, sizeof(tag), "#%02d", i);
        log_addr(tag, state.frames[i]);
    }

    // Determine real thread stack bounds via pthread_attr_getstack
    uintptr_t stack_lo = 0, stack_hi = 0;
    pthread_attr_t attr;
    if (pthread_getattr_np(pthread_self(), &attr) == 0) {
        void *sbase = nullptr;
        size_t ssize = 0;
        if (pthread_attr_getstack(&attr, &sbase, &ssize) == 0 && sbase && ssize > 0) {
            stack_lo = (uintptr_t) sbase;
            stack_hi = stack_lo + ssize;
        }
        pthread_attr_destroy(&attr);
    }

    if (stack_lo && stack_hi) {
        snprintf(buf, sizeof(buf), "  --- Thread Stack [0x%lx .. 0x%lx] (size=0x%lx) ---",
                 (unsigned long) stack_lo, (unsigned long) stack_hi,
                 (unsigned long) (stack_hi - stack_lo));
        log_crash_line(fd, buf);

#if defined(__aarch64__)
        // Walk FP (x29) chain safely inside verified stack bounds
        if (fp >= stack_lo && fp <= stack_hi - 16 && (fp & 7) == 0) {
            log_crash_line(fd, "  --- FP (x29) Chain ---");
            uintptr_t cur_fp = fp;
            for (int depth = 0; depth < 32; ++depth) {
                if (cur_fp < stack_lo || cur_fp > stack_hi - 16 || (cur_fp & 7) != 0) break;
                uintptr_t *pair = (uintptr_t *) cur_fp;
                uintptr_t next_fp = pair[0];
                uintptr_t saved_lr = pair[1];
                char tag[24];
                snprintf(tag, sizeof(tag), "FP#%02d", depth);
                log_addr(tag, saved_lr);
                if (next_fp <= cur_fp) break;
                cur_fp = next_fp;
            }
        }
#endif

        // Scan recent stack memory for return addresses into game/anti-cheat libs
        uintptr_t scan_start = stack_lo;
        if (sp >= stack_lo && sp < stack_hi) {
            scan_start = sp & ~(sizeof(uintptr_t) - 1);
        } else if (stack_hi - stack_lo > 64 * 1024) {
            scan_start = stack_hi - 64 * 1024;
        }
        uintptr_t scan_end = stack_hi;
        if (scan_end - scan_start > 64 * 1024) {
            scan_end = scan_start + 64 * 1024;
        }

        log_crash_line(fd, "  --- Stack Pointer Scan (game/engine/libc return addresses) ---");
        int hits = 0;
        uintptr_t last_hit = 0;
        for (uintptr_t p = scan_start; p + sizeof(uintptr_t) <= scan_end && hits < 64; p += sizeof(uintptr_t)) {
            uintptr_t val = *(const uintptr_t *) p;
#if defined(__aarch64__)
            if (val < 0x100000000ULL || (val & 3) != 0) continue;
#else
            if (val < 0x10000000U) continue;
#endif
            if (val == last_hit) continue;
            Dl_info sdl{};
            if (dladdr((void *) val, &sdl) && sdl.dli_fname && is_interesting_stack_lib(sdl.dli_fname)) {
                uintptr_t off = val - (uintptr_t) sdl.dli_fbase;
                snprintf(buf, sizeof(buf), "  STK[+0x%04lx]: 0x%lx -> %s + 0x%lx (%s)",
                         (unsigned long) (p - scan_start),
                         (unsigned long) val,
                         sdl.dli_fname,
                         (unsigned long) off,
                         sdl.dli_sname ? sdl.dli_sname : "?");
                log_crash_line(fd, buf);
                last_hit = val;
                ++hits;
            }
        }
    }

    NativeIOHook::dumpRecentCalls(fd);

    if (fd >= 0) close(fd);
}

static bool special_signal_handler(int sig, siginfo_t *info, void *ucontext) {
#if defined(__aarch64__)
    if (ucontext != nullptr && getpid() != gettid()) {
        auto *uc = (ucontext_t *) ucontext;
        uintptr_t pc = (uintptr_t) uc->uc_mcontext.pc;
        uintptr_t sp = (uintptr_t) uc->uc_mcontext.sp;
        uintptr_t x29 = (uintptr_t) uc->uc_mcontext.regs[29];
        uintptr_t x30 = (uintptr_t) uc->uc_mcontext.regs[30];
        if (sig == SIGBUS && pc >= 0x1000 && pc < 0x2000 && sp == pc && x29 == pc && x30 == pc) {
#ifdef __NR_exit
            syscall(__NR_exit, 0);
#else
            _exit(0);
#endif
        }
        if (sig == SIGABRT) {
            Dl_info dl{};
            uintptr_t fp = x29;
            for (int depth = 0; depth < 8 && fp > 0x10000 && (fp & 7) == 0; ++depth) {
                uintptr_t ret = *(const uintptr_t *) (fp + sizeof(uintptr_t));
                if (ret > 0x10000 && dladdr((void *) ret, &dl) && dl.dli_fname &&
                    strstr(dl.dli_fname, "libanogs.so") != nullptr) {
                    uintptr_t off = ret - (uintptr_t) dl.dli_fbase;
                    if (off >= 0x47e5a0 && off <= 0x480700) {
#ifdef __NR_exit
                        syscall(__NR_exit, 0);
#else
                        _exit(0);
#endif
                    }
                }
                uintptr_t next_fp = *(const uintptr_t *) fp;
                if (next_fp <= fp) break;
                fp = next_fp;
            }
        }
    }
#endif
    if (!sInCrashHandler) {
        sInCrashHandler = 1;
        dump_crash_info(sig, info, ucontext);
    }
    return false;
}

static void crash_signal_handler(int sig, siginfo_t *info, void *ucontext) {
    if (sInCrashHandler) {
        signal(sig, SIG_DFL);
        raise(sig);
        return;
    }
    sInCrashHandler = 1;
    dump_crash_info(sig, info, ucontext);

    struct sigaction *old_sa = nullptr;
    if (sig == SIGBUS) old_sa = &sOldSigBus;
    else if (sig == SIGSEGV) old_sa = &sOldSigSegv;
    else if (sig == SIGABRT) old_sa = &sOldSigAbrt;
    else if (sig == SIGILL) old_sa = &sOldSigIll;

    auto is_valid_fn = [](void *fn) -> bool {
        uintptr_t p = (uintptr_t) fn;
        return p >= 0x10000 && (p & 3) == 0;
    };

    if (old_sa && (old_sa->sa_flags & SA_SIGINFO) && old_sa->sa_sigaction &&
        old_sa->sa_sigaction != crash_signal_handler && is_valid_fn((void *) old_sa->sa_sigaction)) {
        old_sa->sa_sigaction(sig, info, ucontext);
    } else if (old_sa && old_sa->sa_handler != SIG_DFL && old_sa->sa_handler != SIG_IGN &&
               old_sa->sa_handler != nullptr && is_valid_fn((void *) old_sa->sa_handler)) {
        old_sa->sa_handler(sig);
    } else {
        signal(sig, SIG_DFL);
        raise(sig);
    }
}

static struct sigaction *get_saved_sa(int sig) {
    if (sig == SIGBUS) return &sOldSigBus;
    if (sig == SIGSEGV) return &sOldSigSegv;
    if (sig == SIGABRT) return &sOldSigAbrt;
    if (sig == SIGILL) return &sOldSigIll;
    return nullptr;
}

static void ensure_crash_logger_installed_locked() {
    auto real_sigaction = orig_sigaction ? orig_sigaction : sigaction;
    int sigs[4] = {SIGBUS, SIGSEGV, SIGABRT, SIGILL};
    for (int i = 0; i < 4; ++i) {
        int sig = sigs[i];
        struct sigaction cur{};
        bool user_ok = (real_sigaction(sig, nullptr, &cur) == 0 &&
                        (cur.sa_flags & SA_SIGINFO) &&
                        cur.sa_sigaction == crash_signal_handler);

        bool kernel_ok = true;
#ifdef __NR_rt_sigaction
        if (sExpectedKernelHandler[i] != nullptr) {
            KernelSigaction kcur{};
            if (syscall(__NR_rt_sigaction, sig, nullptr, &kcur, sizeof(uint64_t)) == 0) {
                if (kcur.k_sa_handler != sExpectedKernelHandler[i]) {
                    kernel_ok = false;
                }
            }
        }
#endif
        if (user_ok && kernel_ok) {
            continue;
        }

        if (user_ok && !kernel_ok) {
            struct sigaction dfl{};
            dfl.sa_handler = SIG_DFL;
            sigemptyset(&dfl.sa_mask);
            real_sigaction(sig, &dfl, nullptr);
        }

        struct sigaction sa{};
        sa.sa_sigaction = crash_signal_handler;
        sa.sa_flags = SA_SIGINFO | SA_ONSTACK;
        sigemptyset(&sa.sa_mask);
        struct sigaction prev{};
        if (real_sigaction(sig, &sa, &prev) == 0 &&
            !((prev.sa_flags & SA_SIGINFO) && prev.sa_sigaction == crash_signal_handler)) {
            struct sigaction *slot = get_saved_sa(sig);
            if (slot) *slot = prev;
        }
#ifdef __NR_rt_sigaction
        KernelSigaction kafter{};
        if (syscall(__NR_rt_sigaction, sig, nullptr, &kafter, sizeof(uint64_t)) == 0) {
            sExpectedKernelHandler[i] = kafter.k_sa_handler;
        }
#endif
    }
}

static void ensure_crash_logger_installed() {
    std::lock_guard<std::mutex> lock(sSigMutex);
    ensure_crash_logger_installed_locked();
}

static int hook_sigaction(int sig, const struct sigaction *act, struct sigaction *oldact) {
    auto real_sigaction = orig_sigaction ? orig_sigaction : sigaction;
    std::lock_guard<std::mutex> lock(sSigMutex);
    struct sigaction *saved = get_saved_sa(sig);
    if (!saved) {
        return real_sigaction(sig, act, oldact);
    }

    if (oldact) {
        *oldact = *saved;
    }
    if (act) {
        if (!((act->sa_flags & SA_SIGINFO) && act->sa_sigaction == crash_signal_handler)) {
            *saved = *act;
        }
        ensure_crash_logger_installed_locked();
    }
    return 0;
}

typedef void (*sighandler_t)(int);
static sighandler_t hook_signal(int sig, sighandler_t handler) {
    struct sigaction act{};
    struct sigaction oldact{};
    act.sa_handler = handler;
    sigemptyset(&act.sa_mask);
    act.sa_flags = SA_RESTART;
    if (hook_sigaction(sig, &act, &oldact) < 0) {
        return SIG_ERR;
    }
    return oldact.sa_handler;
}

static void *hook_dlopen(const char *filename, int flags);
static void *hook_android_dlopen_ext(const char *filename, int flags, const void *extinfo);

#if defined(__aarch64__) || defined(__arm__)
static bool should_skip_lib(const char *name) {
    if (!name || name[0] == '\0') return true;
    if (strstr(name, "libRIYAZcore.so") != nullptr) return true;
    if (strstr(name, "libHASAD.so") != nullptr) return true;
    if (strstr(name, "libpine") != nullptr) return true;
    if (strstr(name, "libsandhook") != nullptr) return true;
    if (strstr(name, "libdobby") != nullptr) return true;
    if (strstr(name, "libc.so") != nullptr) return true;
    if (strstr(name, "libdl.so") != nullptr) return true;
    if (strstr(name, "libm.so") != nullptr) return true;
    if (strstr(name, "libart.so") != nullptr) return true;
    if (strstr(name, "libsigchain.so") != nullptr) return true;
    if (strstr(name, "/apex/") != nullptr) return true;
    if (strstr(name, "/system/") != nullptr) return true;
    if (strstr(name, "/system_ext/") != nullptr) return true;
    if (strstr(name, "/vendor/") != nullptr) return true;
    if (strstr(name, "/product/") != nullptr) return true;
    if (strstr(name, "[vdso]") != nullptr) return true;
    return false;
}

static bool is_app_lib(const char *name) {
    if (!name) return false;
    return strstr(name, "/data/app/") != nullptr ||
           strstr(name, "/data/user/") != nullptr ||
           strstr(name, "/data/data/") != nullptr ||
           strstr(name, "/storage/") != nullptr ||
           strstr(name, "/sdcard/") != nullptr;
}

static bool is_anti_cheat_or_engine_lib(const char *name) {
    if (!name) return false;
    return strstr(name, "libUE4.so") != nullptr ||
           strstr(name, "libanogs.so") != nullptr ||
           strstr(name, "libtersafe.so") != nullptr ||
           strstr(name, "libanort.so") != nullptr ||
           strstr(name, "libhdmpve") != nullptr ||
           strstr(name, "libTBlueData.so") != nullptr;
}

static inline uintptr_t resolve_dyn_ptr(uintptr_t base, uintptr_t val) {
    return (val < base) ? (base + val) : val;
}

static bool patch_got_slot(uintptr_t *slot, void *new_fn, uintptr_t relro_start, uintptr_t relro_end, size_t page_size) {
    if (!slot) return false;
    if (*slot == (uintptr_t) new_fn) return true;

    uintptr_t addr = (uintptr_t) slot;
    uintptr_t page_start = addr & ~(page_size - 1);
    if (mprotect((void *) page_start, page_size, PROT_READ | PROT_WRITE) != 0) {
        return false;
    }
    *slot = (uintptr_t) new_fn;
    __builtin___clear_cache((char *) slot, (char *) (slot + 1));

    if (relro_start && relro_end && addr >= relro_start && addr < relro_end) {
        uintptr_t r_start = relro_start & ~(page_size - 1);
        uintptr_t r_end = (relro_end + page_size - 1) & ~(page_size - 1);
        if (page_start >= r_start && page_start + page_size <= r_end) {
            mprotect((void *) page_start, page_size, PROT_READ);
        }
    }
    return true;
}

static bool is_art_abort_lib(const char *name) {
    if (!name) return false;
    return strstr(name, "/libart.so") != nullptr ||
           strstr(name, "/libbase.so") != nullptr;
}

static int dl_iterate_cb(struct dl_phdr_info *info, size_t, void *) {
    if (!info || !info->dlpi_name) {
        return 0;
    }
    bool art_abort_lib = is_art_abort_lib(info->dlpi_name);
    if (!art_abort_lib) {
        if (should_skip_lib(info->dlpi_name) || is_anti_cheat_or_engine_lib(info->dlpi_name)) {
            return 0;
        }
        if (!is_app_lib(info->dlpi_name)) return 0;
    }

    uintptr_t base = (uintptr_t) info->dlpi_addr;
    const ElfW_Dyn *dyn = nullptr;
    uintptr_t relro_start = 0, relro_end = 0;

    for (ElfW(Half) i = 0; i < info->dlpi_phnum; ++i) {
        const ElfW_Phdr &ph = info->dlpi_phdr[i];
        if (ph.p_type == PT_DYNAMIC) {
            dyn = (const ElfW_Dyn *) (base + ph.p_vaddr);
        } else if (ph.p_type == PT_GNU_RELRO) {
            relro_start = base + ph.p_vaddr;
            relro_end = relro_start + ph.p_memsz;
        }
    }
    if (!dyn) return 0;

    const char *strtab = nullptr;
    const ElfW_Sym *symtab = nullptr;
    const ElfW_Rela *jmprel = nullptr;
    size_t jmprel_sz = 0;
    const ElfW_Rela *rela = nullptr;
    size_t rela_sz = 0;
    size_t page_size = (size_t) sysconf(_SC_PAGESIZE);

    for (const ElfW_Dyn *d = dyn; d->d_tag != DT_NULL; ++d) {
        switch (d->d_tag) {
            case DT_STRTAB:
                strtab = (const char *) resolve_dyn_ptr(base, (uintptr_t) d->d_un.d_ptr);
                break;
            case DT_SYMTAB:
                symtab = (const ElfW_Sym *) resolve_dyn_ptr(base, (uintptr_t) d->d_un.d_ptr);
                break;
            case DT_JMPREL:
                jmprel = (const ElfW_Rela *) resolve_dyn_ptr(base, (uintptr_t) d->d_un.d_ptr);
                break;
            case DT_PLTRELSZ:
                jmprel_sz = (size_t) d->d_un.d_val;
                break;
#if defined(__aarch64__)
            case DT_RELA:
                rela = (const ElfW_Rela *) resolve_dyn_ptr(base, (uintptr_t) d->d_un.d_ptr);
                break;
            case DT_RELASZ:
                rela_sz = (size_t) d->d_un.d_val;
                break;
#elif defined(__arm__)
            case DT_REL:
                rela = (const ElfW_Rela *) resolve_dyn_ptr(base, (uintptr_t) d->d_un.d_ptr);
                break;
            case DT_RELSZ:
                rela_sz = (size_t) d->d_un.d_val;
                break;
#endif
        }
    }

    if (!strtab || !symtab) return 0;

    auto scan_table = [&](const ElfW_Rela *tbl, size_t tbl_sz) {
        if (!tbl || tbl_sz == 0) return;
        size_t count = tbl_sz / sizeof(ElfW_Rela);
        for (size_t i = 0; i < count; ++i) {
            uint32_t r_type = (uint32_t) ELFW_R_TYPE(tbl[i].r_info);
            if (r_type != R_JUMP_SLOT_TYPE && r_type != R_GLOB_DAT_TYPE) continue;
            uint32_t sym_idx = (uint32_t) ELFW_R_SYM(tbl[i].r_info);
            const char *sym_name = strtab + symtab[sym_idx].st_name;
            if (!sym_name) continue;

            uintptr_t *slot = (uintptr_t *) (base + tbl[i].r_offset);
            if (art_abort_lib) {
                if (strcmp(sym_name, "android_set_abort_message") == 0) {
                    patch_got_slot(slot, (void *) hook_android_set_abort_message, relro_start, relro_end, page_size);
                } else if (strcmp(sym_name, "__android_log_write") == 0) {
                    patch_got_slot(slot, (void *) hook_android_log_write, relro_start, relro_end, page_size);
                } else if (strcmp(sym_name, "__android_log_buf_write") == 0) {
                    patch_got_slot(slot, (void *) hook_android_log_buf_write, relro_start, relro_end, page_size);
                } else if (strcmp(sym_name, "__android_log_log_message") == 0) {
                    patch_got_slot(slot, (void *) hook_android_log_log_message, relro_start, relro_end, page_size);
                }
                continue;
            }
            if (strcmp(sym_name, "dlopen") == 0) {
                patch_got_slot(slot, (void *) hook_dlopen, relro_start, relro_end, page_size);
            } else if (strcmp(sym_name, "android_dlopen_ext") == 0) {
                patch_got_slot(slot, (void *) hook_android_dlopen_ext, relro_start, relro_end, page_size);
            } else if (strcmp(sym_name, "sigaction") == 0 || strcmp(sym_name, "sigaction64") == 0) {
                patch_got_slot(slot, (void *) hook_sigaction, relro_start, relro_end, page_size);
            } else if (strcmp(sym_name, "signal") == 0 || strcmp(sym_name, "bsd_signal") == 0) {
                patch_got_slot(slot, (void *) hook_signal, relro_start, relro_end, page_size);
            } else if (strcmp(sym_name, "android_set_abort_message") == 0) {
                patch_got_slot(slot, (void *) hook_android_set_abort_message, relro_start, relro_end, page_size);
            } else if (strcmp(sym_name, "__android_log_write") == 0) {
                patch_got_slot(slot, (void *) hook_android_log_write, relro_start, relro_end, page_size);
            } else if (strcmp(sym_name, "__android_log_buf_write") == 0) {
                patch_got_slot(slot, (void *) hook_android_log_buf_write, relro_start, relro_end, page_size);
            }
        }
    };

    scan_table(jmprel, jmprel_sz);
    scan_table(rela, rela_sz);
    return 0;
}

static void rescan_loaded_libs() {
    std::lock_guard<std::mutex> lock(sPatchMutex);
    dl_iterate_phdr(dl_iterate_cb, nullptr);
}

static void *hook_dlopen(const char *filename, int flags) {
    auto real_fn = orig_dlopen ? orig_dlopen : dlopen;
    void *handle = real_fn(filename, flags);
    if (handle && filename && strstr(filename, "libRIYAZcore.so") == nullptr) {
        rescan_loaded_libs();
    }
    return handle;
}

static void *hook_android_dlopen_ext(const char *filename, int flags, const void *extinfo) {
    void *handle = orig_android_dlopen_ext ? orig_android_dlopen_ext(filename, flags, extinfo) : nullptr;
    if (handle && filename && strstr(filename, "libRIYAZcore.so") == nullptr) {
        rescan_loaded_libs();
    }
    return handle;
}
#endif

void CrashLogger::init() {
    std::call_once(sInitOnce, []() {
        orig_sigaction = (int (*)(int, const struct sigaction *, struct sigaction *)) dlsym(RTLD_DEFAULT, "sigaction");
        orig_dlopen = (void *(*)(const char *, int)) dlsym(RTLD_DEFAULT, "dlopen");
        orig_android_dlopen_ext = (void *(*)(const char *, int, const void *)) dlsym(RTLD_DEFAULT, "android_dlopen_ext");
        sGetAbortMessage = (GetAbortMessageFn_t) dlsym(RTLD_DEFAULT, "android_get_abort_message");
        orig_android_set_abort_message = (void (*)(const char *)) dlsym(RTLD_DEFAULT, "android_set_abort_message");
        orig_android_log_write = (int (*)(int, const char *, const char *)) dlsym(RTLD_DEFAULT, "__android_log_write");
        orig_android_log_buf_write = (int (*)(int, int, const char *, const char *)) dlsym(RTLD_DEFAULT, "__android_log_buf_write");
        orig_android_log_log_message = (void (*)(ALogMessageShim *)) dlsym(RTLD_DEFAULT, "__android_log_log_message");

        build_device_info();

        auto add_special = (AddSpecialSignalHandlerFn_t) dlsym(RTLD_DEFAULT, "AddSpecialSignalHandlerFn");
        if (add_special) {
            int sigs[3] = {SIGBUS, SIGABRT, SIGILL};
            for (int sig : sigs) {
                SigchainAction sca{};
                sca.sc_sigaction = special_signal_handler;
                sigemptyset(&sca.sc_mask);
                sca.sc_flags = kSigchainAllowNoReturn;
                add_special(sig, &sca);
            }
        }
        ensure_crash_logger_installed();
#if defined(__aarch64__) || defined(__arm__)
        rescan_loaded_libs();
#endif

        ALOGD("CrashLogger initialized (NativeCrash + bcore_crash.txt)");
    });
}

void CrashLogger::refresh() {
#if defined(__aarch64__) || defined(__arm__)
    std::lock_guard<std::mutex> lock(sPatchMutex);
    dl_iterate_phdr(dl_iterate_cb, nullptr);
#endif
}
