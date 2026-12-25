# W2-B1c：部分上屏與一聲空白鍵（2026-12-25）

owner 裁決（2026-12-24，PR #15）：B1-6 選 B（`Candidate` 補欄位）、B1-8 選 A（空白鍵兼當一聲）。

## 做了什麼

- `Candidate` 新增選用欄位 `syllableCount`：這個候選用掉 composing 開頭幾個音節，null 表示全部。既有 decoder 與舊 JSON 不必改。
- 選到較短的候選時只上屏那一段，剩下的音節繼續組字；打標點時整段一起轉完再上屏。
- 空白鍵：最後一個音節還沒標聲調時當一聲，已有聲調時才上屏候選。

## 維護者的選擇（未經 owner 確認）

- **沒有候選時按空白不做事**，以前會上屏注音原文。整句輸入下，一個打錯的音節會讓整串沒有候選，按空白就把整串注音倒進輸入欄；要送原文用 Enter。
- 一聲字要按兩次空白才上屏（第一次是聲調）。

## 待辦

- **`ChewingZhuyinDecoder`（#16）與 `PersonalizedZhuyinDecoder`（#20）都要填 `syllableCount`**，否則選了短詞，剩下的音節會消失。
- `contracts-v2` tag 等 owner 合併後再打。
