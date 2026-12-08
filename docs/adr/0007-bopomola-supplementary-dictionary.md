# ADR-0007：在 libchewing 內建詞庫之上，加掛一份由善解輸入法詞庫轉出的補充字典

- 日期：2026-12-07
- 狀態：Proposed。owner 裁決、而且 Decision 的「動工前提」成立之前，不開任何實作 PR。依 `docs/adr/README.md` 的流程，本 ADR 要等裁決後改成 Accepted（或 Rejected）才合併。
- 提議者：Bruce
- 相關：[ADR-0001](0001-libchewing-decoder-backend.md)（decoder 用 libchewing；本 ADR 不改這個決定）、[ADR-0006](0006-libchewing-rust-build-pipeline.md)（libchewing v0.12.0 建置管線與字典取得方式，已隨 PR #8 進 main）、[ADR-0005](0005-no-cloud-sync-v1.md)（v1 零網路，所以字典只能隨 APK 內附）
- 轉檔與校準流程：[IMPROVEMENT_PLAN-20261207-0544-bopomola-dict.md](../IMPROVEMENT_PLAN-20261207-0544-bopomola-dict.md)

## Context（背景）

[善解輸入法（BopoMola）](https://github.com/Nanako0129/BopoMola) 是開源注音輸入法（macOS／Windows）。依它的 README：程式碼為 Apache-2.0，詞庫與模型歡迎其他專案採用；依它的 `LICENSES/data.md`：資料多為 CC BY-SA 4.0。它的詞庫收了大量台灣專有名詞與新詞。

2026-12-07 用 libchewing-data v2026.3.22（libchewing v0.12.0 的 data submodule，commit `c44e81ae`，也就是 ADR-0006 實際內附 `tsi.dat` 的來源）的 `dict/chewing/tsi.csv`（160,458 列；檔頭 `dc:identifier` 寫 2025.11.17，沒有隨 release 更新，不能當版本號）逐詞比對善解 `main`（commit `b310201f`）的詞庫：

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

善解的詞幾乎全是 libchewing 沒有的，這是本 ADR 想拿的東西。善解 README 公布的整句正確率（自家 `dev302` 開發集：聊天 95.0%、書面 95.7%）是它整套解碼器的成績；依 README，它每鍵用詞庫與統計模型解碼，停頓時再用小模型重排前 8 名。這些模型**不在本 ADR 範圍內**：libchewing 只有單詞詞頻，搬詞庫不會搬到前後文能力，所以那個正確率不能拿來預期本 ADR 的效果。

讀 vendored libchewing v0.12.0 原始碼確認的事（讀程式碼得到，尚未實機驗證）：

1. `chewing_new3()` 的 `enabled_dicts` 接受逗號分隔的字典清單（`capi/src/io.rs`）。目前 `bpmf_wrapper.c` 傳 `"word.dat,tsi.dat"`。
2. 多份字典合併時取聯集；同一個詞出現在多份字典時，**取最大詞頻**，不是後面蓋前面（`src/dictionary/layered.rs` 的 `Layered::lookup`）。補充字典只能把詞頻往上推，不能往下壓。
3. 整句轉換是最短路徑：每個詞的成本是 $`-\left(\ln(\text{freq} / 10^{9}) + \text{詞長先驗}\right)`$，整句成本是各詞相加。詞長先驗是固定值：2 音節最輕（-0.42），1 音節 -1.52，5 音節以上最重（-4.43、-4.79）。每個區間只保留成本最低的前 10 個詞（`max_phrases_count`）。以上都在 `src/conversion/chewing.rs`。

4. 候選窗的順序**不看詞頻**：合併時依字典在 `enabled_dicts` 裡首次出現的先後排列（`Layered::lookup`），只有開啟 `sort_candidates_by_frequency` 才改依詞頻排（`src/editor/selection/phrase.rs`）。這個選項預設關閉（`src/editor/mod.rs`），`bpmf_wrapper.c` 也沒有打開。所以同讀音時，補充詞在候選窗裡一律排在 libchewing 內建詞之後。詞頻只在整句組字時決定同讀音詞的勝負，同分時排序穩定、內建詞在前。同一份字典內，多字詞依詞頻由高到低排，同詞頻時依 UTF-8 反序（`src/dictionary/trie.rs`），所以「臺南紡織」排在「台南紡織」前面。
5. App 目前**看不到整句組字的結果**：`bpmf_input()` 每次先 `chewing_Reset`，輸入後只讀候選窗，沒有讀整句緩衝 `chewing_buffer_String()`（main 上的 `decoder-native/cmake/src/bpmf_wrapper.c`）。候選窗在游標位於句尾時只列最後一個音節的候選（`phrase.rs` 的 `init`，`forward_select` 的預設行為）。W1-A 的實機紀錄也是如此：輸入「ㄋㄧˇㄏㄠˇ」拿到的是 `[好, 郝, 㚼, 㝀]`，沒有「你好」（`docs/devlog/w1a-decoder-native-20260810-1504.md`）。第一階段的詞全部是 2 音節以上，在這條路徑上一個也出不來。

由第 3 點推論（尚未用評測驗證）：每多切一刀就多付一次 $`\ln(\text{freq} / 10^{9})`$（詞頻在 1～1,000 之間時約 -14 到 -21），遠大於詞長先驗的差距，所以字典裡有整詞時，整詞通常會贏過切開的短詞。加進大量多字詞，斷詞變動的風險預期會大於同長度同音詞之間的詞頻排序。這只比較段數不同的路徑；段數相同、只有切點移動時（例如「我是｜覺得」對「我｜視覺的」，都是 2 段），勝負由詞頻與詞長先驗共同決定。

限制：APK 目標 12 MB 以內（REBUILD-PLAN-SoloEdition 原文為「APK ≤ 12 MB（不含 split data）」；repo 內沒有定義「split data」指什麼，本 ADR 把內附字典算在 12 MB 之內）、v1 零網路、單人維護。APK 這一項目前已經有缺口：ADR-0006 的 K7 補記（2026-09-08）記錄「APK 增量 < 4 MB」的驗收實測沒通過，解法（精簡字典、ABI splits 等）待 owner 裁決。本 ADR 第一階段預估只多約 0.33 MB，是在那個缺口之外再加上去的量。

## Decision（決定）

**提議的方向：在 `word.dat,tsi.dat` 之後加掛一份獨立的補充字典 `bopomola.dat`，內容是從善解詞庫精選、轉檔並重新校準詞頻的詞；不改 libchewing 內建詞庫，也不換掉 libchewing。**

**動工前提**：App 要先有能輸出多音節詞的路徑。依 Context 第 5 點，目前的 `bpmf_input()` 只給最後一個音節的候選，補充字典在 App 裡看不到任何效果。判斷前提成不成立，不靠 PR 編號，看 main 的程式：`decoder-native/cmake/src/bpmf_wrapper.c` 已能把多音節詞交給 App（例如讀整句組字緩衝 `chewing_buffer_String()`，或候選窗列出從詞首開始的多音節候選），而且 App 會把它顯示給使用者，前提才成立。相關的待決事項在 PR #15（撰寫時未合併）的拆包計畫：A1-4 的選項 A「擴 C API 支援整句轉換」會建出這條路徑；B1-6 的選項 B 只是在 `Candidate` 契約補「這個候選吃掉幾個音節」的欄位，是多音節候選的必要條件，本身不構成前提；B1-6 的選項 A「v1 限制一次只組一個音節」若被採用，本 ADR 改為 Rejected，或延到整句路徑落地之後再議。前提成立前，[IMPROVEMENT_PLAN](../IMPROVEMENT_PLAN-20261207-0544-bopomola-dict.md) §7 的步驟一律不動工。另一個時機問題由 owner 決定：要不要等 W3-2 beta 試打出現「缺專有名詞」的實際回饋再做（見替代方案與開放問題）。

具體規則：

1. **獨立檔案**：補充字典自成一份 `.dat`，不併進 `tsi.csv`。libchewing 詞庫是 LGPL-2.1-or-later，善解資料是 CC BY-SA 4.0，分成兩份檔案才不用處理兩種授權混在同一份作品裡的問題。這裡只談字典資料；`libbpmf.so` 靜態連結 libchewing 程式碼的 LGPL 義務是另一件事，見 ADR-0006 的 K1。
2. **只加 libchewing 沒有的詞**：`tsi.csv` 已有的詞（不論讀音）一律跳過。因為合併規則取最大值，收進重疊詞只會單方面抬高詞頻，造成難以追查的回歸。
3. **分階段收詞**：
   - 第一階段：名單層、資訊、網路用語、美妝、迷因（排除 `meme-sources.tsv` 標為 `offensive` 的 28 詞），約 1.2 萬詞。其中讀音能由 `tsi.csv` 常用詞拼出的 2 音節詞（約 540 個）預設不收，例如「視我」會壓過「是我」（IMPROVEMENT_PLAN §3 第 3.6 條）。
   - 第二階段（另開 PR，要先過評測）：醫學、動漫與遊戲。
   - 暫不收：維基詞典與中文維基標題（約 33 萬詞）。罕見詞比例高（例如「一丁丁子」「一一月」），依 Context 的推論，切壞常用句子的風險預期最高（未驗證）。
4. **一律排除的資料**：
   - `overlay-add.tsv` 標籤 `萌典補詞` 的 19,607 列：詞目來自教育部《重編國語辭典修訂本》，授權 CC BY-ND 3.0 臺灣，不准改作；我們的篩選與改詞頻屬於改作。
   - 善解 `eval/` 下所有標 CC BY-ND 的檔案：善解自己標明只能用於評測。
   - 善解的模型檔（`*.sjlm`、`*.sjt3`、`*.sjtl` 等）：本 ADR 不取用模型，詞頻只用詞庫檔本身的分數欄重新校準。
5. **詞頻重新校準**：善解的分數是 log10 機率。直接換算（$`10^{\text{分數}} \times 10^{9}`$）的話，名單層分數中位數 -4.18 會變成約 6.6 萬的詞頻，落在 `tsi.csv` 前 1% 以上（`tsi.csv` 詞頻中位數 10、第 99 百分位 7,617）。轉檔時改以詞包內最高分為錨，依詞包設定上限與斜率重新換算，保住善解原本的分數分級；參數由評測決定，流程見 IMPROVEMENT_PLAN §4。另加一條規則：同讀音時，補充詞的詞頻不高於該讀音 `tsi.csv` 最高詞的詞頻（同分時內建詞在前），不搶既有詞的預設位置；例外逐詞寫理由進 manifest。代價是這些同讀音的補充詞在整句組字裡不會被選上，只能從候選窗手選，而且依 Context 第 4 點排在內建詞之後。依 Context 的推論，單獨輸入一個詞的讀音時，會不會變差主要由第 3 點收哪些詞決定；但整句裡切點移動的情形由詞頻與詞長先驗共同決定，詞頻不是次要的（IMPROVEMENT_PLAN §4、§9）。同讀音規則對讀音在 `tsi.csv` 只有詞頻 0 的詞也適用；補充詞之間同讀音、分數只差 $`10^{-6}`$ 的詞（多半是異體，例如「臺北車站」與「台北車站」，也有不同實體，例如「天成醫院」與「天晟醫院」）不在這條規則內，會改掉整句預設輸出，處理方式列為啟用前必須決定的事（IMPROVEMENT_PLAN §9）。
6. **授權義務**：
   - `bopomola.dat` 與它的來源 CSV 以 CC BY-SA 4.0 公開，兩者都進 repo。這是 ADR-0006「二進位資料不進 git、靠腳本下載」的例外：補充字典沒有上游可以下載，要用 host 端的 `chewing-cli` 自己建，而 ADR-0006 刻意不把這一步放進建置流程；檔案也只有約 0.33 MB（估計）。同一份 CSV 能否逐位元組重建出同一個 `.dat` 尚未實測（IMPROVEMENT_PLAN §9）。
   - CSV 檔頭寫 `# dc:license,CC-BY-SA-4.0` 等 metadata；`chewing-cli init-database` 會把它寫進 `.dat`。
   - App 的開源授權頁列出完整姓名標示，並註明「由善解輸入法詞庫篩選並重新計算詞頻」。
   - App 程式碼維持 Apache-2.0：資料檔只是一起打包，不會讓 App 變成 BY-SA。
7. **啟用條件**：動工前提成立，而且第一階段的評測結果達到 IMPROVEMENT_PLAN §5 的門檻、`.dat` 的重建檢查通過（IMPROVEMENT_PLAN §3 第 9 步），才把 `bopomola.dat` 加進 `enabled_dicts`。沒達到就維持只用 libchewing 內建詞庫。這些條件是必要條件，不是充分條件：§5 的門檻只保證「基準答對的句子沒變錯」與「字典有載入」，不保證有用；要不要啟用由 owner 裁決。§5 報告的「覆蓋增量」（基準打不出、加了才打得出的詞數）量的是覆蓋率，不是需求：依成本公式推算（未實跑）約 7,600 個，幾乎不受校準參數影響，事前就推得出來。詞有沒有人要打，評測量不到，要靠 W3-2 beta 等外部回饋（見開放問題的時機）。

一句話：在「APK 12 MB、零網路、單人維護」的限制下，加掛一份精選補充字典，是不必推翻 ADR-0001 就能補上台灣專有名詞與新詞的做法之一；分開檔案、只加新詞，讓它隨時可以整份拿掉。

## Consequences（後果）

### 正面

- 補上 libchewing 缺的專有名詞與新詞，例如車站、醫院、學校、公司、資訊用語與網路用語。第一階段估計約 0.33 MB（依 `tsi.dat` 每詞約 28 bytes 推算，未實測）。
- 補充字典是獨立檔案：要停用只需從 decoder 的字典清單拿掉一項（傳給 `enabled_dicts` 的字串與缺檔檢查都由這份清單產生，見 [IMPROVEMENT_PLAN](../IMPROVEMENT_PLAN-20261207-0544-bopomola-dict.md) §3 第 9.3 條），不動 libchewing 內建詞庫。
- 字典檔頭與 repo 內的 `NOTICE` 寫明授權與來源，日後要追查不必回頭翻對話紀錄。

### 負面

- **建置管線多一個 host 端工具**：要建出 `.dat` 得跑 `chewing-cli init-database`，ADR-0006 當初刻意避開這一步。緩解：`.dat` 由開發者手動重建後連同雜湊一起進版控，CI 只核對雜湊，不在每次建置時現編（細節見 IMPROVEMENT_PLAN §3）。代價是審查者無法單靠 CI 確認 `.dat` 真的由 CSV 產出，要等確認重建結果穩定後才能補上。
- **斷詞回歸的風險**：見 Context 第 3 點之後的推論。只靠評測集擋，評測集涵蓋不到的句子仍可能變差。
- **詞頻校準是手工調出來的經驗值**：善解的分數本來是給它自己有前後文模型的解碼器用的，換到 libchewing 的單詞模型沒有理論上正確的換算方式。
- **授權負擔變重**：App 授權頁與 repo 的 `NOTICE` 要多列一長串來源。字典檔裡的授權 metadata 只是我們自己的宣告，不會追蹤上游變動；每次同步善解詞庫，都要人工重新核對它的 `LICENSES/data.md`。
- **授權依賴善解的自述**：第一階段來源的授權，只依善解 `LICENSES/data.md`（commit `b310201f`）的聲明，我們沒有獨立驗證它的上游。例如：`overlay-add.tsv` 的讀音依據之一是 CC BY-ND 3.0 臺灣的《國語辭典簡編本》（善解說明只用於決定讀音、原資料不散布）；迷因詞包有來源標為「一個公開網站」；名單層有來自 Muse（Meta 平台）與 Discord 的名稱。manifest 為每列保留來源標籤，善解日後若更正某個來源，可以依標籤整批抽掉。本 ADR 的授權判斷是維護者的理解，不是法律意見。
- **散布管道**：CC BY-SA 4.0 不允許對改作的資料加上限制再散布的技術措施。`bopomola.dat` 以一般 assets 隨 APK 發行、CSV 同時公開在 repo；上架 Google Play 時是否還要注意什麼，留給 W4-D 評估。
- **依賴一個很新的上游**：依 GitHub API，善解的 repo 建立於 2026-11-08（2026-12-07 查詢，本 PR 未附證據）。本 ADR 釘選 commit，不追最新版，同步要另開 PR。

### 開放問題

- 已有詞的新讀音要不要收？第一階段來源裡，詞已在 `tsi.csv` 的只有 37 列（2026-12-07 實算：名單層 22、資訊 11、美妝 1、網路用語 3）。「一」「不」等變調讀音另在善解 `data/lexicon/sandhi-add.tsv`，不在本 ADR 的取檔範圍，列數未清點。第一階段不收，等評測框架建好後另行評估。
- 與個人字典的互動：ADR-0001 規定個人字典（Room）與 libchewing 的結果加權合併，補充字典的詞頻上限會影響個人字典要多大的權重才翻得過去。待 W2-A 的個人字典部分（PR #15 提議拆為 W2-A2，撰寫時未合併）落地後評估，本 ADR 不設計。
- ADR-0006 K7 的 APK 缺口若裁決走「精簡字典」，要一併重評是否仍加掛補充字典。
- 姓名標示的完整文字要放在 `:settings` 的哪個畫面（W2-C 範圍）。
- 時機：要不要等 W3-2 beta 試打出現「缺專有名詞」的實際回饋再動工。目前沒有任何使用者回饋；「8,532 個名稱不在 `tsi.csv`」說的是覆蓋率，不是需求。由 owner 決定。
- 重評條件：(1) 第一階段評測達不到門檻；(2) libchewing 上游自己大量補進同類詞；(3) 善解改變資料授權。任一成立就重開本 ADR。

## Alternatives considered（替代方案）

- **整個換成善解的 Rust 引擎**：程式碼是 Apache-2.0（README）。2026-12-07 用 GitHub API 唯讀查看時，看到核心有 C 介面、除 Windows 系統套件外沒有第三方相依，模型檔（Release 附件）合計約 264 MB；這些本 PR 未附證據，能否編成 Android 版也未實測。沒選：依 README，作者實測引擎記憶體約 380 MB；模型檔大小遠超 APK 12 MB 的目標，零網路又不能事後下載；而且要推翻 ADR-0001／0006，改為依賴一個很新的上游。
- **把善解的詞直接併進 `tsi.csv`**：檔案少一份。沒選：LGPL 與 CC BY-SA 會混在同一份作品裡，日後要停用或更新也很難整份拿掉。
- **全收（約 38 萬詞，估計約 11 MB）**：覆蓋最廣。沒選：罕見詞比例高，依 Context 的推論最可能切壞常用句；約 11 MB 的體積在 APK 已有缺口（ADR-0006 K7）時也不可能放得進去。
- **延到 W3-2 beta 之後，依回饋再決定**：最便宜，也避開「做了沒人需要」的風險。沒直接選：這是時機問題，留給 owner 決定（見開放問題）；本 ADR 先把做法與門檻寫好，回饋出現時可以直接用。
- **隨 APK 附帶但預設關閉，由設定開啟**：風險最低。沒選：照樣付出 APK 體積與授權負擔，而 v1 的設定頁沒有這個開關，要另外加 UI；多數使用者不會去開，等於白帶。
- **只收名單層**：範圍最小的做法之一。沒選：依成本公式推算（未實跑），[IMPROVEMENT_PLAN](../IMPROVEMENT_PLAN-20261207-0544-bopomola-dict.md) §5 約 942 個人工判讀詞裡，名單層就占約 769 個，只收名單層既不會讓碰撞明顯變少，也不能當人工判讀量超過上限時的退路。
- **把這些詞貢獻給 libchewing-data 上游**：最乾淨，大家都受惠。沒選：善解資料多為 CC BY-SA 4.0，libchewing-data 是 LGPL-2.1-or-later，兩者授權多半不相容（維護者的理解，未查證）。
- **不採用，只靠 libchewing 上游與個人字典**：零風險。沒選：善解名單層 8,554 個專有名詞裡有 8,532 個不在 `tsi.csv`；個人字典要使用者一個一個學。不過其中能由內建詞拼出的（例如「信義」＋「房屋」），基準組本來就整句打得出來，依成本公式推算（未實跑），第一階段 11,226 個（詞、讀音）裡約 3,600 個（名單層約 2,800 個，約三分之一）基準已能整句輸出同一字串，基準打不出的約 7,600 個；實際數字以評測工具為準（IMPROVEMENT_PLAN §5）。這也只是覆蓋，不代表需求。
- **改用 McBopomofo（小麥注音）的詞庫**：善解的基底就是它（MIT）。沒選：善解的名單層與詞包是在小麥基底之外另行補進的詞（依善解 `LICENSES/data.md`），只用小麥基底就拿不到這些詞；本 PR 沒有拿 `mcbpmf-data.txt` 與 `tsi.csv` 比對。不過授權比 BY-SA 單純，第二階段如果碰到授權問題，可以回頭評估。

## References

- 善解輸入法：<https://github.com/Nanako0129/BopoMola>（本 ADR 依據 commit `b310201fa2c3395e9a5d63eb7ac32b8faf3c872b`）
- 善解資料授權清單：<https://github.com/Nanako0129/BopoMola/blob/b310201fa2c3395e9a5d63eb7ac32b8faf3c872b/LICENSES/data.md>
- libchewing-data v2026.3.22（commit `c44e81aef24b06f1509f19e1be54c99812d0c43f`）：`dict/chewing/tsi.csv`（比對基準）
- libchewing v0.12.0（commit `05ae6bcb9309c466a1b32d69c146bc583be04747`）：`capi/src/io.rs`（`chewing_new3`）、`src/dictionary/layered.rs`（多字典合併）、`src/conversion/chewing.rs`（評分、詞長先驗、`max_phrases_count` 與最短路徑）、`tools/src/init_database.rs`（建字典工具的輸入格式）
- CC BY-SA 4.0：<https://creativecommons.org/licenses/by-sa/4.0/legalcode>；CC BY-ND 3.0 臺灣：<https://creativecommons.org/licenses/by-nd/3.0/tw/legalcode>
- [REBUILD-PLAN-SoloEdition](../REBUILD-PLAN-SoloEdition-20260530-1325.md)（APK ≤ 12 MB，不含 split data）
- 善解 README：<https://github.com/Nanako0129/BopoMola/blob/b310201fa2c3395e9a5d63eb7ac32b8faf3c872b/README.md>（授權、採用說明、dev302 正確率、記憶體數字）
