/*
 * 附近鍵預測的 C 介面，也在 libbpmf.so 裡；實作是 cmake/bpmf-native（Rust）。
 * 做法與數字見 docs/IMPROVEMENT_PLAN-20261228-0330-zhuyin-typo.md。
 *
 * 和 bpmf.h 一樣不是 thread-safe：同一個 handle 的呼叫要排成一個接一個。
 */

#ifndef BOPOMOFOBRUCE_BPMF_TYPO_H
#define BOPOMOFOBRUCE_BPMF_TYPO_H

#include <stddef.h>

#ifdef __cplusplus
extern "C" {
#endif

/**
 * 讀 `data_path` 底下的字典檔（逗號分隔的檔名，和 bpmf_init() 相同），整本讀進記憶體，之後不再碰檔案。
 * 參數是 NULL，或有任何一個檔讀不到時回 NULL。
 */
void* bpmf_typo_init(const char* data_path, const char* dictionaries);

/**
 * 猜 `keys`（和 bpmf_input() 收的一樣）原本要打的讀音，假設最多按錯一鍵、按到上下左右的鄰鍵。
 *
 * 回 0：沒有猜測，`reading` 不動。最後一個音節還沒打完（結尾不是聲調或空白）時也是 0，除非已經有一鍵沒用到
 *       （被後面的同類鍵蓋掉，或前面沒有注音的聲調），而且不像是使用者自己補打。NULL 參數、`size` 放不下時同樣回 0。
 * 回 1：有猜測，但照打的應該排在前面。
 * 回 2：有猜測，而且應該排第一。
 * 有猜測時 `reading` 是 NUL 結尾的 UTF-8，音節之間一個空白，可以直接交給 bpmf_input()。
 */
int bpmf_typo_guess(void* handle, const char* keys, char* reading, size_t size);

/** 收 NULL；同一個 handle 只能釋放一次。 */
void bpmf_typo_free(void* handle);

#ifdef __cplusplus
}
#endif

#endif /* BOPOMOFOBRUCE_BPMF_TYPO_H */
