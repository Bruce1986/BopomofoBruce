# W2-A2：個人字典（2026-12-24）

## 做了什麼

- `RoomPersonalDictionary`：`personal_dict` 表，欄位照 DEVPLAN（`word`、`zhuyin`、`freq`、`lastUsedAt`），主鍵是讀音＋詞。提供查詢、記錄、刪除。
- `ZhuyinReading`：把 composing buffer 正規化成查詢鍵，照 `bpmf.h` 記載的 libchewing 讀法（buffer 結尾的一聲空白可省、同類符號後打的蓋掉先打的）。
- `PersonalizedZhuyinDecoder`：疊在任一個 `ZhuyinDecoder` 上做候選層合併（ADR-0001），個人詞排最前。

## 維護者的選擇（未經 owner 確認）

- **最近選過的排第一，不看次數**：改字一次，下次第一候選就是改過的詞。代價是「他／她」這種輪流用的詞，順序會跟著上一次的選擇變。另一個做法是依次數加權，比較穩，但要改好幾次才會翻過來。`freq` 照 DEVPLAN 記著，目前不影響排序。
- **字數和音節數不符的不學**：`bpmf_input()` 當時對多音節 buffer 只回最後一個音節的候選，學了會變成「ㄋㄧˇㄏㄠˇ → 郝」。所以那時實際上只學得到單字；整句轉換接上後見 [W2-A4](W2-A4-decoder-wiring-20261225.md)。
- **字典讀寫失敗不擋打字**：交給 `onDictionaryError`，然後當作沒有個人字典。

## 沒有滿足 ADR-0007「動工前提之二」

候選層合併改不了 libchewing 的整句組字。那條前提還需要把改過的整段寫回 libchewing 的使用者詞庫，要等 PR #15 的 A1-4／B1-6 決定整句路徑之後才能設計。

## 待辦

- 接線：#16 合併後，由 `DecoderModule` 把 `ChewingZhuyinDecoder` 包進 `PersonalizedZhuyinDecoder`；`onDictionaryError` 至少要記 log。
- `:ime` 接上之前要有「這一欄不要學習」的開關（密碼欄、`IME_FLAG_NO_PERSONALIZED_LEARNING`）。
- 設定頁的個人字典管理（列出、清空）還沒有查詢介面，W2-C 做的時候再加。
- CI 不跑 `connectedDebugAndroidTest`；SQL 本身從 2026-12-26 起由 `decoder/scripts/test_personal_dict_sql.py` 在 CI 守著，Room 的開檔與重開仍只有實機測試。Android 9（SQLite 3.22）沒有實機跑過。

## 驗證

- JVM 測試 22 條全過；五個突變（不擋過時候選、不比字數、把合併後的候選傳給 primary、漏掉 ㄩ、個人詞不排前面）各讓測試變紅。
- **`RoomPersonalDictionaryTest` 編得過，但還沒有在實機跑過**：2026-12-24 裝到 Galaxy Z Flip 4 時被手機端的安裝驗證擋下（`INSTALL_FAILED_VERIFICATION_FAILURE`），沒有為此改手機的安全設定。
- 替代驗證：從原始碼抽出三句 SQL 原文，配合 `decoder/schemas` 的建表語句，在主機的 SQLite 3 上跑計數、排序、時鐘停住與倒退、破音字、刪除，結果正確；五個 SQL 突變各讓檢查變紅（一次性腳本，沒有放進 repo）。這沒有涵蓋 Room 的開檔、重開後資料還在，也不是 Android 9 的 SQLite 版本。
