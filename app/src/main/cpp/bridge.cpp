#include <jni.h>
#include <cstring>
#include <string>
#include <vector>
#include <algorithm>
#include "whisper.h"

#define JNI(name) extern "C" JNIEXPORT jlong JNICALL Java_cz_hnizdil_callrecorder_local_Whisper_##name

JNI(open)(JNIEnv *env, jobject, jstring path) {
    auto params = whisper_context_default_params();
    params.use_gpu = false;
    const char *file = env->GetStringUTFChars(path, nullptr);
    auto *ctx = whisper_init_from_file_with_params(file, params);
    env->ReleaseStringUTFChars(path, file);
    return reinterpret_cast<jlong>(ctx);
}

JNI(close)(JNIEnv *, jobject, jlong handle) {
    whisper_free(reinterpret_cast<whisper_context *>(handle));
    return 0;
}

JNI(decode)(JNIEnv *env, jobject self, jlong handle, jfloatArray audio, jint count, jstring language, jboolean czech) {
    auto *ctx = reinterpret_cast<whisper_context *>(handle);
    std::vector<float> pcm(count);
    env->GetFloatArrayRegion(audio, 0, count, pcm.data());
    auto params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    const char *chars = env->GetStringUTFChars(language, nullptr);
    if (!chars) return -1;
    const std::string code = chars;
    env->ReleaseStringUTFChars(language, chars);
    params.language = whisper_lang_id(code.c_str()) < 0 ? "auto" : code.c_str();
    // CzechSpeech was trained without timestamps. Anchor each utterance in the source timeline.
    if (czech) {
        params.no_timestamps = true;
        params.single_segment = true;
        const int frames = (count + 319) / 320 + 32;
        params.audio_ctx = std::min(1500, std::max(512, ((frames + 15) / 16) * 16));
    }
    params.n_threads = 4;
    params.no_context = true;
    params.print_progress = params.print_realtime = params.print_timestamps = false;
    params.temperature_inc = 0;
    params.greedy.best_of = 1;
    if (whisper_full(ctx, params, pcm.data(), count)) return -1;
    auto emit = env->GetMethodID(env->GetObjectClass(self), "segment", "(JJ[B)V");
    if (!emit) return -1;
    for (int i = 0; i < whisper_full_n_segments(ctx); ++i) {
        const auto *text = whisper_full_get_segment_text(ctx, i);
        auto bytes = env->NewByteArray(strlen(text));
        if (!bytes) return -1;
        env->SetByteArrayRegion(bytes, 0, strlen(text), reinterpret_cast<const jbyte *>(text));
        env->CallVoidMethod(self, emit, jlong(czech ? 0 : 10 * whisper_full_get_segment_t0(ctx, i)),
                           jlong(czech ? count / 16 : 10 * whisper_full_get_segment_t1(ctx, i)), bytes);
        env->DeleteLocalRef(bytes);
        if (env->ExceptionCheck()) return -1;
    }
    return 0;
}
