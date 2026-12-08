# ADR-0007：在 libchewing 內建詞庫之上，加掛一份由善解輸入法詞庫轉出的補充字典

- 日期：2026-12-07
- 狀態：Proposed
- 提議者：Bruce
- 相關：[ADR-0001](0001-libchewing-decoder-backend.md)（decoder 用 libchewing；本 ADR 不改這個決定）、ADR-0006（libchewing v0.12.0 建置管線，隨 PR #8 於 2026-12-07 合併進 main，`dcad58b`）、[ADR-0005](0005-no-cloud-sync-v1.md)（v1 零網路，所以字典只能隨 APK 內附）
- 轉檔與校準流程：[IMPROVEMENT_PLAN-20261207-0544-bopomola-dict.md](../IMPROVEMENT_PLAN-20261207-0544-bopomola-dict.md)

## Context（背景）

[善解輸入法（BopoMola）](https://github.com/Nanako0129/BopoMola) 是 2026-11 出現的開源注音輸入法（macOS／Windows，程式 Apache-2.0，資料多為 CC BY-SA 4.0）。它的詞庫收了大量台灣專有名詞與新詞，作者在 README 表示歡迎其他專案採用。

2026-12-07 用 libchewing v0.12.0（commit `05ae6bcb`）所釘的 data submodule（commit `c44e81ae`，見 ADR-0006；`tsi.csv` 的 `dc:identifier` 為 2025.11.17，160,458 列）逐詞比對善解 `main`（commit `b310201f`）的詞庫：

| 善解詞庫 | 列數 | `tsi.csv` 沒有的詞 |
|---|---|---|
| `names-add.tsv`（車站、醫院、學校、公司等專有名詞） | 8,554 | 8,532 |
| `it-add.tsv`（資訊與 AI） | 1,021 | 1,010 |
| `overlay-add.tsv` 標籤 `slang`（網路用語） | 1,563 | 1,560 |
| `beauty-add.tsv`（美妝與保養） | 539 | 538 |
| `meme-add.tsv`（迷因） | 156 | 156 |
| `medical-add.tsv`（醫學與藥品） | 1,222 | 1,221 |
| `acg-add.tsv`（動漫與遊戲） | 45,016 | 44,983 |
| `overlay-add.tsv` 標籤 `wikt`（維基詞典標題） | 262,663 | 257,802 |
| `overlay-add.tsv` 標籤 `zhwiki`（中文維基標題） | 71,264 | 71,092 |

善解的詞幾乎全是 libchewing 沒有的，這是本 ADR 想拿的東西。善解「整句正確率約 95%」靠的是它自己的 n-gram 與小模型重排（模型檔合計約 264 MB），**那部分不在本 ADR 範圍內**：libchewing 只有單詞詞頻，搬詞庫不會搬到前後文能力。

讀 vendored libchewing v0.12.0 原始碼確認的三件事（讀程式碼得到，尚未實機驗證）：

1. `chewing_new3()` 的 `enabled_dicts` 接受逗號分隔的字典清單（`capi/src/io.rs`）。目前 `bpmf_wrapper.c` 傳 `"word.dat,tsi.dat"`。
2. 多份字典合併時取聯集；同一個詞出現在多份字典時，**取最大詞頻**，不是後面蓋前面（`src/dictionary/layered.rs` 的 `Layered::lookup`）。補充字典只能把詞頻往上推，不能往下壓。
3. 整句轉換是最短路徑：每個詞的成本是 $-(\ln(\text{freq} / 10^9) + \text{詞長先驗})$，整句成本是各詞相加（`src/conversion/chewing.rs`）。每多切一刀就多付一個詞的成本，所以**長詞很容易贏過切開的短詞**。加進大量多字詞，影響最大的是斷詞，其次才是同長度同音詞之間的詞頻排序。

限制：APK 目標 12 MB 以內（REBUILD-PLAN-SoloEdition）、v1 零網路、單人維護。

## Decision（決定）

**在 `word.dat,tsi.dat` 之後加掛一份獨立的補充字典 `bopomola.dat`，內容是從善解詞庫精選、轉檔並重新校準詞頻的詞；不改 libchewing 內建詞庫，也不換掉 libchewing。**

具體規則：

1. **獨立檔案**：補充字典自成一份 `.dat`，不併進 `tsi.csv`。libchewing 詞庫是 LGPL-2.1-or-later，善解資料是 CC BY-SA 4.0，分成兩份檔案才不用處理兩種授權混在同一份作品裡的問題。
2. **只加 libchewing 沒有的詞**：`tsi.csv` 已有的詞（不論讀音）一律跳過。因為合併規則取最大值，收進重疊詞只會單方面抬高詞頻，造成難以追查的回歸。
3. **分階段收詞**：
   - 第一階段：名單層、資訊、網路用語、美妝、迷因（排除 `meme-sources.tsv` 標為 `offensive` 的 28 詞），約 1.2 萬詞。
   - 第二階段（另開 PR，要先過評測）：醫學、動漫與遊戲。
   - 暫不收：維基詞典與中文維基標題（約 33 萬詞）。罕見詞比例高（例如「一丁丁子」「一一月」），依 Context 第 3 點的路徑成本，最可能把常用句子切壞。
4. **一律排除的資料**：
   - `overlay-add.tsv` 標籤 `萌典補詞` 的 19,607 列：詞目來自教育部《重編國語辭典修訂本》，授權 CC BY-ND 3.0 臺灣，不准改作；我們的篩選與改詞頻屬於改作。
   - 善解 `eval/` 下所有標 CC BY-ND 的檔案：善解自己標明只能用於評測。
   - 善解的模型檔（`*.sjlm`、`*.sjt3`、`*.sjtl` 等）：本 ADR 不取用模型，詞頻只用詞庫檔本身的分數欄重新校準。
5. **詞頻重新校準**：善解的分數是 log10 機率。直接換算（$10^{\text{分數}} \times 10^9$）的話，名單層分數中位數 -4.18 會變成約 6.6 萬的詞頻，落在 `tsi.csv` 前 1% 以上（`tsi.csv` 詞頻中位數 10、第 99 百分位 7,617）。轉檔時依詞包設定位移與上限，數值由評測決定，流程見 IMPROVEMENT_PLAN。
6. **授權義務**：
   - `bopomola.dat` 與它的來源 CSV 以 CC BY-SA 4.0 公開，CSV 進 repo，`.dat` 由腳本建出（同一份 CSV 能否建出逐位元相同的 `.dat` 還沒實測，見 IMPROVEMENT_PLAN §9）。
   - CSV 檔頭寫 `# dc:license,CC-BY-SA-4.0` 等 metadata；`chewing-cli init-database` 會把它寫進 `.dat`。
   - App 的開源授權頁列出完整姓名標示，並註明「由善解輸入法詞庫篩選並重新計算詞頻」。
   - App 程式碼維持 Apache-2.0：資料檔只是一起打包，不會讓 App 變成 BY-SA。
7. **啟用條件**：第一階段的評測結果達到 IMPROVEMENT_PLAN §5 的門檻，才把 `bopomola.dat` 加進 `enabled_dicts`。沒達到就維持只用 libchewing 內建詞庫。

一句話：在「APK 12 MB、零網路、單人維護」的限制下，加掛一份精選補充字典，是唯一不必推翻 ADR-0001 就能補上台灣專有名詞與新詞的做法；分開檔案、只加新詞，讓它隨時可以整份拿掉。

## Consequences（後果）

### 正面

- 補上 libchewing 缺的專有名詞與新詞，例如車站、醫院、學校、公司、資訊用語與網路用語。第一階段估計約 0.33 MB（依 `tsi.dat` 每詞約 28 bytes 推算，未實測）。
- 補充字典是獨立檔案：要停用只需從 `enabled_dicts` 拿掉，不動 libchewing 內建詞庫，也不改 decoder 程式邏輯。
- 字典檔裡就記著授權 metadata，授權追蹤不靠人記。

### 負面

- **建置管線多一個 host 端工具**：要建出 `.dat` 得跑 `chewing-cli init-database`，ADR-0006 當初刻意避開這一步。緩解：`.dat` 由開發者手動重建後連同雜湊一起進版控，CI 只核對雜湊，不在每次建置時現編（細節見 IMPROVEMENT_PLAN §3）。
- **斷詞回歸的風險**：見 Context 第 3 點。只靠評測集擋，評測集涵蓋不到的句子仍可能變差。
- **詞頻校準是手工調出來的經驗值**：善解的分數本來是給它自己有前後文模型的解碼器用的，換到 libchewing 的單詞模型沒有理論上正確的換算方式。
- **授權負擔變重**：App 授權頁要多列一長串來源。每次同步善解詞庫，都要重新核對它的 `LICENSES/data.md` 有沒有新增授權不相容的來源。
- **依賴一個很新的上游**：善解 2026-11-08 才開 repo，單人維護、更新頻繁。本 ADR 釘選 commit，不追最新版，同步要另開 PR。

### 開放問題

- 已有詞的新讀音（例如「一」「不」的變調讀音，約 400 列）要不要收？第一階段不收，等評測框架建好後另行評估。
- 姓名標示的完整文字要放在 `:settings` 的哪個畫面（W2-C 範圍）。
- 重評條件：(1) 第一階段評測達不到門檻；(2) libchewing 上游自己大量補進同類詞；(3) 善解改變資料授權。任一成立就重開本 ADR。

## Alternatives considered（替代方案）

- **整個換成善解的 Rust 引擎**：核心是 Apache-2.0，有 C 介面，除了 Windows 系統套件外沒有第三方相依，技術上可能接得起來（未實測能否編成 Android 版）。沒選：模型檔約 264 MB、作者實測記憶體約 380 MB，遠超 APK 12 MB 的目標，零網路又不能事後下載；而且要推翻 ADR-0001／0006，改為依賴一個才一個月大的上游。
- **把善解的詞直接併進 `tsi.csv`**：檔案少一份。沒選：LGPL 與 CC BY-SA 會混在同一份作品裡，日後要停用或更新也很難整份拿掉。
- **全收（約 38 萬詞，估計約 11 MB）**：覆蓋最廣。沒選：幾乎吃光 APK 預算，而且罕見詞會依上面的路徑成本切壞常用句。
- **不採用，只靠 libchewing 上游與個人字典**：零風險。沒選：善解名單層 8,554 個專有名詞裡有 8,532 個不在 `tsi.csv`；個人字典要使用者一個一個學，新裝好的 App 遇到這些詞只能靠逐字選。
- **改用 McBopomofo（小麥注音）的詞庫**：善解的基底就是它（MIT）。沒選：它缺的正是善解在名單層與詞包補上的那些詞；不過授權比 BY-SA 單純，第二階段如果碰到授權問題，可以回頭評估。

## References

- 善解輸入法：<https://github.com/Nanako0129/BopoMola>（本 ADR 依據 commit `b310201fa2c3395e9a5d63eb7ac32b8faf3c872b`）
- 善解資料授權清單：<https://github.com/Nanako0129/BopoMola/blob/b310201fa2c3395e9a5d63eb7ac32b8faf3c872b/LICENSES/data.md>
- libchewing v0.12.0（commit `05ae6bcb9309c466a1b32d69c146bc583be04747`）：`capi/src/io.rs`（`chewing_new3`）、`src/dictionary/layered.rs`（多字典合併）、`src/conversion/chewing.rs`（評分與最短路徑）、`tools/src/init_database.rs`（建字典工具的輸入格式）
- CC BY-SA 4.0：<https://creativecommons.org/licenses/by-sa/4.0/legalcode>；CC BY-ND 3.0 臺灣：<https://creativecommons.org/licenses/by-nd/3.0/tw/legalcode>
- [REBUILD-PLAN-SoloEdition](../REBUILD-PLAN-SoloEdition-20260530-1325.md)（APK ≤ 12 MB）
