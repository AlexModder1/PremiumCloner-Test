//
// Created by Milk on 4/10/21.
//

#ifndef VIRTUAL_APP_IO_H
#define VIRTUAL_APP_IO_H

#include <jni.h>

#include <list>
#include <string>
#include <iostream>
#include <cstddef>
#include "BoxCore.h"

using namespace std;

class IO {
public:
    static void init(JNIEnv *env);

    struct RelocateInfo {
        std::string targetPath;
        std::string relocatePath;
    };

    static void addRule(const char *targetPath, const char *relocatePath);

    static jstring redirectPath(JNIEnv *env, jstring path);

    static jobject redirectPath(JNIEnv *env, jobject path);

    static const char *redirectPath(const char *__path);

    static std::string redirectPathStr(const char *__path);

    // Async-signal-safe path redirection for seccomp SIGSYS handler (zero heap allocations).
    static bool redirectPathFast(const char *path, char *outBuf, size_t outBufSize);
};


#endif //VIRTUAL_APP_IO_H
