#include <jni.h>
#include <algorithm>
#include <cctype>
#include <string>
#include <thread>

#include "whisper.h"

namespace {

void throwIllegalState(JNIEnv *env, const char *message) {
    jclass exceptionClass = env->FindClass("java/lang/IllegalStateException");
    if (exceptionClass != nullptr) {
        env->ThrowNew(exceptionClass, message);
    }
}

}

extern "C" JNIEXPORT jlong JNICALL
Java_com_forcontactmail_testwhisper_WhisperEngine_nativeLoadModel(
    JNIEnv *env,
    jobject,
    jstring modelPath
) {
    const char *path = env->GetStringUTFChars(modelPath, nullptr);
    if (path == nullptr) return 0;
    whisper_context_params params = whisper_context_default_params();
    params.use_gpu = false;
    whisper_context *context = whisper_init_from_file_with_params(path, params);
    env->ReleaseStringUTFChars(modelPath, path);
    return reinterpret_cast<jlong>(context);
}

extern "C" JNIEXPORT void JNICALL
Java_com_forcontactmail_testwhisper_WhisperEngine_nativeFreeModel(
    JNIEnv *,
    jobject,
    jlong contextPtr
) {
    auto *context = reinterpret_cast<whisper_context *>(contextPtr);
    if (context != nullptr) whisper_free(context);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_forcontactmail_testwhisper_WhisperEngine_nativeTranscribe(
    JNIEnv *env,
    jobject,
    jlong contextPtr,
    jfloatArray audioData,
    jstring language,
    jstring initialPrompt
) {
    auto *context = reinterpret_cast<whisper_context *>(contextPtr);
    if (context == nullptr || audioData == nullptr) {
        throwIllegalState(env, "Whisper model or audio is unavailable.");
        return nullptr;
    }
    const char *languageChars = env->GetStringUTFChars(language, nullptr);
    const char *promptChars = env->GetStringUTFChars(initialPrompt, nullptr);
    if (languageChars == nullptr || promptChars == nullptr) {
        if (languageChars != nullptr) env->ReleaseStringUTFChars(language, languageChars);
        if (promptChars != nullptr) env->ReleaseStringUTFChars(initialPrompt, promptChars);
        return nullptr;
    }
    const jsize audioLength = env->GetArrayLength(audioData);
    jfloat *audio = env->GetFloatArrayElements(audioData, nullptr);
    if (audio == nullptr) {
        env->ReleaseStringUTFChars(language, languageChars);
        env->ReleaseStringUTFChars(initialPrompt, promptChars);
        return nullptr;
    }
    whisper_full_params params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    params.print_realtime = false;
    params.print_progress = false;
    params.print_timestamps = false;
    params.print_special = false;
    params.translate = false;
    params.language = languageChars;
    params.initial_prompt = promptChars;
    params.no_context = true;
    params.no_timestamps = true;
    params.suppress_nst = true;
    params.max_tokens = 128;
    params.temperature_inc = 0.0f;
    params.greedy.best_of = 1;
    params.n_threads = std::max(1, std::min(4, static_cast<int>(std::thread::hardware_concurrency())));

    const int result = whisper_full(context, params, audio, audioLength);
    env->ReleaseFloatArrayElements(audioData, audio, JNI_ABORT);
    env->ReleaseStringUTFChars(language, languageChars);
    env->ReleaseStringUTFChars(initialPrompt, promptChars);
    if (result != 0) {
        throwIllegalState(env, "Whisper could not transcribe the audio.");
        return nullptr;
    }

    std::string text;
    for (int i = 0; i < whisper_full_n_segments(context); ++i) {
        const char *segmentText = whisper_full_get_segment_text(context, i);
        if (segmentText == nullptr || segmentText[0] == '\0') continue;
        if (!text.empty() &&
            !std::isspace(static_cast<unsigned char>(text.back())) &&
            !std::isspace(static_cast<unsigned char>(segmentText[0]))) {
            text.push_back(' ');
        }
        text += segmentText;
    }
    return env->NewStringUTF(text.c_str());
}
