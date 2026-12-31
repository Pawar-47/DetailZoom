#include <jni.h>

#include <string>

#include "ai_refine.h"
#include "common.h"
#include "pipeline.h"

namespace {

std::string fromJava(JNIEnv* env, jstring value) {
    if (!value) return {};
    const char* chars = env->GetStringUTFChars(value, nullptr);
    std::string out = chars ? chars : "";
    if (chars) env->ReleaseStringUTFChars(value, chars);
    return out;
}

} // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_com_pawar47_detailzoom_engine_NativeEngine_nativeBuildInfo(JNIEnv* env, jclass) {
    try {
        std::string info = "detailzoom-core/1;";
        info += dz::aiRuntimeInfo();
        return env->NewStringUTF(info.c_str());
    } catch (...) {
        return env->NewStringUTF("detailzoom-core/1;error");
    }
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_pawar47_detailzoom_engine_NativeEngine_nativeProcess(JNIEnv* env, jclass, jstring jobPath,
                                                              jobject callback) {
    try {
        std::string path = fromJava(env, jobPath);
        jmethodID onProgress = nullptr;
        if (callback) {
            jclass cbClass = env->GetObjectClass(callback);
            if (cbClass) {
                onProgress = env->GetMethodID(cbClass, "onProgress", "(Ljava/lang/String;F)V");
                if (env->ExceptionCheck()) env->ExceptionClear();
                env->DeleteLocalRef(cbClass);
            }
        }
        dz::ProgressFn progress = [env, callback, onProgress](const std::string& stage, float fraction) {
            if (!callback || !onProgress) return;
            jstring jStage = env->NewStringUTF(stage.c_str());
            env->CallVoidMethod(callback, onProgress, jStage, (jfloat)fraction);
            if (jStage) env->DeleteLocalRef(jStage);
            if (env->ExceptionCheck()) env->ExceptionClear();
        };
        dz::ProcessOutcome outcome = dz::runPipeline(path, progress);
        if (outcome.ok) {
            return env->NewStringUTF(("OK:" + dz::pathJoin(dz::dirName(path), "result.txt")).c_str());
        }
        return env->NewStringUTF(("ERROR:" + outcome.error).c_str());
    } catch (const std::exception& e) {
        return env->NewStringUTF((std::string("ERROR:") + e.what()).c_str());
    } catch (...) {
        return env->NewStringUTF("ERROR:unknown native error");
    }
}
