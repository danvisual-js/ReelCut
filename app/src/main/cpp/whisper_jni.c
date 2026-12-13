// Thin JNI bridge between Kotlin and whisper.cpp.
// transcribe() returns UTF-8 bytes, one line per caption: "<startMs>\t<endMs>\t<text>\n".
#include <jni.h>
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "whisper.h"

static atomic_int g_progress = 0;
static atomic_bool g_cancel = false;

static void on_progress(struct whisper_context *ctx, struct whisper_state *state, int progress, void *user) {
    (void) ctx; (void) state; (void) user;
    atomic_store(&g_progress, progress);
}

static bool on_abort(void *user) {
    (void) user;
    return atomic_load(&g_cancel);
}

JNIEXPORT jlong JNICALL
Java_com_reelcut_app_captions_WhisperNative_initContext(JNIEnv *env, jclass clazz, jstring model_path) {
    (void) clazz;
    const char *path = (*env)->GetStringUTFChars(env, model_path, NULL);
    struct whisper_context_params cparams = whisper_context_default_params();
    cparams.use_gpu = false;
    struct whisper_context *ctx = whisper_init_from_file_with_params(path, cparams);
    (*env)->ReleaseStringUTFChars(env, model_path, path);
    return (jlong) (intptr_t) ctx;
}

JNIEXPORT void JNICALL
Java_com_reelcut_app_captions_WhisperNative_freeContext(JNIEnv *env, jclass clazz, jlong ptr) {
    (void) env; (void) clazz;
    struct whisper_context *ctx = (struct whisper_context *) (intptr_t) ptr;
    if (ctx) whisper_free(ctx);
}

JNIEXPORT jint JNICALL
Java_com_reelcut_app_captions_WhisperNative_progress(JNIEnv *env, jclass clazz) {
    (void) env; (void) clazz;
    return atomic_load(&g_progress);
}

JNIEXPORT void JNICALL
Java_com_reelcut_app_captions_WhisperNative_cancel(JNIEnv *env, jclass clazz) {
    (void) env; (void) clazz;
    atomic_store(&g_cancel, true);
}

// Grows a heap buffer and appends text to it.
static void append(char **buf, size_t *len, size_t *cap, const char *s) {
    size_t n = strlen(s);
    if (*len + n + 1 > *cap) {
        size_t next = (*cap == 0 ? 4096 : *cap * 2);
        while (next < *len + n + 1) next *= 2;
        char *grown = realloc(*buf, next);
        if (!grown) return;
        *buf = grown;
        *cap = next;
    }
    memcpy(*buf + *len, s, n);
    *len += n;
    (*buf)[*len] = '\0';
}

JNIEXPORT jbyteArray JNICALL
Java_com_reelcut_app_captions_WhisperNative_transcribe(
        JNIEnv *env, jclass clazz, jlong ptr, jfloatArray samples,
        jint n_threads, jstring language, jint max_chars) {
    (void) clazz;
    struct whisper_context *ctx = (struct whisper_context *) (intptr_t) ptr;
    if (!ctx) return NULL;

    atomic_store(&g_progress, 0);
    atomic_store(&g_cancel, false);

    const char *lang = (*env)->GetStringUTFChars(env, language, NULL);
    jsize n = (*env)->GetArrayLength(env, samples);
    jfloat *data = (*env)->GetFloatArrayElements(env, samples, NULL);

    struct whisper_full_params p = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    p.n_threads = n_threads;
    p.print_progress = false;
    p.print_realtime = false;
    p.print_special = false;
    p.print_timestamps = false;
    p.translate = false;
    // Let each 30 s window see what came before: fewer misheard words at the seams.
    p.no_context = false;
    p.language = lang;
    // Short, word-aligned segments make good on-screen captions.
    p.token_timestamps = true;
    p.max_len = max_chars;
    p.split_on_word = true;
    p.suppress_nst = true;
    p.progress_callback = on_progress;
    p.abort_callback = on_abort;

    int rc = whisper_full(ctx, p, data, n);

    (*env)->ReleaseFloatArrayElements(env, samples, data, JNI_ABORT);
    (*env)->ReleaseStringUTFChars(env, language, lang);
    if (rc != 0) return NULL;

    char *out = NULL;
    size_t len = 0, cap = 0;
    append(&out, &len, &cap, "");
    char line[64];
    int segs = whisper_full_n_segments(ctx);
    for (int i = 0; i < segs; i++) {
        // Timestamps are in units of 10 ms.
        long long t0 = (long long) whisper_full_get_segment_t0(ctx, i) * 10;
        long long t1 = (long long) whisper_full_get_segment_t1(ctx, i) * 10;
        const char *text = whisper_full_get_segment_text(ctx, i);
        snprintf(line, sizeof line, "%lld\t%lld\t", t0, t1);
        append(&out, &len, &cap, line);
        // Keep the protocol line-based: drop tabs and newlines from the text.
        for (const char *c = text; *c; c++) {
            char ch[2] = { (*c == '\n' || *c == '\t') ? ' ' : *c, 0 };
            append(&out, &len, &cap, ch);
        }
        append(&out, &len, &cap, "\n");
    }
    atomic_store(&g_progress, 100);
    // Return raw bytes: whisper emits standard UTF-8 (emoji included), which
    // NewStringUTF's "modified UTF-8" cannot represent safely.
    jbyteArray result = (*env)->NewByteArray(env, (jsize) len);
    if (result && len > 0) (*env)->SetByteArrayRegion(env, result, 0, (jsize) len, (const jbyte *) out);
    free(out);
    return result;
}
