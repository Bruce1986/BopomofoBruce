/*
 * bpmf_typo.h 的三個函式，原樣轉給 cmake/bpmf-native（Rust）。不能直接匯出 Rust 那邊的：CMakeLists.txt 用
 * --exclude-libs,ALL 把靜態庫裡的符號全部藏起來，只有這裡編出來的才看得到。
 */

#include "bpmf_typo.h"

void* bpmf_native_typo_init(const char* data_path, const char* dictionaries);
int bpmf_native_typo_guess(void* handle, const char* keys, char* reading, size_t size);
void bpmf_native_typo_free(void* handle);

void* bpmf_typo_init(const char* data_path, const char* dictionaries) {
    return bpmf_native_typo_init(data_path, dictionaries);
}

int bpmf_typo_guess(void* handle, const char* keys, char* reading, size_t size) {
    return bpmf_native_typo_guess(handle, keys, reading, size);
}

void bpmf_typo_free(void* handle) {
    bpmf_native_typo_free(handle);
}
