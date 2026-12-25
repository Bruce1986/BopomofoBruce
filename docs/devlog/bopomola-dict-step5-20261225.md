# 善解補充字典第 5 步：接進測試版（2026-12-25）

owner 2026-12-25 裁決「先只放測試版」。只有 debug 版會打包並載入 `bopomola.dat`，release 版完全不含。

## 做了什麼

- `bpmf_init()` 多一個參數：要載入的字典清單（逗號分隔）。清單裡任何一個檔不存在就初始化失敗；libchewing 自己只會記一行 log 然後少載一份。
- 要不要放補充字典只在 `decoder-native/build.gradle.kts` 的 `supplementBuildTypes` 決定；打包、`CHEWING_DICTIONARIES`（檢查檔案、傳給 C）與快取目錄名都由它產生（計畫 §3 第 9.3 條）。沒列到的 build type 一律沒有。
- 字典放在獨立的產生目錄打包，和下載的 `word.dat`、`tsi.dat` 分開；`NOTICE` 一起放進 APK 的 `assets/licenses/`。
- 解壓目錄名帶字典雜湊，重新校準後已安裝的裝置會換新。
- CI 檢查 debug APK 裡的字典等於 `manifest.json` 記的那一份、有授權聲明，而且 release 打包的 assets 裡沒有這兩個檔。

## 和計畫不同的地方

- 計畫把「App 授權頁」（第 6 步）列為這一步的前提。測試版先用打包進 APK 的 `NOTICE` 代替；**正式啟用前仍要有授權頁，而且要符合 ADR-0007 Decision 第 7 點：「動工前提之二」成立，或移出「干擾常用詞串」整類並重跑門檻。**

## 驗證

- 主機測試（ASan＋UBSan）：清單是 NULL、空字串、有空名稱、帶路徑、少一個檔、檔名多字或少字，都會拒絕。
- 11,078 個補充詞的讀音，評測路徑與 `bpmf_input()` 第一候選完全相同。
- 建出 debug 與 release 兩個 APK：字典與 `NOTICE` 只在 debug。
- 實機（Galaxy Z Flip 4、Android 16，adb 操作，測完已還原）：
  - 「拔林車站」（只有補充字典才有）是第一候選。
  - ㄇㄟˊ ㄒㄧㄣ ㄨㄣˊ 第一次的預設是「梅心聞」；選「沒」再選「新聞」之後，結束 App 的行程再打，預設變成「沒新聞」。這是單獨輸入同一讀音時的結果；夾在更長的句子裡仍由 libchewing 決定。**ADR-0007「動工前提之二」成不成立，要由 owner 裁決**：它要求的紙上判斷沒有做，W2-A2、W2-A4 的 devlog 也都寫還沒滿足。

## 還沒做

- 裝置測試 `theSupplementDictionaryIsLoaded` 已寫、編得過，但沒有跑過：Flip 4 拒裝測試專用 App。上面的實機結果是手動操作。
- 計畫要求的反向檢查（清單拿掉字典、檔案留著，測試要變紅）沒有在實機做；主機測試只涵蓋清單本身。
- 抽 20 句對照主機與實機。
- Pixel 錄影。
- release APK 未壓縮前很大，和這支無關（ADR-0006 K7 的既有缺口）。

## 獨立審查（Claude 子代理，一輪）

3 medium、6 low，都已處理。最重要的一條：Gradle 設定快取原本沒有追蹤 `manifest.json`，重新校準後快取目錄名不變，裝置會一直用舊字典；修正後實測改 manifest 會重新產生目錄名。
