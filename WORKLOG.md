# WORKLOG — BopomofoBruce

> 每次工作 session 收尾時 append 一節（最新在上）。開工前先讀最近幾節＋[docs/STATUS.md](docs/STATUS.md)。
> 本檔 2026-08-07 補建；06-20 前的細節重建自 git log 與 PR 記錄。

---

## 2026-12-07 — W1-A #8 收尾：四條未回覆的 Gemini 意見（Claude Code）

- **T11 已修**（`bpmf_wrapper.c`）：候選串接改用 `joined_len` 累計，不再每圈 `strlen(joined)`。
  驗證：host 版 `libchewing_capi`＋v2026.3.22 字典＋ASan/UBSan，新舊 wrapper 對 36,155 筆輸入
  輸出逐位元組相同；四種突變各有約 2,800～2,950 行不同。**CI 沒有守這段 C 的行為**
  （只編譯；instrumented test 不在 CI 跑，本次也沒有 adb 裝置）。
- **T2 已修**（`decoder-native/build.gradle.kts`）：重複的 `tasks.matching` 合併。驗證：init script
  傾印全部 284 個任務的 dependsOn，前後 50 列相同；拿掉一個依賴的突變有 11 列不同。
  CI 也沒有守接線本身（只有 APK 內字典檔的結果檢查）。
- **T3 已修**：ADR-0006 Consequences 下三個粗體假標題改 `###`。ADR-0001～0005 與
  `docs/adr/template.md` 仍是粗體寫法，未處理（後續項）。
- **T7 不成立、未改程式**：Gemini 說 `ensureChewingDataDir` 宣告整個目錄為輸出會讓 Gradle
  清掉字典檔。實測：字典檔寫入後該任務仍是 UP-TO-DATE，`--rerun-tasks` 強制執行後 inode 也不變；
  反事實（讓任務自己清空目錄）會變紅。Gradle 8.10.2 位元組碼：只有 `ExecutionBehavior.INCREMENTAL`
  的任務在非增量執行時才清輸出，`doLast` 任務不會。
- GGR 6 輪＋Codex 2 次收斂（R5、R6 連續乾淨）；途中修了 3 處接線註解的不實描述。
- Gemini 對 `f174046` 再提一條（已修）：`extractChewingData()` 在 copyTo 拋例外時會留下寫到一半的
  `.tmp`。改成 copy＋rename 包同一個 try、任何例外都先盡力刪 `.tmp` 再重拋原例外；新測試用
  `assertSame` 守「同一個例外物件原樣拋出」。四種突變（改回舊實作、吞例外、包裝例外、同訊息新例外）
  都會讓新測試變紅。`:decoder-native` 單元測試 20 → 21。GGR G1～G4 收斂（G3、G4 連續乾淨）；
  Codex 只在 G1 跑過，G3 那次撞到額度上限沒跑成。
- Gemini 對 `30292c5` 再提一條（已修）：Windows 不解析 shebang，`fetchChewingData` 直接執行腳本預期會失敗。
  `os.name` 以 `Windows` 開頭時改用 `bash scripts/fetch_chewing_data.sh`；macOS 上指令列改動前後相同，
  一次性 JVM 加 `-Dos.name="Windows 11"` 時換成 bash 版本。**Windows 分支沒有在 Windows 主機上跑過**；
  開了 WSL 時 `bash` 多半解析成 System32 的 WSL 啟動器（推論），ADR-0006 已同步改寫。GGR W1～W5 收斂
  （W4、W5 連續乾淨），沒有跑 Codex（額度用完，12-12 才恢復）。
- 既有、未處理：lint 樣式 `contains("Lint", ignoreCase = true)` 也比對到
  `buildKotlinToolingMetadata`（"Kot**linT**ooling"），讓它多掛 `fetchChewingData`；
  `connectedDebugAndroidTest --dry-run` 在 configuration cache 下序列化失敗（AGP，要加
  `--no-configuration-cache`）。

## 2026-12-07 — ADR-0007 草稿：加掛善解輸入法補充字典（Claude Code）

- 起因：網友分享的開源注音輸入法「善解（BopoMola）」。用 GitHub API 唯讀看過它的 README、資料授權清單、Rust 相依清單、發佈流程設定，以及原始碼裡連網與執行外部程式的位置（關鍵字搜尋，不是逐行讀完），沒看到異常；沒有下載或執行它的安裝檔、模型檔與任何程式。本 ADR 只取它的詞庫 TSV，不涉及程式與模型。
- 新增 `docs/adr/0007-bopomola-supplementary-dictionary.md`（Proposed）與 `docs/IMPROVEMENT_PLAN-20261207-0544-bopomola-dict.md`（轉檔、詞頻校準、評測門檻）。只有文件，沒有程式碼。
- 實測數字（2026-12-07 量測，用 awk 以「詞」欄比對；版本：善解 commit `b310201f`、libchewing-data v2026.3.22（commit `c44e81ae`）的 `tsi.csv`）：
  - 善解名單層 8,554 詞裡有 8,532 個不在 libchewing `tsi.csv`。
  - 第一階段（名單層、資訊、網路用語、美妝、迷因）約 1.2 萬詞。這是各來源逐列比對後的加總；2026-12-08 依 IMPROVEMENT_PLAN §3 的過濾重算（套到第 3.5 條為止），是 11,766 個（詞、讀音），跨來源重複為 0。
- 讀 libchewing v0.12.0 原始碼確認（未實機驗證）：
  - 多字典合併時，同一個詞取**最大詞頻**，不是後面蓋前面。對話中一度說錯，已更正。
  - 整句轉換是各詞成本相加的最短路徑。
- 推論（未用評測驗證）：每多切一個詞就多付一次詞頻成本，所以加詞最大的風險預期是斷詞回歸，而不是詞頻排序。
- 授權重點：
  - 補充字典獨立成檔，以 CC BY-SA 4.0 公開。
  - `萌典補詞`（CC BY-ND 3.0 臺灣）一律排除。
  - App 程式碼維持 Apache-2.0。
- 更正：開工時本機 main 停在 `9442d90`，一度誤以為 W1 停在 8 月。2026-12-07 05:40（UTC+8）`git fetch` 後看到：origin/main 在 `df8d83a`（#13），W1-A／B 的 PR #8／#9 仍開著。
- 下一步：等 owner 裁決 ADR-0007（見 IMPROVEMENT_PLAN §7）。
- 2026-12-08 補記：PR #8 已合併進 main（`dcad58b`），本分支已 merge main；PR #17 跑了 GGR 審查並修正 ADR 與計畫，修正內容見 PR #17 的 commit。
- 2026-12-08 GGR 第 4 輪查到的關鍵事實（讀 main 的 `decoder-native/cmake/src/bpmf_wrapper.c`、`docs/devlog/w1a-decoder-native-20260810-1504.md` 與 libchewing 原始碼確認）：
  - `bpmf_input()` 只讀最後一個音節的候選窗，沒有讀整句緩衝。以目前的 wrapper，補充字典的多字詞在 App 裡看不到效果。ADR-0007 因此加上「動工前提」：要等 App 有多音節輸出路徑，判斷方式是看 main 上的 `bpmf_wrapper.c`。相關待決事項是 PR #15 的 A1-4／B1-6；第 4 輪曾把 B1-6 的選項 B 誤寫成「候選窗列出多音節候選」，第 7 輪對照 PR #15 原文更正：它只是 `Candidate` 契約補欄位，本身不構成前提。
  - 候選窗的排序依字典載入順序，不依詞頻（`sort_candidates_by_frequency` 預設關閉），同讀音的補充詞一律排在內建詞之後。
- 2026-12-08 GGR 共跑 18 輪，第 17、18 輪連續兩輪複驗後沒有成立的意見，判定收斂；13 個審查視角都至少有一輪乾淨。Codex 因額度用完（到 2026-12-12）全程沒有參與，只用 Claude。第 5 輪起同時處理 Gemini 第二次審查的 3 條。第 5 輪以後改動較大的結論：
  - 同讀音、分數只差 $`10^{-6}`$ 的補充詞（多為臺／台異體，也有不同實體），換算後同詞頻，libchewing 同分時依 UTF-8 反序、最短路徑保留先推入者，整句預設輸出會被改掉（讀原始碼確認，未實機驗證）；列為啟用前必須決定的事。
  - 段數相同、只有切點移動的路徑，勝負由詞頻與詞長先驗共同決定，碰撞差異測試看不到，只有回歸集抓得到。
  - 啟用門檻是必要條件、不是充分條件。評測報告的「覆蓋增量」量的是覆蓋率不是需求；依成本公式推算（審查子代理推算、驗證子代理重跑，未實跑 libchewing）約 7,600 個，另約 3,600 個基準組本來就整句打得出。
  - 人工判讀清單依同一公式推算約 942 個（名單層約 769），超過上限 300，owner 要在 §7 第 3 步先決定怎麼收緊。（12-10 已改為不判讀，見下一條。）
- 2026-12-10 owner 裁決：「干擾常用詞串」類（原人工判讀清單）照收、不逐詞判讀，詞頻設為下限 1，使用者撞到時改字一次、由個人學習記住。ADR-0007 因此加上「動工前提之二」：個人學習要能改變整句組字。讀 libchewing v0.12.0 原始碼確認（未實機驗證）：新學的詞詞頻＝同讀音最高詞頻加 10，一定贏過補充詞；但送出時的自動學詞是把每個詞段原樣學進去、再把連續單字合併成一詞，使用者只改第一個字時學不到整段，所以 W2-A 要自己把整段寫進使用者詞庫（例如 `chewing_userphrase_add`）；使用者沒發現就送出「梅心聞」時，它本身會被學成詞頻 11。ADR-0001 的「候選層加權合併」滿足不了這一條，要不要開新 ADR 或改 DEVPLAN 由 owner 決定。目前 App 傳 NULL userpath，libchewing 只掛記憶體內的使用者詞庫，學到的詞重啟就消失。另依成本公式推算（未實跑）：「梅心聞」詞頻 1 仍以較低的成本（約 $`22.18`$ 對 $`22.24`$）贏過「沒」＋「新聞」，詞頻 1 擋不住干擾。同讀音異體改由門檻 2 擋、不交給個人學習，是維護者的設計，不是這次 owner 裁決的內容。
- 2026-12-10 GGR 第 24 輪發現門檻 2 原本只抓「兩個字形都在補充字典」的情況：補充字典只收「臺」字版（如「臺北站」「臺中車站」）、基準組本來就拼得出「台」字版的詞抓不到。依成本公式推算（審查子代理推算、驗證子代理重跑，未實跑 libchewing）有 144 個，其中 137 個在詞頻 1 之下就會被換掉字形。owner 裁決擋下來：§5 比對時把台、臺視為同一字，這類詞列進門檻 2、預設移出（只差字形，移出不減少覆蓋）。第 24 輪也更正一處誤述：只收名單層壓不下來，但「不收名單層（剩約 173 個）」等做法壓得下來；owner 裁決照收時的理由沒有記錄（「保留名單層覆蓋」是維護者的理解，未經 owner 確認）。第 27 輪一度把週／周等其他字形異體也比照台／臺辦理；第 28 輪發現週／周有反例（補充字典收「週經文」，基準逐字拼出「周經文」，哪個字形為正未查證；審查子代理依成本公式推算，未實跑），收回：只有台、臺視為同一字，週／周只報告數量交 owner 決定。
- 2026-12-10 Gemini 對 `aca6515` 之後的幾輪 review：LaTeX 格式（負數、加法、≤／<、log10、變數 k、7,617）採納；兩輪誤報（建議的寫法與檔案現況相同、主張 $`…`$ 會變成 code span）附 GitHub Markdown API 實測回覆不採納；計畫 §3 第 9 步與 §5 評測工具的四條實質意見採納（Gradle 只宣告單檔輸出並依附所有 `*Assets` task、字典清單只准一份、評測共用 context 加新建 context 抽查）。`8c8d577` 回 no feedback。
- 2026-12-10 依 owner 先前「先定 942，再 Accepted 合併」的裁決，ADR-0007 狀態改為 Accepted，README「目前已決定」加一行。Accepted 的是方向與決策規則；動工前提、動工前提之二、啟用裁決仍照 Decision。
- 2026-12-11 owner 裁決：週／周比照台／臺，§5 比對時視為同一字，只收一個字形、基準拼得出另一個字形的詞（例如「周邊電源」「週經文」）列進門檻 2、預設移出。裁決前已說明「週經文」這個反例（基準拼出「周經文」，哪個字形為正未查證）。ADR-0007 已 Accepted 不再修改，後果段「週／周不比照」那句改由 IMPROVEMENT_PLAN §5「碰撞差異測試」與 §9 註明以計畫為準，docs/adr/README.md 的 ADR-0007 那行也加註指向計畫。受影響的詞數依成本公式近似推算（未實跑）約 3 個（周邊電源、軌道周期、週經文），正式數字由 §7 第 3、4 步實算。同一批改動另有維護者新增、未經 owner 裁決的設計：§5 的門檻 2 對照、正規化函式單元測試、毒藥字典加只差台／臺與週／周的假詞與門檻 1 比對函式測試、專名字形風險段（第 4 步另列名單層的詞），以及 §7 第 4 步與 §9 的「門檻 2 之前先套用 §9」順序。

## 2026-11-20 — W2 開工：A1／B1／D1 三包＋前置裁決文件（Claude Code，互動 session＋子代理）

- 子代理在 worktree 平行實作三包，各自再跑本機 GGR fix-loop＋Codex，lead 重跑 CI 檢查後推送：
  - W2-D1 `:common` 全形／半形與注音 normalize → #12（GGR 11 輪收斂；之後排程班依 Gemini 意見改常數寫法）。
  - W2-B1 `:ime` processor chain → 拆成 #13（dispatcher）＋#14（預設 processor，疊在 #13 上）。GGR 12 輪未收斂，延長後第 16、17 輪連續零 finding；拆分後補兩條斷言，讓 #13 單獨也能抓到兩個原本只靠上層測試的突變。
  - W2-A1 `:decoder` JNI binding → #16（疊在 #8 上；GGR 12 輪收斂）。`libbpmf_jni.so` 以 `dlopen` 取 `libbpmf.so` 的四個函式，decoder-native 一行不改；**未在實機驗證**。
- #15：W2 前置待裁決事項（language_toggle 目的地、toggle 單／雙向、Custom id、主題 shapes/typography、驗收改寫、各包回報的契約缺口）。最關鍵的是 B1-8：注音配列沒有一聲鍵，而空白鍵目前是「上屏候選」。
- review 意見 112 列已入 llm_workspace 語料（`claude-corpus-20261120-BopomofoBruce12-16.jsonl`、`codex-corpus-20261120-BopomofoBruce12-16.jsonl`）。
- 教訓：
  - `gh pr list` 預設的時間是建立時間，不是合併時間——曾據此把 #10 合併日寫成 09-07（實為 09-16），排程班更正。
  - 互動 session 直接留 `/gemini review` 會繞過 `gemini_gate.py` 的全體每日額度，事後已補記 ledger；之後一律走 gate。
- 下一步：等 owner 裁決 #15，再開 W2-B2／B3；W2-A2（Room 個人字典）不受裁決影響、可先開；有實機時先跑 #8／#16 的 `connectedDebugAndroidTest`。

---

## 2026-09-13 — W1-C #10 排程深審班（Claude Code）

- 兩條既有測試只掃短按、沒掃長按，已改用 `reachableChars()`：
  `symbol keyboard characters are all full-width`（medium——本 PR 自己就給符號鍵盤加了
  一個 longPress，等於替它要擋的半形偷渡開了一條看不到的路）與
  `url keyboard has slash, dot and a dedicated dot-com custom action`（low，防未來的假紅）。
  兩條都做了 A/B：修正後紅／修正前綠，以及修正後綠／修正前假紅。
- 複驗無問題：注音 37 符號＋4 聲調兩份配列齊全無重複、八份配列無重複鍵、空白鍵標籤
  一致、KDoc 列寬總和吻合、無恆真或自我印證斷言、空配列退化點已有守門。
- 跨模組介面（W1-A／W1-B）**現階段無從查證**——`:decoder`／`:theme` 仍是 Placeholder，
  沒有任何 consumer 引用 `Keyboards.*`。等真實 JNI 綁定落地後補 smoke test。
- 第 2 輪（對抗性）找到**第四個**「規則本身不完備、靠現有鍵盤組合湊巧遮住」：
  `ReturnPathCoverageTest.destinationsOf()` 的寫死 `when` 與權威清單
  `Keyboards.PAGE_SWITCH_CUSTOM_IDS` 沒有互相核對，新登記的切頁 id 會被
  `else -> emptyList()` 靜靜吞掉。完整情境實測（登記＋掛鍵＋補 label 表，指向確定沒有
  返回路徑的 `phone_dialpad`）：加哨兵後 FAILED、加之前 BUILD SUCCESSFUL。已補哨兵
  `every registered page-switch custom id has a destination in destinationsOf`（46 → 47 tests）。
- `reachableChars()` 只認 `KeyAction.Character`，而 `Custom` 已有插入半形文字的先例
  （AM／PM）——id 到文字的對應表在 `:ime`、本模組修不了，已在 KDoc 寫明它不是
  「所有可觸及字元」的保證。
- 第 3 輪（Opus tracer）：第 2 輪的哨兵只做了單向核對（清單 → 導航圖），反方向
  （導航圖認得、卻登記在 NON_PAGE_SWITCH）完全靜音——完整情境實測，加斷言後 FAILED、
  加之前 47 tests 全綠。另補「帶返回鍵的鍵盤必須是某顆切頁鍵的目的地」（把 switch_back
  掛在誰都切不到的頁上，真機是 no-op，原本零反應）。47 → 49 tests。
- 本班三輪**沒有動到任何一行產品碼**，全部落在測試鷹架與文件；依 tracer 判斷收手。
- 細節：[docs/devlog/W1-C-keyboards-20260913-shift-round1.md](docs/devlog/W1-C-keyboards-20260913-shift-round1.md)

---

## 2026-08-10 ~ 08-11 — W1 三包實作 + gemini-grade-review fix-loop（Claude Code）

### 完成
- **W1 三包全部實作完成**，各自獨立 worktree／分支，**未 push、未開 PR**（等 owner 裁決）：
  - `feat/w1a-decoder-native`（20 commits）— libchewing v0.12.0 → `libbpmf.so`
  - `feat/w1b-theme`（22 commits）— `:theme` 主題引擎
  - `feat/w1c-keyboards`（18 commits）— `:keyboards` 8 份鍵盤定義
- **最大技術風險已去除**：W1-A 在實機（ASUS_AI2302, API 15）跑通 `bpmf_init` + `bpmf_input`，
  輸入「ㄋㄧˇㄏㄠˇ」拿到真實候選 `[好, 郝, 㚼, 㝀]`。
- 三包各跑 10~17 輪 `/gemini-grade-review` fix-loop（Sonnet 廣審 + Opus tracer 深審 + codex 交叉
  檢查 + 獨立驗證者裁決），合計修掉 **60+ 條經獨立驗證的 finding**。

### 關鍵發現（都是「照原驗收標準看完全合格」的東西）
- **W1-A**：測試專用 JNI 符號會進 release APK（含可對任意位址 `free()` 的入口）；字典解壓非原子
  導致壞檔永不自癒；一聲（陰平）會**靜默回傳上一個音節的候選**；`:app` 建置**不會**觸發字典下載
  → APK 打包空 assets（乾淨 checkout 才會現形）；libchewing 內建使用者字典其實從未啟用。
- **W1-B**：`Modifier.blur` 在 minSdk 涵蓋的 API 28–30 完全無效但註解宣稱有 fallback；相片 tint
  用 `SrcAtop` 在 alpha=0xFF（調色盤常態）時會整片蓋掉相片；內建色盤 `keyText` 疊在 `keyAccent`
  上只有 **1.32:1**（AA 要 4.5）；動態取色路徑重現同一缺陷。
- **W1-C**：密碼／URL 鍵盤**打不出任何數字**，唯一出口的符號頁 30 鍵全是全形（誤按送出的是
  U+FF03 之類）；`KeyboardLoader` 的 strict 契約**零測試覆蓋**；符號頁的兩顆切換鍵依契約語意都
  到不了標籤宣稱的目的地；修好之後又發現從 password/url 進符號頁**回不去**。

### 反覆出現的兩個失效型態（值得寫進規範）
1. **「不可能失敗的測試」出現至少五次** —— `weight` 恆真斷言、Light/Dark 只比整個 data class、
   對比度守門只量會過的配對、tie-break 用同一個值放兩次、`assertThrows(IAE)` 卻不知
   `SerializationException` 是其子類。全部都是「補測試」這個動作本身產生的，且都製造了
   「已覆蓋」的錯覺——CI 全綠。
2. **「修正 A 造成缺陷 B」出現至少六次** —— 修對比度→強調色自己消失；解耦 lint→APK 打包空字典；
   排除撞色→分離度倒退；改標籤誠實→把使用者導向更明顯的死路；加返回鍵前→符號頁有去無回。

### 問題 / 決策
- **owner 已裁決**：libchewing 靜態連結造成的 LGPL-2.1 義務**本輪只記案**，已在 ADR-0006 記錄
  「ADR-0001 的動態連結授權前提已失效」並登記為 **W4-D（上架）blocker**。
- W1-B 深色主題下 WCAG 1.4.11（3:1）與 AA 文字（4.5:1）**數學上互斥**（可行亮度區間為空），
  根因是 `KeyboardColors` 缺 on-candidate-highlight 色（contracts-v1 凍結）。目前採**文字優先**，
  兩個候選值與切換方式已寫進 `BuiltInThemes.kt` 註解供 owner 推翻。
- 兩位獨立驗證者對兩條 finding **判斷相反**，未單方裁決、已上呈 owner：
  `:keyboards` 的 `implementation` 是否該改 `api`、空白鍵 label 是否該沿用 U+3000。
- 過程中 lead 兩度誤判 subagent 停擺而接手同一個 worktree，造成一次實際覆寫（W1-B 的
  `candidateHighlight` 色值與測試斷言）。已比對還原、無成果遺失，但停擺判準（22 分鐘無輸出）
  太短，應拉長並在接手前先確認沒有正在跑的建置。

### 下一步
1. owner 決定三包是否開 PR（fix-loop 已收斂，但 `:ime` 不存在使得許多契約無法實測驗證）。
2. 進 W2 前建議先改寫 DEVPLAN 的驗收標準：目前多為「檔案存在／測試綠」，本輪幾乎所有 high
   都是「照驗收標準看完全合格但功能不能用」。建議改成可否證的形式（「在 X 情境下能打出 Y」
   「把 Z 改壞時哪條測試會紅」）。
3. W2-B（`:ime`）開工前需先處理：`language_toggle` 沒有目的地鍵盤、`Custom` id 契約
   （`switch_to_zhuyin`／`switch_back`／`url_insert_dot_com`）、`KeyboardTheme` 是否納入
   shapes/typography。

---

## 2026-08-07 — 全案審查＋文件校正（Claude Code）

### 完成
- 全案審查報告：[docs/REVIEW-ProjectStatus-20260807-0209.md](docs/REVIEW-ProjectStatus-20260807-0209.md)
- STATUS.md：W1-A/B/C 幽靈認領（48 天無 heartbeat、worktree/分支從未建立）依 stale 規則退回 Backlog
- README／project-handbook 進度描述與現實對齊；handbook 廢除第二份任務表、改指 STATUS.md 單一真相來源
- 補建本 WORKLOG

### 問題 / 決策
- 專案自 06-30 停擺 38 天；「續跑 vs 冷凍（＋喚醒條件）」待 owner 拍板
- 三個 W0 殘留 worktree（`.claude/worktrees/`）有未提交殘值：CI cancel-in-progress 修正（最有價值）、UIntHexSerializer 負向測試、ADR-0005 措辭——撿回後才可清 worktree
- 最大技術風險未變：libchewing JNI spike（W1-A）零進度，ADR-0001 的選型假設未經驗證

### 下一步
- owner 拍板方向；若續跑，W1-A 單獨先做去風險

---

## 2026-06-24 ~ 06-30 — 文件收尾

- #6 `.gemini/styleguide.md`（AI review style guide）merge；後續追加 positive-feedback 規則
- #7 DEVPLAN/STATUS retroactive codex review（4 rounds）merge
- 此後無活動

---

## 2026-06-19 ~ 06-20 — W0 骨架期（subagent fanout）

- #1 AI guides/plans 對齊 Android/Kotlin stack
- #2 W0-1 Gradle 骨架、Version Catalog、8 module 空殼（Gemini 12 輪收斂）
- #3 W0-3 GitHub Actions CI（build/lint/test + APK artifact）
- #4 W0-2 `:common` 介面契約 + Fakes + 序列化 round-trip test（tag `contracts-v1`）
- #5 W0-4 ADR-0001~0005 + template
- W1-A/B/C 認領後未實際開工（見 2026-08-07 節）
- 操作教訓已蒸餾至 workspace memory `bopomofobruce-pr-review-loop-lessons`

---

## 2026-05-30 — 立項

- REBUILD-PLAN Original + SoloEdition 兩版計畫；範圍定案：v1 純本地注音 IME，libchewing 後端
