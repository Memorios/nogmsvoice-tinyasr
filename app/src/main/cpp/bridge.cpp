#include <jni.h>
#include <tinyasr.h>
#include <tinylid.h>

#include <cstdint>
#include <cstdio>
#include <cstring>

// Streaming tinyasr session bridge. Handles are raw pointers as jlong.
// Java gunzips the .tzf.gz / .onnx.gz assets and hands decompressed bytes here;
// tinyasr_load copies them, so the Java arrays may be released after the call.

extern "C" JNIEXPORT jlong JNICALL
Java_io_github_mrpitonych_nogmsvoice_TinyAsrEngine_nativeLoad(
    JNIEnv *env, jobject, jbyteArray asr, jbyteArray vad, jint threads) {
    if (asr == nullptr || vad == nullptr) return 0;
    const jsize asr_len = env->GetArrayLength(asr);
    const jsize vad_len = env->GetArrayLength(vad);
    if (asr_len <= 0 || vad_len <= 0) return 0;
    uint8_t *asr_buf = reinterpret_cast<uint8_t *>(env->GetByteArrayElements(asr, nullptr));
    if (asr_buf == nullptr) return 0;
    uint8_t *vad_buf = reinterpret_cast<uint8_t *>(env->GetByteArrayElements(vad, nullptr));
    if (vad_buf == nullptr) {
        env->ReleaseByteArrayElements(asr, reinterpret_cast<jbyte *>(asr_buf), JNI_ABORT);
        return 0;
    }
    char err[512];
    err[0] = '\0';
    tinyasr_models *m = tinyasr_load(asr_buf, static_cast<size_t>(asr_len),
                                      vad_buf, static_cast<size_t>(vad_len), err, sizeof(err));
    env->ReleaseByteArrayElements(asr, reinterpret_cast<jbyte *>(asr_buf), JNI_ABORT);
    env->ReleaseByteArrayElements(vad, reinterpret_cast<jbyte *>(vad_buf), JNI_ABORT);
    if (m == nullptr) {
        if (err[0] != '\0') {
            jclass cls = env->FindClass("java/lang/IllegalStateException");
            if (cls != nullptr) env->ThrowNew(cls, err);
        }
        return 0;
    }
    tinyasr_set_threads(m, threads > 0 ? static_cast<uint32_t>(threads) : 1);
    return reinterpret_cast<jlong>(m);
}

extern "C" JNIEXPORT jlong JNICALL
Java_io_github_mrpitonych_nogmsvoice_TinyAsrEngine_nativeSessionNew(
    JNIEnv *env, jobject, jlong handle, jstring lang, jint beam) {
    if (handle == 0 || lang == nullptr) return 0;
    const char *lang_chars = env->GetStringUTFChars(lang, nullptr);
    if (lang_chars == nullptr) return 0;
    char err[512];
    err[0] = '\0';
    tinyasr_session *s = tinyasr_session_new(
        reinterpret_cast<const tinyasr_models *>(handle), lang_chars, nullptr,
        beam > 0 ? static_cast<uint32_t>(beam) : 4, 0, err, sizeof(err));
    env->ReleaseStringUTFChars(lang, lang_chars);
    if (s == nullptr && err[0] != '\0') {
        jclass cls = env->FindClass("java/lang/IllegalArgumentException");
        if (cls != nullptr) env->ThrowNew(cls, err);
    }
    return reinterpret_cast<jlong>(s);
}

extern "C" JNIEXPORT jstring JNICALL
Java_io_github_mrpitonych_nogmsvoice_TinyAsrEngine_nativePush(
    JNIEnv *env, jobject, jlong session, jfloatArray pcm) {
    if (session == 0 || pcm == nullptr) return nullptr;
    const jsize n = env->GetArrayLength(pcm);
    if (n <= 0) return nullptr;
    float *buf = env->GetFloatArrayElements(pcm, nullptr);
    if (buf == nullptr) return nullptr;
    const char *json = tinyasr_session_push(reinterpret_cast<tinyasr_session *>(session),
                                            buf, static_cast<size_t>(n));
    env->ReleaseFloatArrayElements(pcm, buf, JNI_ABORT);
    if (json == nullptr) return nullptr;
    return env->NewStringUTF(json);
}

extern "C" JNIEXPORT jstring JNICALL
Java_io_github_mrpitonych_nogmsvoice_TinyAsrEngine_nativeFinish(JNIEnv *env, jobject, jlong session) {
    if (session == 0) return nullptr;
    const char *json = tinyasr_session_finish(reinterpret_cast<tinyasr_session *>(session));
    if (json == nullptr) return nullptr;
    return env->NewStringUTF(json);
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_mrpitonych_nogmsvoice_TinyAsrEngine_nativeSessionFree(JNIEnv *, jobject, jlong session) {
    if (session != 0) tinyasr_session_free(reinterpret_cast<tinyasr_session *>(session));
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_mrpitonych_nogmsvoice_TinyAsrEngine_nativeFree(JNIEnv *, jobject, jlong handle) {
    if (handle != 0) tinyasr_free(reinterpret_cast<tinyasr_models *>(handle));
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_mrpitonych_nogmsvoice_TinyAsrEngine_nativeLangCount(JNIEnv *, jobject, jlong handle) {
    if (handle == 0) return 0;
    return static_cast<jint>(tinyasr_lang_count(reinterpret_cast<const tinyasr_models *>(handle)));
}

extern "C" JNIEXPORT jstring JNICALL
Java_io_github_mrpitonych_nogmsvoice_TinyAsrEngine_nativeLang(JNIEnv *env, jobject, jlong handle, jint i) {
    if (handle == 0 || i < 0) return nullptr;
    const char *lang = tinyasr_lang(reinterpret_cast<const tinyasr_models *>(handle),
                                    static_cast<uint32_t>(i));
    if (lang == nullptr) return nullptr;
    return env->NewStringUTF(lang);
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_mrpitonych_nogmsvoice_TinyAsrEngine_nativeVersion(JNIEnv *, jobject) {
    return static_cast<jint>(tinyasr_version());
}


extern "C" JNIEXPORT jlong JNICALL
Java_io_github_mrpitonych_nogmsvoice_TinyAsrEngine_nativeLidLoad(
    JNIEnv *env, jobject, jbyteArray lid, jbyteArray vad, jint threads) {
    if (lid == nullptr || vad == nullptr) return 0;
    uint8_t *lid_buf = reinterpret_cast<uint8_t *>(env->GetByteArrayElements(lid, nullptr));
    if (lid_buf == nullptr) return 0;
    uint8_t *vad_buf = reinterpret_cast<uint8_t *>(env->GetByteArrayElements(vad, nullptr));
    if (vad_buf == nullptr) {
        env->ReleaseByteArrayElements(lid, reinterpret_cast<jbyte *>(lid_buf), JNI_ABORT);
        return 0;
    }
    TinylidModel *m = tinylid_load(lid_buf, static_cast<size_t>(env->GetArrayLength(lid)));
    env->ReleaseByteArrayElements(lid, reinterpret_cast<jbyte *>(lid_buf), JNI_ABORT);
    if (m != nullptr) {
        tinylid_set_vad(m, vad_buf, static_cast<size_t>(env->GetArrayLength(vad)));
        tinylid_set_threads(m, threads > 0 ? static_cast<uint32_t>(threads) : 1);
    }
    env->ReleaseByteArrayElements(vad, reinterpret_cast<jbyte *>(vad_buf), JNI_ABORT);
    return reinterpret_cast<jlong>(m);
}

extern "C" JNIEXPORT jstring JNICALL
Java_io_github_mrpitonych_nogmsvoice_TinyAsrEngine_nativeLidDetect(
    JNIEnv *env, jobject, jlong lidHandle, jfloatArray pcm, jstring candidates) {
    if (lidHandle == 0 || pcm == nullptr || candidates == nullptr) return nullptr;
    const jsize n = env->GetArrayLength(pcm);
    if (n <= 0) return nullptr;
    float *buf = env->GetFloatArrayElements(pcm, nullptr);
    if (buf == nullptr) return nullptr;
    const char *cand = env->GetStringUTFChars(candidates, nullptr);
    if (cand == nullptr) {
        env->ReleaseFloatArrayElements(pcm, buf, JNI_ABORT);
        return nullptr;
    }
    char lang[32];
    float prob = 0.0f;
    int32_t rc = tinylid_detect(reinterpret_cast<const TinylidModel *>(lidHandle), buf,
                                static_cast<size_t>(n), cand, lang, sizeof(lang), &prob);
    env->ReleaseFloatArrayElements(pcm, buf, JNI_ABORT);
    env->ReleaseStringUTFChars(candidates, cand);
    if (rc != 1) return nullptr;
    char out[64];
    snprintf(out, sizeof(out), "%s:%d", lang, static_cast<int>(prob * 100.0f + 0.5f));
    return env->NewStringUTF(out);
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_mrpitonych_nogmsvoice_TinyAsrEngine_nativeLidFree(JNIEnv *, jobject, jlong lidHandle) {
    if (lidHandle != 0) tinylid_free(reinterpret_cast<TinylidModel *>(lidHandle));
}
