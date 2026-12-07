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
- 前置：§7 步驟 1～4 要等 PR #8（`:decoder-native`，libchewing v0.12.0）合併後才動工，步驟 5 另要 PR #16（W2-A1 JNI binding）合併。轉檔要用 PR #8 帶進的 libchewing submodule（§3 第 3.3 步比對的 `tsi.csv`、第 6 步的 `tools` crate）；「加進 `enabled_dicts`」與實機驗證還要 PR #16。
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
| `data/packs/meme-sources.tsv` | 141 | `a3046a37afc81951254dc504f08cc9a966aee1f48d68f50d0860a50ca36fee7b` | 只用 `class` 欄排除 `offensive` |
| `data/packs/medical-add.tsv` | 1,222 | `c95faaf1d31a5e66337424051b2fc3aaf66895d2ac920bd059891ca88508e143` | 第二階段 |
| `data/packs/acg-add.tsv` | 45,016 | `6d1c3a696f1bc1246004fe411c53844b6b84f16741bb83b98989cfe79a754b53` | 第二階段 |
| `LICENSES/data.md` | 133 | `78806fbeb8eb3212addca92cc6e2b1b996a2565a000680eb278146a7a4afb8b6` | 授權核對的依據 |

詞庫檔格式（四欄，tab 分隔）：`讀音（音節以 - 連接）	詞	log10 分數	標籤`，例如 `ㄊㄞˊ-ㄋㄢˊ-ㄈㄤˇ-ㄓ	臺南紡織	-4.60980192	names`。

取檔規則（照全域規則 0.8 與 `external-requests.md`）：

- 取檔腳本**只在開發者手動重建時跑**，不掛進 Gradle 或 CI。
- 共 9 個請求，依序送出；任何一個非 200（含 429、403）就整支停下並以非零結束，不重試。
- 下載後先比對上表的 SHA-256，不符就停。要換版本時，改 commit 和雜湊表，另開 PR。
- §5 的評測檔（`eval/sets/`、`eval/dev/` 下的檔案）還沒列進上表，也還沒算雜湊；取檔前要先補進上表（路徑、列數、SHA-256、授權出自 `LICENSES/data.md` 哪一列），請求數跟著改。

## 3. 轉檔流程

產物都在 `decoder-native/dict-src/bopomola/`（路徑暫定）：

| 檔案 | 進版控 | 說明 |
|---|---|---|
| `bopomola.csv` | 是 | 轉好的來源 CSV，CC BY-SA 4.0，人可以直接 review diff |
| `bopomola.dat` | 是 | `chewing-cli` 建出的二進位字典，約 0.3 MB（估計） |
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
8. **CI 只核對、不重建**：加一個測試，檢查 assets 裡的 `bopomola.dat` 雜湊等於 manifest 記的值，避免有人手改二進位檔卻沒更新 CSV。（「從 CSV 重建後雜湊相同」要先實測 `chewing-cli` 輸出是否穩定，見 §9。）
9. **接上 decoder**：`bpmf_wrapper.c` 的 `enabled_dicts` 從 `"word.dat,tsi.dat"` 改成 `"word.dat,tsi.dat,bopomola.dat"`；`bopomola.dat` 要放進 `assets/chewing/`，做法待定：PR #8 的 `fetch_chewing_data.sh` 只下載並驗證 upstream 的 `word.dat`、`tsi.dat`，`.gitignore` 也排除整個 `decoder-native/src/main/assets/chewing/`，所以要另寫從 `dict-src/bopomola/` 複製的步驟（改 fetch 腳本或加 Gradle copy task），第 8 步的雜湊測試核對的是打包進 APK 的那一份。`bpmf_init` 的自檢目前只檢查 `word.dat`、`tsi.dat` 可讀，也要加上 `bopomola.dat`。這一步要等 §5 門檻通過才做。

## 4. 詞頻校準

**為什麼不能直接換算**：libchewing 的詞分數是 $\ln(\text{freq} / 10^9)$ 加詞長先驗，`freq` 限制在 1～9,999,999。善解分數直接換算（$10^s \times 10^9$）時：

| 來源 | 分數中位數 → 換算詞頻 | 分數最高 → 換算詞頻 | 分數最低 → 換算詞頻 |
|---|---|---|---|
| 名單層 | -4.18 → 約 66,000 | -3.75 → 約 179,000 | -6.17 → 約 680 |
| 資訊詞包 | -4.04 → 約 91,000 | -2.75 → 約 1,790,000 | -4.54 → 約 29,000 |
| 美妝詞包 | -4.04 → 約 91,000 | -2.75 → 約 1,790,000 | -4.17 → 約 67,000 |
| 迷因詞包 | -3.61 → 約 246,000 | -2.75 → 約 1,790,000 | -4.17 → 約 67,000 |
| 網路用語 | -5.86 → 約 1,400 | -3.29 → 約 511,000 | -8.42 → 約 4 |

對照 `tsi.csv` 的詞頻分布：中位數 10、第 90 百分位 321、第 99 百分位 7,617、最大 327,781。除了網路用語，各詞包的中位數換算後都在 `tsi.csv` 前 1% 以上；資訊、美妝、迷因與網路用語的最高分甚至超過 `tsi.csv` 的最大值（名單層最高約 179,000，沒有超過）。兩邊的分布都是 2026-12-07 用完整檔案實算的。表中分數只列到小數兩位，用表上的分數重算，換算詞頻會差約 1%（例如 -2.75 重算是 1,778,279，表上寫約 1,790,000）。

**換算公式**（每個詞包各一組參數）：

```
freq = clamp( round( 10^(s + Δ_pack) × 1e9 ), 1, CAP_pack )
```

- `Δ_pack`：整體往下位移，保留詞包內部的相對順序。
- `CAP_pack`：上限，避免單一詞頻壓過同音的常用詞。
- 起始值：$\Delta = -2$、$\text{CAP} = 321$（`tsi.csv` 第 90 百分位）。依 ADR-0007 Context 第 3 點，長詞本來就比切開的短詞佔便宜，起點寧可保守。代價是：依上表，名單層、資訊、美妝、迷因的分數中位數位移後仍高於 321（名單層約 661、資訊與美妝約 912），這幾包過半的詞會被截在同一個詞頻，詞包內的相對順序大半消失；格點搜尋時把各組參數的截斷比例一併寫進 `manifest.json`。

**搜尋方式**：

- 每個詞包的 $\Delta$ 在 $\{-4, -3, -2, -1, 0\}$、$\text{CAP}$ 在 $\{100, 321, 1000, 7617\}$ 之間做格點搜尋。
- 一次只動一個詞包，其他詞包先固定在起始值。
- 選法：先滿足 §5 的回歸門檻，再挑專有名詞命中率最高的一組；同分時選詞頻較低的那組。
- 結果寫進 `manifest.json` 的 `calibration` 欄。

## 5. 評測與啟用門檻

**評測工具**：host 端 Rust 測試，直接用 vendored `chewing` crate 組出兩種字典組合，對同一批讀音做整句轉換再比對：

- 基準：`word.dat + tsi.dat`
- 實驗：`word.dat + tsi.dat + bopomola.dat`

不經過 JNI 與 Android，跑在開發機上，每換一組參數幾秒內出結果（未實測）。

**評測集**：

| 用途 | 來源（善解 commit `b310201f`） | 授權 | 句數 |
|---|---|---|---|
| 回歸 | `eval/sets/daily.txt`、`eval/sets/trap.txt` | CC0 | 45＋64 |
| 回歸 | `eval/dev/homophones.txt`、`existing.txt`、`user-typing.txt`、`user-reported.txt` | CC0 | 165＋109＋76＋203 |
| 收益 | 第一階段詞本身（逐詞輸入讀音） | 同字典 | 約 1.2 萬 |
| 收益 | `eval/dev/names/stores.txt` 等詞包評測詞表 | CC BY-SA 4.0（只用於評測，不進 APK） | 待數 |

句子檔格式是 `前文|要打的句子`；libchewing 沒有前文能力，只取 `|` 之後的句子。**不使用**善解標為 CC BY-ND 的評測檔（`eval/sets/moedict.txt`、`eval/variants.tsv`、`eval/forms*.tsv` 等）。

**評測句的讀音**：句子檔只有漢字，要先產生「正確讀音」才能模擬輸入。做法：用 `tsi.csv`＋`word.csv` 做最長詞比對取讀音；碰到多音字無法從詞決定讀音的句子，標記出來人工核對，核對結果和句子一起進版控。

**啟用門檻**（三條都要過，才做 §3 第 9 步）：

1. **回歸**：662 句回歸集的整句完全正確數，實驗組不少於基準組；任何一句由對變錯，都要列出來逐句判讀，並寫進 PR 描述。
2. **收益**：第一階段詞單獨輸入讀音時，第一候選就是該詞的比例 ≥ 90%。
3. **大小**：`bopomola.dat` ≤ 1 MB。

**驗證要能失敗**：格點搜尋前，先故意建一份把 $\Delta$ 設成 0、`CAP` 設成 9,999,999 的字典（等於直接換算，§4 表中的最壞情況；只拉高 `CAP`、$\Delta$ 仍是 -2 的話，最高分詞也只到約 1.8 萬，未必會讓門檻變紅），確認回歸門檻會擋下它。擋不下來，就代表評測集太弱，要先補評測集。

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
| 1 | 評測工具＋回歸集讀音（含人工核對），先只跑基準組 | PR #8 合併 |
| 2 | 轉檔腳本＋`manifest.json`，產出 `bopomola.csv`／`.dat` | PR #8 合併（要 `tsi.csv` 與 `tools` crate） |
| 3 | 「驗證要能失敗」那一輪，然後詞頻校準格點搜尋，選定參數 | 1、2 |
| 4 | 正式評測 | 3 |
| 5 | 接上 `enabled_dicts`＋assets，實機 smoke test | 4 過門檻、PR #16 合併 |
| 6 | App 授權頁的姓名標示 | W2-C |

1 和 2 可以平行，但兩者共用 §2 的取檔腳本與雜湊表（1 要評測檔、2 要詞庫檔）：取檔腳本放在先開的那支 PR，另一支等它合併後沿用，不要兩支各寫一份。每一步一支 PR。

## 8. 事前預測

- 預期第一階段在 $\Delta = -2$、$\text{CAP} = 321$ 附近就能讓回歸門檻通過，同時專有名詞命中率 ≥ 90%。**信心：五成。** 最大的不確定是長詞效應：名單層多是 4 字以上的詞，可能在 662 句裡切壞幾句。
- 預期 `bopomola.dat` 約 0.3 MB（依 `tsi.dat` 每詞約 28 bytes 推算）。**信心：七成。**

## 9. 尚未查證或待決的事

- `chewing-cli init-database` 的實際參數與輸出是否穩定（同一份 CSV 建兩次，雜湊是否相同）：未實測，影響 §3 第 8 步要不要改成 CI 重建。
- libchewing 的多字典合併規則（取最大詞頻）與整句最短路徑，都只讀過原始碼，沒有實機驗證。
- vendored `chewing` crate 能否在 host 端直接當函式庫組字典與轉換：未實測，不行就改用 host 端編的 C API。
- 第一階段詞數「約 1.2 萬」是各來源扣掉 `tsi.csv` 已有詞的加總估計，還沒扣掉跨來源重複與 §3 第 3.4 條的非漢字列。
- 已有詞的新讀音（約 400 列，主要是「一」「不」變調）要不要收：ADR-0007 列為開放問題。
- 調參與驗收用同一批資料：§4 用 §5 的回歸集與收益詞挑參數，§5 的門檻又用同一批判定，沒有留一份不參與格點搜尋的驗收集。要不要切開：待決。
- 評測檔的授權「CC0」與收益詞表的句數：還沒對照善解 `LICENSES/data.md` 查證。
- 「驗證要能失敗」那一輪怎樣算「擋下」（至少幾句由對變錯）：待決。
- §3 第 2 步的注音音節檢查用什麼做（轉檔腳本是 Python，libchewing 的解析器在 Rust）：待決；若用 host 端 Rust 工具，前置條件要補 Rust 工具鏈版本。
- §3 第 3.3 步只比對 `tsi.csv`，單字詞要不要也比對 `word.csv`：待決。
- `meme-sources.tsv` 與 `meme-add.tsv` 用哪一欄對應（排除 `offensive` 的 28 詞時）：待決。
