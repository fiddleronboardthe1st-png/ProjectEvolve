// Minimal stand-in for <jni.h> that really executes (local checks only). Not the JDK header.
#pragma once
#include <cstdarg>
#include <cstdint>
#include <cstring>
#include <functional>
#include <memory>
#include <string>
#include <vector>
#define JNIEXPORT
#define JNICALL
typedef int32_t jint; typedef int64_t jlong; typedef float jfloat; typedef uint8_t jboolean; typedef int8_t jbyte; typedef jint jsize;
#define JNI_TRUE 1
struct _jobject { bool is_objs = false; std::vector<_jobject *> elems; std::string data; };
typedef _jobject * jobject; typedef jobject jstring, jbyteArray, jobjectArray, jclass; typedef void * jmethodID;

struct FakeJvm {
    std::function<bool(const std::string &)> on_token;  // what Kotlin's onToken would do
    bool callback_throws = false, pending_exception = false, method_missing = false;
    std::vector<std::unique_ptr<_jobject>> pool;
};
extern FakeJvm g_jvm;

struct JNIEnv {
    jsize GetArrayLength(jobject a) { return (jsize) (a->is_objs ? a->elems.size() : a->data.size()); }
    jobject GetObjectArrayElement(jobject a, jsize i) { return a->elems[(size_t) i]; }
    const char * GetStringUTFChars(jstring s, jboolean *) { return s->data.c_str(); }
    void ReleaseStringUTFChars(jstring, const char *) {}
    void DeleteLocalRef(jobject) {}
    void GetByteArrayRegion(jbyteArray a, jsize s, jsize n, jbyte * out) { std::memcpy(out, a->data.data() + s, (size_t) n); }
    jbyteArray NewByteArray(jsize n) { g_jvm.pool.emplace_back(new _jobject()); g_jvm.pool.back()->data.assign((size_t) n, '\0'); return g_jvm.pool.back().get(); }
    void SetByteArrayRegion(jbyteArray a, jsize s, jsize n, const jbyte * in) { std::memcpy(&a->data[(size_t) s], in, (size_t) n); }
    jclass GetObjectClass(jobject o) { return o; }
    jmethodID GetMethodID(jclass, const char *, const char *) { return g_jvm.method_missing ? nullptr : (jmethodID) 1; }
    jboolean CallBooleanMethod(jobject, jmethodID mid, ...) {
        va_list ap; va_start(ap, mid);
        jbyteArray arr = va_arg(ap, jbyteArray);
        va_end(ap);
        bool cont = g_jvm.on_token ? g_jvm.on_token(arr->data) : true;
        if (g_jvm.callback_throws) g_jvm.pending_exception = true;
        return cont ? JNI_TRUE : 0;
    }
    bool ExceptionCheck() { return g_jvm.pending_exception; }
    void ExceptionClear() { g_jvm.pending_exception = false; }
    void ExceptionDescribe() {}
    jstring NewStringUTF(const char * s) { g_jvm.pool.emplace_back(new _jobject()); g_jvm.pool.back()->data = s; return g_jvm.pool.back().get(); }
};
