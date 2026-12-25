# 善解補充字典第 2 步：轉檔腳本與第一版字典檔（2026-12-25）

對應 [計畫](../IMPROVEMENT_PLAN-20261207-0544-bopomola-dict.md) §7 第 2 步、§3、§4、§6。字典檔進了 repo，但**還沒打包進 App**，App 行為不變。

## 做了什麼（`decoder-native/dict-src/bopomola/`）

- `build_bopomola_dict.py`：解析、過濾、換算詞頻、寫 CSV，再用 libchewing 的 `chewing-cli` 建 `.dat`。libchewing 的 commit、`tsi.csv` 與善解來源檔任一個對不上就停，不產出檔案。
- `bopomola.csv`、`bopomola.dat`、`manifest.json`：詞頻用計畫 §4 的起始值，**還沒校準**；「干擾常用詞串」也還沒設成詞頻 1（第 3 步）。
- `NOTICE`：署名、授權、修改聲明，欄位逐字抄自善解 `LICENSES/data.md`。README 的 License 段同步補上。

重建：

```
git submodule update --init --recursive decoder-native/cmake/libchewing
python3 decoder-native/dict-src/bopomola/fetch_sources.py
python3 decoder-native/dict-src/bopomola/build_bopomola_dict.py --libchewing decoder-native/cmake/libchewing
```

## 數字

| 項目 | 計畫的預估 | 實際 |
|---|---|---|
| （詞、讀音）數 | 11,226 | 11,226 |
| 2 音節碰撞過濾 | 540 | 540 |
| 套用同讀音上限 | 92 | 92 |
| 各詞包分級數（名單／資訊／美妝／迷因／網路用語） | 11／7／5／7／23 | 相同 |
| `.dat` 大小 | 0.2～0.5 MB | 0.62 MB（超出預估，低於門檻 3 的 1 MB） |

用第 1 步的評測工具先試跑這份未校準的字典（不是正式評測）：

- 門檻 1：551 句裡 0 句由對變錯，3 句由錯變對。
- 逐詞輸入 11,226 個讀音，輸出等於該詞的，基準組 3,544 個，加字典後 11,069 個。
- 原本打得對、加了字典反而變成別的寫法的有 30 個，例如「台北車站」變成「臺北車站」。這是計畫 §9 等 owner 決定的同讀音異體問題。
- 4 個詞整個打不出來（婆婆婆、奶奶的熊毛巾故事館、蠔嗲油、語意思）。「語意思」含 ㄙ˙，內建字典沒有這個音；另外 3 個沒有逐一查原因。留在字典裡，沒有移除。

## 內容安全

來源檔只當文字讀。進到產物的「詞」只能是漢字、「讀音」只能是注音符號、標籤只能是白名單裡的 7 個，其他字元都會被過濾，所以來源檔裡就算有程式碼或指令文字也進不了 CSV、`.dat` 與 manifest。

## 驗證

- 22 條新測試；33 個程式突變與 6 個產物突變全部變紅。
- 同一份 CSV 建兩次的 `.dat` 逐位元組相同（同一台機器）。
- `chewing-cli` 的相依套件依 libchewing 的 `Cargo.lock` 從 crates.io 下載。

## 還沒做

- §9 的同讀音異體處理：要 owner 定案才能過門檻 2。
- 第 3 步：干擾名單、對照組、詞頻校準。
