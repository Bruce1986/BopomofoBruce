# W2-A5：密碼欄與無痕模式不寫個人字典（2026-12-25）

疊在 W2-A4（#23）上。個人字典接進 App 之前必須先有的保護；**App 目前還沒有鍵盤服務，這裡只提供判斷與開關，還沒有人呼叫。**（2026-12-27 補：#33 已接上。）

## 做了什麼

- `:ime` 的 `EditorInfo.allowsPersonalizedLearning()`：判斷目前欄位可不可以留下紀錄。
- `PersonalizedZhuyinDecoder` 多一個必填參數 `mayLearn`，每次選字都問；回 false 時不寫磁碟，學過的詞照樣列在候選裡。沒有預設值，忘了接會編譯不過。

## 維護者的選擇（未經 owner 確認）

- 不學的欄位除了密碼與 `IME_FLAG_NO_PERSONALIZED_LEARNING`，還包括 `TYPE_TEXT_FLAG_NO_SUGGESTIONS` 與沒有說明類型的欄位（例如終端機）。代價是有些 App 的一般欄位也這樣標，在那裡改過的字不會記住。
- 在不可學習的欄位仍會列出學過的詞，只是不新增紀錄。

## 還沒做到

- W2-B2 的鍵盤服務要在 `onStartInput` 記下 `EditorInfo`，並把 `mayLearn` 接上。（#33 已做。）
- 沒有「清除個人字典」的入口（W2-C 設定頁）。

## 驗證

- `:decoder`、`:ime` 單元測試與 `ktfmtCheck` 通過。欄位類型的測試用 Android 的數值，不用同一份常數。
- 12 個突變有 11 個變紅。沒變紅的是「不可學習時保留分段選字的記錄」：下一段注音一定比較短，照樣會被清掉，行為相同。
- 實機沒有跑。
