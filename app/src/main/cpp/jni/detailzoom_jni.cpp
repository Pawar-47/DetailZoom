#include <jni.h>
#include <string>

#if DETAILZOOM_USE_NCNN
#include "net.h"
#include "gpu.h"
#endif

extern "C" JNIEXPORT jstring JNICALL
Java_com_pawar47_detailzoom_engine_NativeEngine_nativeBuildInfo(JNIEnv* env, jclass) {
    std::string info = "detailzoom-core-stub";
#if DETAILZOOM_USE_NCNN
    info += ";ncnn=";
    int gpu_count = ncnn::get_gpu_count();
    info += std::to_string(gpu_count) + "gpu";
#else
    info += ";ncnn=disabled";
#endif
    return env->NewStringUTF(info.c_str());
}
