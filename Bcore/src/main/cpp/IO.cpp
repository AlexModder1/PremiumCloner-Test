#include "IO.h"
#include "Log.h"
#include <cstring>
#include <cstdlib>
#include <climits>
#include <cstdint>
#include <vector>

jmethodID getAbsolutePathMethodId;
std::vector<IO::RelocateInfo> relocate_rule;

char *replace(const char *str, const char *src, const char *dst) {
    const char *pos = str;
    int count = 0;
    size_t src_len = strlen(src);
    size_t dst_len = strlen(dst);
    while ((pos = strstr(pos, src))) {
        count++;
        pos += src_len;
    }

    ptrdiff_t delta = (ptrdiff_t) dst_len - (ptrdiff_t) src_len;
    ptrdiff_t total = (ptrdiff_t) strlen(str) + delta * count + 1;
    if (total <= 0) total = 1;
    char *result = (char *) malloc((size_t) total);
    if (!result) return nullptr;
    result[0] = '\0';

    const char *left = str;
    const char *right = nullptr;

    while ((right = strstr(left, src))) {
        strncat(result, left, right - left);
        strcat(result, dst);
        right += src_len;
        left = right;
    }
    strcat(result, left);
    return result;
}

static bool isAlreadyInSandbox(const char *path) {
    if (!path) return false;
    size_t plen = strlen(path);
    if (plen >= 7 && strcmp(path + plen - 7, "/SdCard") == 0) {
        return true;
    }
    if (strstr(path, "/SdCard/") != nullptr) {
        return true;
    }
    return false;
}

bool IO::redirectPathFast(const char *path, char *outBuf, size_t outBufSize) {
    if (!path || path[0] != '/' || !outBuf || outBufSize == 0) {
        return false;
    }
    if (isAlreadyInSandbox(path)) {
        return false;
    }

    const IO::RelocateInfo *bestMatch = nullptr;
    size_t bestLen = 0;
    size_t pathLen = strlen(path);

    for (const auto &info : relocate_rule) {
        size_t tlen = info.targetPath.size();
        if (tlen == 0 || pathLen < tlen) continue;
        if (strncmp(path, info.targetPath.c_str(), tlen) == 0) {
            char next = path[tlen];
            if (next == '\0' || next == '/') {
                if (tlen > bestLen) {
                    bestLen = tlen;
                    bestMatch = &info;
                }
            }
        }
    }

    if (bestMatch == nullptr) {
        return false;
    }

    size_t rlen = bestMatch->relocatePath.size();
    size_t tailLen = pathLen - bestLen;
    if (rlen + tailLen + 1 > outBufSize) {
        return false;
    }

    memcpy(outBuf, bestMatch->relocatePath.c_str(), rlen);
    if (tailLen > 0) {
        memcpy(outBuf + rlen, path + bestLen, tailLen);
    }
    outBuf[rlen + tailLen] = '\0';
    return true;
}

std::string IO::redirectPathStr(const char *__path) {
    if (!__path || __path[0] == '\0') {
        return __path ? std::string(__path) : std::string();
    }
    if (isAlreadyInSandbox(__path)) {
        return std::string(__path);
    }

    const IO::RelocateInfo *bestMatch = nullptr;
    size_t bestLen = 0;
    size_t pathLen = strlen(__path);

    for (const auto &info : relocate_rule) {
        size_t tlen = info.targetPath.size();
        if (tlen == 0 || pathLen < tlen) continue;
        if (strncmp(__path, info.targetPath.c_str(), tlen) == 0) {
            char next = __path[tlen];
            if (next == '\0' || next == '/') {
                if (tlen > bestLen) {
                    bestLen = tlen;
                    bestMatch = &info;
                }
            }
        }
    }

    if (bestMatch != nullptr) {
        std::string out = bestMatch->relocatePath;
        out.append(__path + bestLen);
        return out;
    }
    return std::string(__path);
}

const char *IO::redirectPath(const char *__path) {
    if (!__path) return nullptr;
    if (isAlreadyInSandbox(__path)) return __path;

    std::string redirected = redirectPathStr(__path);
    if (redirected == __path) {
        return __path;
    }
    static constexpr size_t kRingSlots = 16;
    static constexpr size_t kSlotSize = PATH_MAX;
    thread_local char tlsRing[kRingSlots][kSlotSize];
    thread_local size_t tlsIdx = 0;
    if (redirected.size() < kSlotSize) {
        char *slot = tlsRing[tlsIdx++ % kRingSlots];
        memcpy(slot, redirected.c_str(), redirected.size() + 1);
        return slot;
    }
    thread_local std::string tlsOverflow;
    tlsOverflow = std::move(redirected);
    return tlsOverflow.c_str();
}

jstring IO::redirectPath(JNIEnv *env, jstring path) {
    return BoxCore::redirectPathString(env, path);
}

jobject IO::redirectPath(JNIEnv *env, jobject path) {
    return BoxCore::redirectPathFile(env, path);
}

void IO::addRule(const char *targetPath, const char *relocatePath) {
    if (!targetPath || !relocatePath) return;
    for (const auto &existing : relocate_rule) {
        if (existing.targetPath == targetPath) {
            return;
        }
    }
    IO::RelocateInfo info{};
    info.targetPath = targetPath;
    info.relocatePath = relocatePath;
    relocate_rule.push_back(std::move(info));
}

void IO::init(JNIEnv *env) {
    jclass tmpFile = env->FindClass("java/io/File");
    if (tmpFile) {
        getAbsolutePathMethodId = env->GetMethodID(tmpFile, "getAbsolutePath", "()Ljava/lang/String;");
        env->DeleteLocalRef(tmpFile);
    }
}
