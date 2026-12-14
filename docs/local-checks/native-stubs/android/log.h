// Stand-in for the NDK's <android/log.h> (local checks only).
#pragma once
#include <cstdio>
enum { ANDROID_LOG_INFO = 4, ANDROID_LOG_WARN = 5, ANDROID_LOG_ERROR = 6 };
#define __android_log_print(prio, tag, ...) (std::printf("[%d %s] ", prio, tag), std::printf(__VA_ARGS__), std::printf("\n"), 0)
