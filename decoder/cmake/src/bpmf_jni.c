/*
 * :decoder 的 JNI glue（Kotlin 端 JniBpmfNative）。不連結 libbpmf.so，JNI_OnLoad 以 dlopen/dlsym 取 bpmf.h
 * 與 bpmf_typo.h 的函式（指標型別取自標頭）。bpmf.h 的缺任何一個就回 JNI_ERR，System.loadLibrary 當場丟
 * UnsatisfiedLinkError；bpmf_typo.h 的缺了只是沒有附近鍵預測。
 * 為何這樣放：docs/devlog/W2-A1-decoder-jni-20261120.md。
 */

#include "bpmf.h"
#include "bpmf_typo.h"

#include <dlfcn.h>
#include <jni.h>
#include <stdint.h>
#include <string.h>

static __typeof__(bpmf_init)* p_init;
static __typeof__(bpmf_input)* p_input;
static __typeof__(bpmf_commit)* p_commit;
static __typeof__(bpmf_free)* p_free;
static __typeof__(bpmf_typo_init)* p_typo_init;
static __typeof__(bpmf_typo_guess)* p_typo_guess;
static __typeof__(bpmf_typo_free)* p_typo_free;

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* reserved) {
    (void)vm;
    (void)reserved;
    void* lib = dlopen("libbpmf.so", RTLD_NOW); /* 刻意不 dlclose：指標要活到 process 結束。 */
    if (lib == NULL) {
        return JNI_ERR;
    }
    p_init = (__typeof__(p_init))dlsym(lib, "bpmf_init");
    p_input = (__typeof__(p_input))dlsym(lib, "bpmf_input");
    p_commit = (__typeof__(p_commit))dlsym(lib, "bpmf_commit");
    p_free = (__typeof__(p_free))dlsym(lib, "bpmf_free");
    p_typo_init = (__typeof__(p_typo_init))dlsym(lib, "bpmf_typo_init");
    p_typo_guess = (__typeof__(p_typo_guess))dlsym(lib, "bpmf_typo_guess");
    p_typo_free = (__typeof__(p_typo_free))dlsym(lib, "bpmf_typo_free");
    if (p_init == NULL || p_input == NULL || p_commit == NULL || p_free == NULL) {
        return JNI_ERR;
    }
    return JNI_VERSION_1_6;
}

/* bpmf_init() 與 bpmf_typo_init() 的參數相同。 */
static jlong open_handle(
    JNIEnv* env, void* (*init)(const char*, const char*), jstring data_path, jstring dictionaries) {
    if (data_path == NULL || dictionaries == NULL) {
        return 0;
    }
    const char* path = (*env)->GetStringUTFChars(env, data_path, NULL);
    if (path == NULL) {
        return 0; /* OutOfMemoryError pending：不再呼叫其他 JNI 函式。 */
    }
    const char* names = (*env)->GetStringUTFChars(env, dictionaries, NULL);
    void* handle = names != NULL ? init(path, names) : NULL;
    if (names != NULL) {
        (*env)->ReleaseStringUTFChars(env, dictionaries, names);
    }
    (*env)->ReleaseStringUTFChars(env, data_path, path);
    return (jlong)(intptr_t)handle;
}

JNIEXPORT jlong JNICALL Java_com_bopomofobruce_decoder_JniBpmfNative_init(
    JNIEnv* env, jobject thiz, jstring data_path, jstring dictionaries) {
    (void)thiz;
    return open_handle(env, p_init, data_path, dictionaries);
}

JNIEXPORT jlong JNICALL Java_com_bopomofobruce_decoder_typo_JniTypoNative_init(
    JNIEnv* env, jobject thiz, jstring data_path, jstring dictionaries) {
    (void)thiz;
    /* 猜測只是附加功能：缺符號時只有它不能用，不要讓整個注音載入失敗。handle 是 0，下面兩個就不會被呼叫。 */
    if (p_typo_init == NULL || p_typo_guess == NULL || p_typo_free == NULL) {
        return 0;
    }
    return open_handle(env, p_typo_init, data_path, dictionaries);
}

/* 第一個 byte 是 bpmf_typo_guess() 的回傳值，後面是讀音（標準 UTF-8）；沒有猜測時是空陣列。 */
JNIEXPORT jbyteArray JNICALL Java_com_bopomofobruce_decoder_typo_JniTypoNative_guess(
    JNIEnv* env, jobject thiz, jlong handle, jstring keys) {
    (void)thiz;
    char result[1024]; /* 39 個音節，每個最多 4 個符號、3 bytes，加空白：不到 512。 */
    int rank = 0;
    if (keys != NULL) {
        const char* utf = (*env)->GetStringUTFChars(env, keys, NULL);
        if (utf == NULL) {
            return NULL; /* OutOfMemoryError pending */
        }
        rank = p_typo_guess((void*)(intptr_t)handle, utf, result + 1, sizeof(result) - 1);
        (*env)->ReleaseStringUTFChars(env, keys, utf);
    }
    result[0] = (char)rank;
    jsize len = rank > 0 ? (jsize)(1 + strlen(result + 1)) : 0;
    jbyteArray out = (*env)->NewByteArray(env, len);
    if (out != NULL && len > 0) {
        (*env)->SetByteArrayRegion(env, out, 0, len, (const jbyte*)result);
    }
    return out; /* NULL 時 OutOfMemoryError 已 pending */
}

JNIEXPORT void JNICALL Java_com_bopomofobruce_decoder_typo_JniTypoNative_free(
    JNIEnv* env, jobject thiz, jlong handle) {
    (void)env;
    (void)thiz;
    p_typo_free((void*)(intptr_t)handle);
}

/*
 * 回傳 bpmf_input() 結果的原始 bytes（標準 UTF-8），由 Kotlin 解碼；NewStringUTF 吃 modified UTF-8，BMP 以外會解錯。
 * 輸入刻意用 GetStringUTFChars：U+0000（C0 80）與 surrogate 編碼都會被 bpmf_wrapper.c 拒絕，不會在 NUL 處被截斷。
 */
JNIEXPORT jbyteArray JNICALL Java_com_bopomofobruce_decoder_JniBpmfNative_input(
    JNIEnv* env, jobject thiz, jlong handle, jstring zhuyin) {
    (void)thiz;
    char* joined = NULL;
    size_t count = 0;
    if (zhuyin != NULL) {
        const char* utf = (*env)->GetStringUTFChars(env, zhuyin, NULL);
        if (utf == NULL) {
            return NULL; /* OutOfMemoryError pending */
        }
        count = p_input((void*)(intptr_t)handle, utf, &joined);
        (*env)->ReleaseStringUTFChars(env, zhuyin, utf);
    }
    /* joined 屬於 handle（bpmf.h ownership contract）：只讀、不 free。 */
    jsize len = (count > 0 && joined != NULL) ? (jsize)strlen(joined) : 0;
    jbyteArray out = (*env)->NewByteArray(env, len);
    if (out != NULL && len > 0) {
        (*env)->SetByteArrayRegion(env, out, 0, len, (const jbyte*)joined);
    }
    return out; /* NULL 時 OutOfMemoryError 已 pending */
}

JNIEXPORT void JNICALL Java_com_bopomofobruce_decoder_JniBpmfNative_commit(
    JNIEnv* env, jobject thiz, jlong handle, jint index) {
    (void)env;
    (void)thiz;
    /* bpmf.h 對 input／free 寫明可收 NULL handle，對 commit 沒有寫，所以在這裡擋；負 index bpmf_commit 也會拒絕，
     * 但不讓負數經 size_t 轉型繞回來。 */
    if (handle != 0 && index >= 0) {
        p_commit((void*)(intptr_t)handle, (size_t)index);
    }
}

JNIEXPORT void JNICALL
Java_com_bopomofobruce_decoder_JniBpmfNative_free(JNIEnv* env, jobject thiz, jlong handle) {
    (void)env;
    (void)thiz;
    p_free((void*)(intptr_t)handle);
}
