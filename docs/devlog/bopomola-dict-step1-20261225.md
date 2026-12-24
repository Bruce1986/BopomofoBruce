# 善解補充字典第 1 步：取檔腳本與評測工具（2026-12-25）

對應 [計畫](../IMPROVEMENT_PLAN-20261207-0544-bopomola-dict.md) §7 第 1 步。owner 2026-12-25 同意在整句轉換（PR #21）合併後動工。這一步不含任何字典資料，也不改 App 行為。

## 做了什麼（`decoder-native/dict-src/bopomola/`）

- `fetch_sources.py`：依 §2 下載 13 個釘選檔到 `~/.cache/bopomofobruce/bopomola/`。第一個失敗就停、不重試；429／403 寫冷卻檔。
- `eval_engine.c`（`scripts/build_eval_engine.sh` 建置）：用 libchewing 轉整句。直接 `#include` `bpmf_wrapper.c`，鍵位與空白的處理就是 App 的那一份。
- `eval_bopomola.py`：跑 551 句回歸集、句序對照、新建 context 對照，並與 `bpmf_input()` 的第一候選比對；給 `--extra-dict` 時檢查門檻 1。
- 碰撞差異分流（`classify_collisions()`）已寫好並有單元測試，但要等第 2 步產出補充詞清單才有輸入，命令列還沒接。
- CI 多一步「Dictionary tooling tests」，只跑這些工具的測試，不下載善解的檔案，也不跑評測。

## 計畫沒寫、這裡自己定的

- 轉址（3xx）當成失敗，不跟過去。
- `Retry-After` 給 0 或過去的時間時，仍冷卻 60 秒，否則之後加倍永遠是 0。
- 冷卻期滿的試探不管因為什麼失敗（含雜湊不符）都加倍。
- 冷卻檔讀不懂時不送請求。
- 每個請求間隔 2 秒；同時只准一個取檔程序。

## 驗證

- 31 條測試全過（本機，含真的 libchewing 與釘選字典）。
- 突變：取檔 16 個、評測工具 18 個，全部讓測試變紅。

## 還沒做

- **還沒真的下載過**，所以 551 句的基準答對／答錯句數還沒有，§8 的預測也還沒對答案。
- 回歸集檔案的實際內容沒看過；解析是照 §5 描述的格式寫的，不符就會停下。
- `docs/STATUS.md` 沒登錄工作包：新增 ID 要 owner 同意。
