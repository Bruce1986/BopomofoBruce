# W2-D2：emoji／顏文字鍵盤（2026-12-24）

## 做了什麼

- `:common` `emoji/`：emoji 表（8 類、每類 64 個）與顏文字表（5 類、每類 12 個）。
- `:keyboards` `emoji/`：`EmojiKeyboards` 把兩張表排成 16 頁 emoji（8×4）與 5 頁顏文字（3×4），每頁都有分類頁籤與控制列；`EmojiActions` 定義按鍵的 `Custom` id 格式。
- 除了 `Keyboards.kt` 一行 KDoc 與 `docs/STATUS.md`，只加檔案；不動 contracts-v1 的任何型別，也不動既有配列。

## 維護者的選擇（未經 owner 確認）

- **插字用 `Custom("insert_text:<文字>")`**：`KeyAction.Character` 只裝得下一個 `Char`。另一個做法是在 `:common` 加新的 `KeyAction` 變體，型別較清楚，但要動凍結契約。
- **只收 Emoji 11 以前的字，不接 emoji2／EmojiCompat**：DEVPLAN 寫「emoji2 + EmojiCompat」。內建字型要多出數 MB（未實測），可下載字型要靠 Google Play 服務連網，和「v1 不打網路」衝突；而 EmojiCompat 屬於畫面層，在 `:ime`，不在本包範圍。
- **分頁而不捲動**：`KeyboardDef` 只有固定的列，分頁讓 `:ime` 不必為 emoji 另寫一種畫面。
- **第一版沒有膚色選擇、最近使用、搜尋。**

## 待辦

- （2026-12-25 完成）入口鍵放在符號頁的「表情」（owner 裁決），`:ime` 已接上換頁與插字。組字中按 emoji 會先送出轉換結果，和 `.com` 送注音原文不同。
- README 的第三方元件還列著 emoji2；owner 確認不接之後再改。
- 顏文字是否有缺字未在實機看過，優先看 `(╥_╥)`、`(╬°Д°)`、`(｡•́︿•̀｡)`、`(╯°□°)╯︵ ┻━┻`（最長，另看會不會被截斷）。
- DEVPLAN 驗收「Pixel 6＋Pixel 4a 顯示正常」：`:ime` 還沒有畫面，未驗證。
- 簡繁轉換不在本包，見 PR #15 的 D1-5。

## 驗證

- 512 個 emoji 以 Perl 5.34 的 Unicode 屬性逐一核對：都有 `Emoji` 屬性、`Present_In` 11.0 以前；預設文字樣式的都帶 U+FE0F，預設 emoji 樣式的都沒帶。
- 七個突變（收太新的 emoji、兩個 emoji 黏在一起、下頁跳兩頁、頁籤指到第 2 頁、返回 id 打錯、鍵面與內容不符、接受空內容）各讓測試紅一次。

## 接進鍵盤（2026-12-25）

- 符號頁控制列加「表情」鍵（空白鍵從 4 格縮成 2.8 格），開 emoji 第一頁；emoji 與顏文字各頁之間切換後，「返回」一次回到符號頁，再一次回到原本的鍵盤。
- 顏文字鍵加寬到和頁籤列一樣寬；超過 9 個字的會縮小字級。
- 實機（Galaxy Z Flip 4、Android 16，adb 操作，測完已還原）：組字中按 emoji 會先送出「拔林車站」再接 emoji；顏文字「不悅」分類的 12 個都沒有缺字，最長的 `(╯°□°)╯︵ ┻━┻` 沒有被切掉；返回兩次回到注音；橫向正常。其他分類的顏文字與 emoji 後面幾頁沒有逐一看過。
