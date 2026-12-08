# IMPROVEMENT_PLAN：善解補充字典的轉檔與詞頻校準流程

- 日期：2026-12-07 05:44（UTC+8）
- 對應決策：[ADR-0007](adr/0007-bopomola-supplementary-dictionary.md)（Proposed）
- 狀態：草稿。本文件只寫流程與門檻，**還沒有任何程式碼或字典檔**。

## 目錄

1. [範圍與前置條件](#1-範圍與前置條件)
2. [來源檔與釘選](#2-來源檔與釘選)
3. [轉檔流程](#3-轉檔流程)
4. [詞頻校準](#4-詞頻校準)
5. [評測與啟用門檻](#5-評測與啟用門檻)
6. [授權檢查清單](#6-授權檢查清單)
7. [工作拆解與順序](#7-工作拆解與順序)
8. [事前預測](#8-事前預測)
9. [尚未查證或待決的事](#9-尚未查證或待決的事)

## 1. 範圍與前置條件

- 只做 ADR-0007 的**第一階段**：名單層、資訊、網路用語、美妝、迷因（排除冒犯用語），約 1.2 萬詞。
- 前置：PR #8（`:decoder-native`，libchewing v0.12.0）已於 2026-12-07 合併進 main（`dcad58b`）。§3 第 9 步的實機驗證還要等 PR #16（W2-A1 JNI binding）；轉檔與評測不依賴它。
- 不在範圍內：善解的模型檔、維基標題（`wikt`、`zhwiki`）、`萌典補詞`、醫學與動漫詞包（第二階段另開 PR）。

## 2. 來源檔與釘選

全部釘在善解 commit `b310201fa2c3395e9a5d63eb7ac32b8faf3c872b`，用 raw URL 取檔：`https://raw.githubusercontent.com/Nanako0129/BopoMola/<commit>/<路徑>`。2026-12-07 實際取得的雜湊：

| 路徑 | 列數 | SHA-256 | 用途 |
|---|---|---|---|
| `data/lexicon/names-add.tsv` | 8,554 | `4af62525d2e2c0b6ef1b3fd65677f43b768b8cd5f632e3c9479b5c81760f2e02` | 第一階段 |
| `data/lexicon/overlay-add.tsv` | 383,205 | `bad4b44a8042d779bc63143bc79dea725f68d69907ab8425242eadb19e47c3e8` | 只取標籤 `slang` |
| `data/packs/it-add.tsv` | 1,021 | `8777420b2d669e40f12ab4cf3ee719c317f51a0d43bad8a0ea294e07001815e4` | 第一階段 |
| `data/packs/beauty-add.tsv` | 539 | `303136947178c81f3163d46c41d07300da8394e1f809176305d1517799f1e605` | 第一階段 |
| `data/packs/meme-add.tsv` | 156 | `ec94c59f966e5a8abd5c01756d009a6e076d746e53ee0dfb94168844181db9b5` | 第一階段 |
| `data/packs/meme-sources.tsv` | 141 行（含表頭，資料 140 列） | `a3046a37afc81951254dc504f08cc9a966aee1f48d68f50d0860a50ca36fee7b` | 只用 `class` 欄排除 `offensive` |
| `LICENSES/data.md` | 133 行 | `78806fbeb8eb3212addca92cc6e2b1b996a2565a000680eb278146a7a4afb8b6` | 授權核對的依據 |
| `eval/dev/homophones.txt` | 165 句 | `42ddb8a5b4daf2475299fe6739439de05a10eda65373787771f35a99a72b5148` | §5 回歸集 |
| `eval/dev/existing.txt` | 109 句 | `e7cc4dfadd76b85b43fa41b8d14ed81220ecca94e2a132f17eda3b6dff2f90f1` | §5 回歸集 |
| `eval/dev/user-typing.txt` | 76 句 | `c061f66dfade21996803137320aa986a81a3e72e3e4e1dd559abd5dc04b68d08` | §5 回歸集 |
| `eval/dev/user-reported.txt` | 203 句 | `08004326ec37f917913ccfef3e092afdedd8506aa016c5f9a95bebf20f1440fb` | §5 回歸集 |
| `eval/dev/names/stores.txt` | 231 詞 | `12f3cd942d2554c6d28d19f53b39b45cef7d34f0d6646a385204da39436da4df` | §5 收益集 |

列數是 `wc -l` 的行數，這些 TSV 與評測檔都沒有空行與 `#` 註解行；`LICENSES/data.md` 是 Markdown，133 行含空行。善解另有 `eval/sets/daily.txt`、`trap.txt`（共 109 句），但這 109 句全部也出現在上表四個 `eval/dev/` 檔裡，所以不另外取。第二階段的醫學（`data/packs/medical-add.tsv`）與動漫（`data/packs/acg-add.tsv`）不在本表，第二階段的 PR 再重新取檔、記雜湊。

詞庫檔格式（四欄，tab 分隔）：`讀音（音節以 - 連接）	詞	log10 分數	標籤`，例如 `ㄊㄞˊ-ㄋㄢˊ-ㄈㄤˇ-ㄓ	臺南紡織	-4.60980192	names`。

取檔規則（本專案維護者對外部網站請求的慣例，直接寫在這裡）：

- 取檔腳本**只在開發者手動重建時跑**，不掛進 Gradle 或 CI。
- 本機已有且 SHA-256 相符的檔案不重抓。
- 第一階段共 12 個請求（上表每列一個），依序送出；任何一個非 200（含 429、403）就整支停下並以非零結束，不重試。`overlay-add.tsv` 約 20 MB，只為取其中 1,563 列 `slang`，仍是單一請求整檔下載。
- 遇到 429 或 403 時，另外把解除時刻寫進冷卻檔（`dict-src/bopomola/.fetch-cooldown`，不進版控）；冷卻期間腳本一個請求都不送，期滿後先只送一個請求試探。
- 每個請求記一行（時間、網址、HTTP 狀態）到 `dict-src/bopomola/fetch.log`（不進版控）。
- 停止條件要有測試：用本機假伺服器讓第 1 個請求回 429，確認腳本立刻停、後面的請求一個都沒送、冷卻檔有寫入；先把停止條件拿掉，確認這個測試會變紅。
- 下載後先比對上表的 SHA-256，不符就停。要換版本時，改 commit 和雜湊表，另開 PR。

## 3. 轉檔流程

產物都在 `decoder-native/dict-src/bopomola/`（路徑暫定）：

| 檔案 | 進版控 | 說明 |
|---|---|---|
| `bopomola.csv` | 是 | 轉好的來源 CSV，CC BY-SA 4.0，人可以直接 review diff |
| `bopomola.dat` | 是 | `chewing-cli` 建出的二進位字典，約 0.3 MB（估計）。進版控是 ADR-0006「二進位資料不進 git」的例外，理由見 ADR-0007 Decision 第 6 點 |
| `manifest.json` | 是 | 善解 commit、各來源檔雜湊、各過濾規則擋下的數量、校準參數、`bopomola.dat` 的 SHA-256 |
| `build_bopomola_dict.py` | 是 | 轉檔腳本 |

步驟：

1. **取檔與驗證**：見 §2。
2. **解析**：讀音的 `-` 換成空白；每個音節要能被 libchewing 的注音解析器接受，不接受的列記進 manifest 後丟掉；音節數必須等於詞的字數。
3. **過濾**（每條規則擋下幾列都寫進 manifest）：
   1. 標籤白名單：`names`、`creator`、`store`、`school-list`（以上四個都在 `names-add.tsv`，分別 8,076／231／246／1 列）、`it`、`slang`、`beauty`、`meme`。其餘標籤一律不收；`萌典補詞` 明確列為禁止。
   2. 迷因詞包：`meme-sources.tsv` 的 `class` 為 `offensive` 的詞（28 個）排除。
   3. **`tsi.csv` 已有的詞（不論讀音）排除**：用我們實際內附的 libchewing data 版本比對，不是善解自己的基底。
   4. 詞裡含非漢字（英數、符號）的列先排除，第一階段不處理中英混合詞。
   5. 同一個（詞、讀音）出現在多個來源時，只留分數最高的一列。
4. **詞頻換算**：見 §4。
5. **寫 CSV**：檔頭依 `tools/src/init_database.rs` 支援的 metadata 寫：
   ```
   # dc:title,善解補充詞庫（BopomofoBruce 轉檔）
   # dc:rights,Derived from BopoMola data (Nanako0129) and its upstream sources; modified by BopomofoBruce
   # dc:license,CC-BY-SA-4.0
   # dc:identifier,bopomola-b310201f-<校準版本>
   ```
   之後每列 `詞,詞頻,ㄊㄞˊ ㄋㄢˊ ㄈㄤˇ ㄓ`，依讀音排序，讓 diff 穩定。
6. **建 `.dat`**：用 submodule 裡 vendored libchewing 的 `tools` crate 在 host 端建 `chewing-cli`，執行 `chewing-cli init-database --csv bopomola.csv bopomola.dat`（參數以實際 `--help` 為準，未實測）。相依由 libchewing 的 `Cargo.lock` 鎖版本。
7. **記錄**：把 `bopomola.dat` 的 SHA-256 寫進 `manifest.json`。
8. **CI 只核對、不重建**，分兩道：
   1. JVM 單元測試：manifest 同時記 `bopomola.csv` 與 `bopomola.dat` 的 SHA-256，測試檢查 `dict-src/bopomola/` 底下這兩個進版控的檔案都對得上。單元測試讀 `dict-src/` 而不是 `assets/chewing/`，是為了不依賴建置順序：`assets/chewing/` 被 `.gitignore` 排除，checkout 當下是空的，要等 Gradle 的 task 跑過才有檔。這道只擋得住「改了檔案卻沒更新 manifest」，擋不住三者一起改錯；CSV 與 `.dat` 是否互相對應，要等 §9 確認 `chewing-cli` 輸出穩定後，才能改成 CI 從 CSV 重建再比對。
   2. APK 內容檢查：`ci.yml` 已有一步讀 APK 內的 `assets/chewing/word.dat`、`tsi.dat` 並比對 SHA-256。比照加入 `bopomola.dat`（期望值讀 manifest），擋住「Gradle 沒把檔案打包進 APK」。
9. **接上 decoder**（要等 §5 門檻通過才做）。依 main（`dcad58b`）上 `decoder-native/` 的現況，只改 `enabled_dicts` 不夠，要一起做：
   1. **把檔案放進 assets**：`fetch_chewing_data.sh` 只處理 upstream zip 裡的 `word.dat`、`tsi.dat`，而且兩者雜湊相符時會提早 `exit 0`，不要在這支腳本裡加。另開一個 Gradle copy task，把 `dict-src/bopomola/bopomola.dat` 複製進 `src/main/assets/chewing/`，宣告自己的 outputs，並讓 `package*Assets` 依附它（同 ADR-0006 處理 `fetchChewingData` 的方式）。
   2. **讓更新換得掉舊檔**：`ChewingDataPath.kt` 解壓 assets 時只看「檔案是否已存在」，快取目錄名只含 libchewing data 版本（`CHEWING_DATA_VERSION`）。`bopomola.dat` 日後重新校準時檔名不變，已安裝的裝置不會換新。快取目錄名要加上 `bopomola.dat` 的 SHA-256 前幾碼（或改成比對內容雜湊），並同步調整檢查版本一致的那段邏輯。
   3. **缺檔要報錯，不能靜默退回**：libchewing 找不到字典檔時只記一行 log 就略過（`src/dictionary/loader.rs`），decoder 會在沒有補充字典的情況下照常運作。把 `bopomola.dat` 加進 `ChewingDataPath.kt` 的 `REQUIRED_CHEWING_FILES` 與 `bpmf_init()` 的可讀檢查。
   4. **改 `enabled_dicts`**：`bpmf_wrapper.c` 從 `"word.dat,tsi.dat"` 改成 `"word.dat,tsi.dat,bopomola.dat"`。
   5. **實機確認有載入**：裝置測試輸入一個只有補充字典才有的詞（例如名單層的車站名），第一候選必須是該詞；拿掉 `bopomola.dat` 再跑，這個測試必須變紅。

## 4. 詞頻校準

### 為什麼不能直接換算

libchewing 的詞分數是 $`\ln(\text{freq} / 10^{9})`$ 加詞長先驗，$`\text{freq}`$ 限制在 1～9,999,999。善解分數 $`s`$ 直接換算（$`10^{s} \times 10^{9}`$）時：

| 來源 | 分數中位數 → 換算詞頻 | 分數最高 → 換算詞頻 | 分數最低 → 換算詞頻 |
|---|---|---|---|
| 名單層 | -4.18 → 約 66,000 | -3.75 → 約 179,000 | -6.17 → 約 680 |
| 資訊詞包 | -4.04 → 約 91,000 | -2.75 → 約 1,790,000 | -4.54 → 約 29,000 |
| 美妝詞包 | -4.04 → 約 91,000 | -2.75 → 約 1,790,000 | -4.17 → 約 67,000 |
| 迷因詞包 | -3.61 → 約 246,000 | -2.75 → 約 1,790,000 | -4.17 → 約 67,000 |
| 網路用語 | -5.86 → 約 1,400 | -3.29 → 約 511,000 | -8.42 → 約 4 |

對照 `tsi.csv` 的詞頻分布：中位數 10、第 90 百分位 321、第 99 百分位 7,617、最大 327,781。除了網路用語，各詞包的中位數換算後都在 `tsi.csv` 前 1% 以上；除了名單層，各詞包的最高分換算後都超過 `tsi.csv` 的最大值。兩邊的分布都是 2026-12-07 用完整檔案實算的。

### 換算公式

善解的分數是分級制，不是連續值。2026-12-07 實算，分數先四捨五入到小數第 4 位再數，各詞包不同分數的種數是名單層 11、資訊 7、美妝 5、迷因 7、網路用語 23。不取整的話是 16／8／5／7／23，多出來的那幾級彼此只差 $`10^{-6}`$（例如同讀音異體「臺南紡織」與「台南紡織」），本流程把它們視為同一級（見 §9）。名單層有 39% 的列落在最高分。換算要保住這些分級，所以以詞包內最高分 $`s_{\max}`$ 為錨：

$$
\text{freq} = \operatorname{clamp}\left(\operatorname{round}\left(\mathrm{CAP}_{\text{pack}} \times 10^{\gamma_{\text{pack}} (s - s_{\max})}\right),\ 1,\ \mathrm{CAP}_{\text{pack}}\right)
$$

- $`\mathrm{CAP}_{\text{pack}}`$：詞包內最高分的詞拿到的詞頻，也是上限。
- $`\gamma_{\text{pack}}`$：斜率。1 代表保留善解原本的機率比例，小於 1 代表把分級之間的差距壓小。
- 起始值：$`\mathrm{CAP} = 321`$、$`\gamma = 1`$。321 是 `tsi.csv` 詞頻的第 90 百分位，意思是詞包裡最常用的詞，與 `tsi.csv` 前 10% 的詞同級。這只是搜尋起點，不代表比較保守：`tsi.csv` 的中位數只有 10。

**自檢**（每組參數都要過，結果寫進 manifest）：換算後各詞包「不同詞頻值的種數」必須等於「來源分數四捨五入到小數第 4 位後的種數」，否則代表有分級被上限或下限 1 合併掉，這組參數無效。這條檢查會失敗：網路用語在 $`\mathrm{CAP} = 321`$、$`\gamma = 1`$ 時只剩 9 種詞頻（來源 23 種），大量低分詞被壓到下限 1；同一個 $`\mathrm{CAP}`$ 改用 $`\gamma = 0.5`$ 時是 21 種，仍不過；$`\mathrm{CAP} = 7617`$、$`\gamma = 0.5`$ 才保住全部 23 種（以上都是 2026-12-07 用釘選檔案實算）。

### 搜尋方式

- 每個詞包的 $`\mathrm{CAP}`$ 在 $`\lbrace 100, 321, 1000, 7617 \rbrace`$、$`\gamma`$ 在 $`\lbrace 0.5, 1, 2 \rbrace`$ 之間做格點搜尋，先用自檢淘汰。
- 一次只動一個詞包，其他詞包先固定在起始值。
- 選法：先滿足 §5 的回歸門檻，再挑專有名詞命中率最高的一組；同分時選 $`\mathrm{CAP}`$ 較低的那組。
- 結果寫進 `manifest.json` 的 `calibration` 欄。

## 5. 評測與啟用門檻

### 評測工具

host 端測試（不經 JNI 與 Android），對兩種字典組合輸入同一批讀音再比對：

- 基準：`word.dat,tsi.dat`
- 實驗：`word.dat,tsi.dat,bopomola.dat`

為了量到 App 實際走的路徑，兩個門檻各自定義用哪個介面：

- **整句**：用 libchewing 的 C API，以和 `bpmf_init()` 相同的參數建 context（`chewing_new3(資料目錄, NULL, 字典清單, …)`，不帶使用者字典），**每句新建一個 context**，逐鍵輸入整句讀音後讀 `chewing_buffer_String()`。結果與原句完全相同才算對。不帶使用者字典、每句新建，是為了避免 libchewing 學到前面的句子，讓結果受句子順序影響。
- **單詞**：在 host 端直接編譯 `bpmf_wrapper.c`，呼叫 `bpmf_input()`，取它回傳的第 0 個候選。這和 App 是同一段程式碼。但 PR #15 記載 `bpmf_input()` 目前只回游標所在音節的候選（該處標「未獨立查證」），量法待 owner 裁決（PR #15 的 A1-4、B1-6）。要先實測它對多音節輸入回傳什麼；在那之前，這個門檻的量法不能定案。

最長的評測句 32 字，低於 libchewing 預設的自動送出門檻 39 字（`src/editor/mod.rs` 的 `auto_commit_threshold`），整句不會中途被送出。每換一組參數要跑多久，未實測。

### 評測集

| 用途 | 來源（善解 commit `b310201f`） | 授權 | 數量 |
|---|---|---|---|
| 回歸 | `eval/dev/homophones.txt`、`existing.txt`、`user-typing.txt`、`user-reported.txt` | CC0 | 165＋109＋76＋203＝553 列，依句子去重後 551 句 |
| 收益 | 第一階段詞本身（逐詞輸入讀音） | 同字典 | 約 1.2 萬 |
| 收益 | `eval/dev/names/stores.txt` | CC BY-SA 4.0（只用於評測，不進 APK） | 231 個店名／品牌名（單詞，走單詞門檻） |

這些檔的每列格式是 `前文|句子|讀音`：讀音以空白分隔音節，一聲不標調號。libchewing 沒有前文能力，只用第 2 欄（句子）與第 3 欄（讀音）；讀音直接用善解附的，不自己產生。**不使用**善解標為 CC BY-ND 的評測檔（`eval/sets/moedict.txt`、`eval/variants.tsv`、`eval/forms*.tsv` 等）。

### 啟用門檻

三條都要過，才做 §3 第 9 步：

1. **回歸**：551 句（去重後）的整句完全正確數，實驗組不少於基準組；任何一句由對變錯，都要列出來逐句判讀，並寫進 PR 描述。
2. **收益**：第一階段詞單獨輸入讀音時，第一候選就是該詞的比例 ≥ 90%。
3. **大小**：`bopomola.dat` ≤ 1 MB。

### 驗證要能失敗

正式評測前，先故意建一份把各詞包 $`\mathrm{CAP}`$ 都設成 9,999,999 的字典，確認回歸門檻會擋下它。擋不下來，就代表評測集太弱，要先補評測集。

## 6. 授權檢查清單

- [ ] `bopomola.csv` 檔頭的 `dc:license` 為 `CC-BY-SA-4.0`，`dc:rights` 註明經過修改。
- [ ] 過濾規則確實排除 `萌典補詞`（manifest 該規則擋下的數量 > 0，且 CSV 裡查不到任何該標籤的詞）。
- [ ] App 授權頁（W2-C `:settings`）列出：
  - 善解輸入法（Nanako0129）
  - Wikipedia 與 Wiktionary 貢獻者
  - name-suggestion-index（BSD-3-Clause 全文）
  - 政府資料開放授權條款第 1 版與各提供機關
  - 國家教育研究院
  - PTT 鄉民百科與迷因 Wiki 貢獻者（Fandom）
  - CC BY-SA 4.0 授權連結
  
  實際清單依第一階段用到的來源，從善解 `LICENSES/data.md` 對應列逐條抄錄。
- [ ] repo 根目錄 README 的 License 段補一句：字典資料 `bopomola.*` 為 CC BY-SA 4.0，App 程式碼仍為 Apache-2.0。
- [ ] 同步善解新版本時，重新比對 `LICENSES/data.md` 的雜湊；有變就逐列重看第一階段來源的授權欄。
- [ ] 不加任何會限制使用者再散布這份字典的技術措施。

## 7. 工作拆解與順序

| 順序 | 內容 | 依賴 |
|---|---|---|
| 1 | 評測工具（整句與單詞兩種量法），先只跑基準組 | 無（PR #8 已合併） |
| 2 | 轉檔腳本＋`manifest.json`，產出 `bopomola.csv`／`.dat` | 無 |
| 3 | 詞頻校準格點搜尋，選定參數 | 1、2 |
| 4 | 「驗證要能失敗」那一輪，然後正式評測 | 3 |
| 5 | 接上 `enabled_dicts`＋assets，實機 smoke test | 4 過門檻、PR #16 合併 |
| 6 | App 授權頁的姓名標示 | W2-C |

1 和 2 可以平行。每一步一支 PR。

實作 PR 的流程要求（依 `AGENTS.md` 與 `project-handbook.md`）：

- 動工前先在 `docs/STATUS.md` 登錄工作包；新增工作包 ID 要 owner 同意。
- 轉檔腳本的解析、過濾（含 `萌典補詞` 排除）、換算與自檢要有單元測試，每一項都先確認拿掉實作時測試會變紅。
- 第 5 步會改變候選順序，屬於 IME 對外行為：PR 要附至少一支 Pixel 的實機錄影 demo，並在描述寫明 APK 增量。

## 8. 事前預測

- 預期第一階段在 $`\mathrm{CAP} = 321`$、$`\gamma = 1`$ 附近（網路用語另用通過自檢的參數）就能讓回歸門檻通過，同時專有名詞命中率 ≥ 90%。**信心：五成。** 最大的不確定是長詞效應：名單層多是 4 字以上的詞，可能在 551 句裡切壞幾句。
- 預期 `bopomola.dat` 約 0.3 MB（依 `tsi.dat` 每詞約 28 bytes 推算）。**信心：七成。**

## 9. 尚未查證或待決的事

- `chewing-cli init-database` 的實際參數與輸出是否穩定（同一份 CSV 建兩次，雜湊是否相同）：未實測，影響 §3 第 8 步要不要改成 CI 重建。
- libchewing 的多字典合併規則（取最大詞頻）與整句最短路徑，都只讀過原始碼，沒有實機驗證。
- vendored `chewing` crate 能否在 host 端直接當函式庫組字典與轉換：未實測，不行就改用 host 端編的 C API。
- 第一階段詞數「約 1.2 萬」是各來源扣掉 `tsi.csv` 已有詞的加總估計，還沒扣掉跨來源重複與 §3 第 3.4 條的非漢字列。
- 單詞門檻的量法依賴 PR #15 的 A1-4／B1-6 裁決，以及 `bpmf_input()` 對多音節輸入的實際行為（見 §5）。
- host 端量到的結果是否與 App 一致：整句門檻用 C API 讀組字緩衝，App 則是使用者逐段選字，兩者不完全相同。實機 smoke test 時，抽 20 句逐句對照 host 與實機的結果。
- 同讀音的異體（例如「臺南紡織」與「台南紡織」）在善解只差 $`10^{-6}`$ 的分數，換算後一定同詞頻；同詞頻時 libchewing 的排序規則未查證，所以臺／台誰排前面不由本流程控制。
- 已有詞的新讀音要不要收：ADR-0007 列為開放問題。第一階段來源中詞已在 `tsi.csv` 的只有 37 列；變調讀音另在善解 `sandhi-add.tsv`，列數未清點。
