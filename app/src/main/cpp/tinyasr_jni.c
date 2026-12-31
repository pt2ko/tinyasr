/*
 * JNI bridge between dev.tinyasr.app.TinyAsr and the upstream tinyasr C API
 * (https://github.com/dkaraush/tinyasr, GPL-3.0-or-later, v10+ Zapformer +
 * Zipformer2, TZF1-TZF7+, Silero VAD v5/v6).
 *
 * Uses tinyasr_load_file() to stream quantized tensors from disk (low RAM on
 * mobile), chunked tinyasr_file_push() / tinyasr_file_next() / tinyasr_file_finish()
 * for bounded-memory whole-file decoding, smart performance-core affinity (keeps
 * efficiency cores free so One UI 7 stays responsive), and thread-local error
 * reporting for exact diagnostics.
 *
 * All calls for one models object must come from the same thread while a
 * session or file of it is running; the Kotlin side serialises them.
 */
#define _GNU_SOURCE
#include <android/log.h>
#include <jni.h>
#include <sched.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>
#include <unistd.h>

#include "tinyasr.h"

/*
 * Pins the calling thread to prime + performance cores (capacity >= 65% of max),
 * falling back to all online cores if sysfs capacity is unavailable.
 * Returns the count of selected fast cores (0 if unknown).
 */
static int pin_to_big_cores(void) {
#ifdef __linux__
    static int cap[CPU_SETSIZE];
    int n = 0, max = 0, fast = 0;
    for (; n < CPU_SETSIZE; n++) {
        char path[64];
        snprintf(path, sizeof path, "/sys/devices/system/cpu/cpu%d/cpu_capacity", n);
        FILE *f = fopen(path, "r");
        if (f == NULL) break;
        if (fscanf(f, "%d", &cap[n]) != 1) cap[n] = 0;
        fclose(f);
        if (cap[n] > max) max = cap[n];
    }
    if (n == 0 || max <= 0) return 0;

    cpu_set_t set;
    CPU_ZERO(&set);
    /* Include both prime and performance cores (e.g. X4/X925 + A720/A725),
     * excluding little efficiency cores so UI rendering stays smooth. */
    for (int i = 0; i < n; i++) {
        if (cap[i] * 100 >= max * 65) {
            CPU_SET(i, &set);
            fast++;
        }
    }
    if (fast == 0) {
        for (int i = 0; i < n; i++) {
            if (cap[i] * 10 >= max * 9) {
                CPU_SET(i, &set);
                fast++;
            }
        }
    }
    if (fast > 0) sched_setaffinity(0, sizeof set, &set);
    return fast;
#else
    return 0;
#endif
}

static int recommended_threads(int big_cores) {
    if (big_cores > 0) {
        /* Leave headroom for UI RenderThread/compositor on One UI 7 while staying fast.
         * Users can still pick 6 manually in Threads settings for max batch speed. */
        int target = big_cores >= 3 ? big_cores - 1 : big_cores;
        if (target > 4) target = 4;
        return target < 2 ? 2 : target;
    }
#ifdef __linux__
    long online = sysconf(_SC_NPROCESSORS_ONLN);
    if (online >= 6) return 4;
    if (online >= 3) return (int)(online - 1);
#endif
    return 2;
}

static char *dup_utf(JNIEnv *env, jstring s) {
    if (s == NULL) return NULL;
    const char *c = (*env)->GetStringUTFChars(env, s, NULL);
    if (c == NULL) return NULL;
    char *d = strdup(c);
    (*env)->ReleaseStringUTFChars(env, s, c);
    return d;
}

static int file_exists_nonempty(const char *path) {
    if (path == NULL || path[0] == '\0') return 0;
    FILE *f = fopen(path, "rb");
    if (f == NULL) return 0;
    int ok = fseek(f, 0, SEEK_END) == 0 && ftell(f) > 0;
    fclose(f);
    return ok;
}

static _Thread_local char g_last_error[256] = {0};

static void set_last_error(const char *msg) {
    if (msg == NULL) {
        g_last_error[0] = '\0';
        return;
    }
    snprintf(g_last_error, sizeof g_last_error, "%s", msg);
}

/*
 * Upstream tinyasr v10 requires exactly ONE language code per session/file.
 * Picks the exact requested code if present in the model, otherwise the first
 * matching token from a comma-separated list, otherwise the model's first language.
 */
static const char *resolve_single_lang(const tinyasr_models *m, const char *requested,
                                       char *buf, size_t buf_len) {
    if (m == NULL) return NULL;
    uint32_t count = tinyasr_lang_count(m);
    if (count == 0) return NULL;

    if (requested != NULL && requested[0] != '\0' && strcasecmp(requested, "auto") != 0) {
        const char *p = requested;
        while (*p != '\0') {
            while (*p == ' ' || *p == ',') p++;
            if (*p == '\0') break;
            const char *end = p;
            while (*end != '\0' && *end != ',' && *end != ' ') end++;
            size_t len = (size_t)(end - p);
            if (len > 0 && len < buf_len && !(len == 4 && strncasecmp(p, "auto", 4) == 0)) {
                memcpy(buf, p, len);
                buf[len] = '\0';
                for (uint32_t i = 0; i < count; i++) {
                    const char *code = tinyasr_lang(m, i);
                    if (code != NULL && strcasecmp(code, buf) == 0) {
                        return code;
                    }
                }
            }
            p = end;
        }
    }
    return tinyasr_lang(m, 0);
}

static uint32_t clamp_threads(jint requested, int big_cores) {
    int t = requested <= 0 ? recommended_threads(big_cores) : (int)requested;
    if (t < 1) t = 1;
    if (t > 8) t = 8;
    return (uint32_t)t;
}

JNIEXPORT jint JNICALL
Java_dev_tinyasr_app_TinyAsr_nativeVersion(JNIEnv *env, jclass clazz) {
    (void)env; (void)clazz;
    return (jint)tinyasr_version();
}

JNIEXPORT jstring JNICALL
Java_dev_tinyasr_app_TinyAsr_nativeLastError(JNIEnv *env, jclass clazz) {
    (void)clazz;
    if (g_last_error[0] == '\0') return NULL;
    return (*env)->NewStringUTF(env, g_last_error);
}

/* Streams a .tzf pack and silero_vad.onnx directly from disk; 0 on failure. */
JNIEXPORT jlong JNICALL
Java_dev_tinyasr_app_TinyAsr_nativeLoadPaths(JNIEnv *env, jclass clazz,
                                             jstring modelPath, jstring vadPath,
                                             jint threads) {
    (void)clazz;
    set_last_error(NULL);
    char *mp = dup_utf(env, modelPath);
    char *vp = dup_utf(env, vadPath);
    tinyasr_models *m = NULL;

    if (!file_exists_nonempty(mp)) {
        set_last_error("cannot read model pack (.tzf) file");
        __android_log_print(ANDROID_LOG_ERROR, "tinyasr", "%s", g_last_error);
    } else if (!file_exists_nonempty(vp)) {
        set_last_error("cannot read silero_vad.onnx file");
        __android_log_print(ANDROID_LOG_ERROR, "tinyasr", "%s", g_last_error);
    } else {
        char err[256] = {0};
        m = tinyasr_load_file(mp, vp, err, sizeof err);
        if (m == NULL) {
            set_last_error(err[0] != '\0' ? err : "tinyasr_load_file failed");
            __android_log_print(ANDROID_LOG_ERROR, "tinyasr", "tinyasr_load_file: %s", g_last_error);
        }
    }

    free(mp);
    free(vp);

    if (m != NULL) {
        int big = pin_to_big_cores();
        uint32_t t = clamp_threads(threads, big);
        tinyasr_set_threads(m, t);
        __android_log_print(ANDROID_LOG_INFO, "tinyasr",
                            "loaded engine v%u (fast_cores=%d, threads=%u)",
                            tinyasr_version(), big, t);
    }
    return (jlong)(intptr_t)m;
}

JNIEXPORT void JNICALL
Java_dev_tinyasr_app_TinyAsr_nativeFree(JNIEnv *env, jclass clazz, jlong m) {
    (void)env; (void)clazz;
    if (m == 0) return;
    tinyasr_free((tinyasr_models *)(intptr_t)m);
}

JNIEXPORT jint JNICALL
Java_dev_tinyasr_app_TinyAsr_nativeChunkMs(JNIEnv *env, jclass clazz, jlong m) {
    (void)env; (void)clazz;
    if (m == 0) return 0;
    return (jint)tinyasr_chunk_ms((const tinyasr_models *)(intptr_t)m);
}

JNIEXPORT jint JNICALL
Java_dev_tinyasr_app_TinyAsr_nativeLangCount(JNIEnv *env, jclass clazz, jlong m) {
    (void)env; (void)clazz;
    if (m == 0) return 0;
    return (jint)tinyasr_lang_count((const tinyasr_models *)(intptr_t)m);
}

JNIEXPORT jstring JNICALL
Java_dev_tinyasr_app_TinyAsr_nativeLang(JNIEnv *env, jclass clazz, jlong m, jint i) {
    (void)clazz;
    if (m == 0 || i < 0) return NULL;
    const char *c = tinyasr_lang((const tinyasr_models *)(intptr_t)m, (uint32_t)i);
    return c == NULL ? NULL : (*env)->NewStringUTF(env, c);
}

JNIEXPORT jint JNICALL
Java_dev_tinyasr_app_TinyAsr_nativePinFast(JNIEnv *env, jclass clazz) {
    (void)env; (void)clazz;
    return pin_to_big_cores();
}

JNIEXPORT void JNICALL
Java_dev_tinyasr_app_TinyAsr_nativeSetThreads(JNIEnv *env, jclass clazz, jlong m, jint n) {
    (void)env; (void)clazz;
    if (m == 0) return;
    int big = pin_to_big_cores();
    tinyasr_set_threads((tinyasr_models *)(intptr_t)m, clamp_threads(n, big));
}

/* ---- streaming ---------------------------------------------------------- */

JNIEXPORT jlong JNICALL
Java_dev_tinyasr_app_TinyAsr_nativeSessionNew(JNIEnv *env, jclass clazz, jlong m,
                                              jstring lang, jint beam) {
    (void)clazz;
    set_last_error(NULL);
    const tinyasr_models *models = (const tinyasr_models *)(intptr_t)m;
    if (models == NULL) {
        set_last_error("model is not loaded");
        return 0;
    }
    char *req = dup_utf(env, lang);
    char scratch[64];
    const char *chosen = resolve_single_lang(models, req, scratch, sizeof scratch);
    free(req);
    if (chosen == NULL) {
        set_last_error("model exposes no languages");
        return 0;
    }
    char err[256] = {0};
    uint32_t clamped_beam = (uint32_t)(beam < 0 ? 0 : (beam > 16 ? 16 : beam));
    tinyasr_session *session = tinyasr_session_new(models, chosen, NULL,
                                                   clamped_beam,
                                                   0, err, sizeof err);
    if (session == NULL) {
        set_last_error(err[0] != '\0' ? err : "tinyasr_session_new failed");
        __android_log_print(ANDROID_LOG_ERROR, "tinyasr", "tinyasr_session_new(%s): %s",
                            chosen, g_last_error);
    }
    return (jlong)(intptr_t)session;
}

JNIEXPORT jstring JNICALL
Java_dev_tinyasr_app_TinyAsr_nativeSessionPush(JNIEnv *env, jclass clazz, jlong s,
                                               jfloatArray pcm, jint n) {
    (void)clazz;
    if (s == 0 || pcm == NULL || n <= 0) return NULL;
    jsize len = (*env)->GetArrayLength(env, pcm);
    if (n > len) n = len;
    jfloat *p = (*env)->GetFloatArrayElements(env, pcm, NULL);
    if (p == NULL) return NULL;
    const char *r = tinyasr_session_push((tinyasr_session *)(intptr_t)s, p, (size_t)n);
    jstring out = r == NULL ? NULL : (*env)->NewStringUTF(env, r);
    (*env)->ReleaseFloatArrayElements(env, pcm, p, JNI_ABORT);
    return out;
}

JNIEXPORT jstring JNICALL
Java_dev_tinyasr_app_TinyAsr_nativeSessionFinish(JNIEnv *env, jclass clazz, jlong s) {
    (void)clazz;
    if (s == 0) return NULL;
    const char *r = tinyasr_session_finish((tinyasr_session *)(intptr_t)s);
    return r == NULL ? NULL : (*env)->NewStringUTF(env, r);
}

JNIEXPORT jstring JNICALL
Java_dev_tinyasr_app_TinyAsr_nativeSessionLang(JNIEnv *env, jclass clazz, jlong s) {
    (void)clazz;
    if (s == 0) return NULL;
    const char *r = tinyasr_session_lang((const tinyasr_session *)(intptr_t)s);
    return r == NULL ? NULL : (*env)->NewStringUTF(env, r);
}

JNIEXPORT void JNICALL
Java_dev_tinyasr_app_TinyAsr_nativeSessionFree(JNIEnv *env, jclass clazz, jlong s) {
    (void)env; (void)clazz;
    if (s == 0) return;
    tinyasr_session_free((tinyasr_session *)(intptr_t)s);
}

/* ---- whole file (chunked streaming window) ------------------------------ */

JNIEXPORT jlong JNICALL
Java_dev_tinyasr_app_TinyAsr_nativeFileNew(JNIEnv *env, jclass clazz, jlong m,
                                           jstring lang, jint beam) {
    (void)clazz;
    set_last_error(NULL);
    const tinyasr_models *models = (const tinyasr_models *)(intptr_t)m;
    if (models == NULL) {
        set_last_error("model is not loaded");
        return 0;
    }
    char *req = dup_utf(env, lang);
    char scratch[64];
    const char *chosen = resolve_single_lang(models, req, scratch, sizeof scratch);
    free(req);
    if (chosen == NULL) {
        set_last_error("model exposes no languages");
        return 0;
    }
    char err[256] = {0};
    uint32_t clamped_beam = (uint32_t)(beam < 0 ? 0 : (beam > 16 ? 16 : beam));
    tinyasr_file *f = tinyasr_file_new(models, chosen, clamped_beam, err, sizeof err);
    if (f == NULL) {
        set_last_error(err[0] != '\0' ? err : "tinyasr_file_new failed");
        __android_log_print(ANDROID_LOG_ERROR, "tinyasr", "tinyasr_file_new(%s): %s",
                            chosen, g_last_error);
    }
    return (jlong)(intptr_t)f;
}

JNIEXPORT void JNICALL
Java_dev_tinyasr_app_TinyAsr_nativeFilePush(JNIEnv *env, jclass clazz, jlong f,
                                            jfloatArray pcm, jint offset, jint count) {
    (void)clazz;
    if (f == 0 || pcm == NULL || offset < 0 || count <= 0) return;
    jsize len = (*env)->GetArrayLength(env, pcm);
    if (offset >= len) return;
    if (count > len - offset) count = len - offset;
    jfloat *p = (*env)->GetFloatArrayElements(env, pcm, NULL);
    if (p == NULL) return;
    tinyasr_file_push((tinyasr_file *)(intptr_t)f, p + offset, (size_t)count);
    (*env)->ReleaseFloatArrayElements(env, pcm, p, JNI_ABORT);
}

JNIEXPORT void JNICALL
Java_dev_tinyasr_app_TinyAsr_nativeFileFinish(JNIEnv *env, jclass clazz, jlong f) {
    (void)env; (void)clazz;
    if (f == 0) return;
    tinyasr_file_finish((tinyasr_file *)(intptr_t)f);
}

JNIEXPORT jstring JNICALL
Java_dev_tinyasr_app_TinyAsr_nativeFileNext(JNIEnv *env, jclass clazz, jlong f) {
    (void)clazz;
    if (f == 0) return NULL;
    const char *r = tinyasr_file_next((tinyasr_file *)(intptr_t)f);
    return r == NULL ? NULL : (*env)->NewStringUTF(env, r);
}

JNIEXPORT jstring JNICALL
Java_dev_tinyasr_app_TinyAsr_nativeFileLang(JNIEnv *env, jclass clazz, jlong f) {
    (void)clazz;
    if (f == 0) return NULL;
    const char *r = tinyasr_file_lang((const tinyasr_file *)(intptr_t)f);
    return r == NULL ? NULL : (*env)->NewStringUTF(env, r);
}

JNIEXPORT jfloat JNICALL
Java_dev_tinyasr_app_TinyAsr_nativeFileProgress(JNIEnv *env, jclass clazz, jlong f) {
    (void)env; (void)clazz;
    if (f == 0) return -1.0f;
    return (jfloat)tinyasr_file_progress((const tinyasr_file *)(intptr_t)f);
}

JNIEXPORT void JNICALL
Java_dev_tinyasr_app_TinyAsr_nativeFileFree(JNIEnv *env, jclass clazz, jlong f) {
    (void)env; (void)clazz;
    if (f == 0) return;
    tinyasr_file_free((tinyasr_file *)(intptr_t)f);
}
