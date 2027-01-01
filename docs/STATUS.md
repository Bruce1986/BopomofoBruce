# BopomofoBruce — Work Package Status

**這是 live 檔。** 開工前必讀；認領時必改；merge 後也要改。

> 規則與認領協議：[DEVPLAN-SubagentFanout §10](DEVPLAN-SubagentFanout-20260620-0851.md#10-協調與-visibility--statusmd-live-表格)
> 啟動 prompt 模板：[DEVPLAN-SubagentFanout §6](DEVPLAN-SubagentFanout-20260620-0851.md#6-子代理啟動樣板)
<!-- Doc-naming pushback (Gemini #3496050473): DEVPLAN 檔名含時間戳 (YYYYMMDD-HHMM) 是專案強制 doc-naming 慣例（CLAUDE.md「檔名必須加上日期時間」），不接受改為無時間戳檔名。link rot 是已知 trade-off；重命名時須同步更新本檔所有指向 DEVPLAN 的引用，以及 project-handbook.md / AGENTS.md / GEMINI.md / docs/adr/。 -->

最後一次 lead 巡視：2026-08-11 13:36

---

## 狀態圖例

- 🔵 **Backlog** — 未認領，可被任何人 pre-flight 後認領
- 🟡 **Claimed** — 已認領但尚未開工（pre-flight 通過、改完 STATUS、cd 進 worktree 前）
- 🟠 **In progress** — 開工中（已 cd 進 worktree、在改 code）
- 🟣 **In review** — PR 已開、正在跑 codex / Gemini / CodeRabbit
- ✅ **Merged** — 已 squash merge 進 main（merge 後 24 h 內搬到 Recently merged）
- ⛔ **Blocked** — 阻塞中（必附原因連結；解除後改回 In progress）

**「更新時間」是 heartbeat 欄**：認領者每次 commit / push / 開 PR / 走 review loop 一輪都要順手刷新此欄；超過 48 h 未動視為 stale，Lead 巡視時改回 🔵 Backlog（見 [DEVPLAN §10.4](DEVPLAN-SubagentFanout-20260620-0851.md#104-子代理-vs-lead-的責任分配)）。即使只是「review loop 還在等 Gemini」也要更新。
<!-- Same doc-naming pushback applies to the §10.4 link above. -->


---

## 主表

| ID | Wave | 範圍（獨占模組／檔案） | 狀態 | 認領者 | Worktree | 分支 | PR | 更新時間 |
|----|------|----------------------|------|--------|----------|------|----|---------|
| W1-A | W1 | `:decoder-native` libchewing → libbpmf.so | ✅ Merged | sonnet-A | — | feat/w1a-decoder-native | [#8](https://github.com/Bruce1986/BopomofoBruce/pull/8) | 2026-12-07 23:51 |
| W1-B | W1 | `:theme` Material You + 自訂相片背景 | 🟣 In review | sonnet-B | ../../worktrees/BopomofoBruce-w1b-coil | feat/w1b-theme | [#9](https://github.com/Bruce1986/BopomofoBruce/pull/9) | 2027-01-01 15:25 |
| W1-C | W1 | `:keyboards` 注音 4×10、符號、數字、密碼 | ✅ Merged | sonnet-C | — | feat/w1c-keyboards | [#10](https://github.com/Bruce1986/BopomofoBruce/pull/10) | 2026-09-16 15:56 |
| W2-A | W2 | `:decoder` JNI binding + 個人字典（Room） | ✅ Merged | claude-lead | — | 分五支：JNI、個人字典、整句轉換、接線、敏感欄位不學習 | [#16](https://github.com/Bruce1986/BopomofoBruce/pull/16)、[#20](https://github.com/Bruce1986/BopomofoBruce/pull/20)、[#21](https://github.com/Bruce1986/BopomofoBruce/pull/21)、[#23](https://github.com/Bruce1986/BopomofoBruce/pull/23)、[#28](https://github.com/Bruce1986/BopomofoBruce/pull/28) | 2027-01-01 15:14 |
| W2-B | W2 | `:ime` InputMethodService + Compose IME view | ✅ Merged | claude-lead | — | 分七支：處理鏈、預設 processor、部分上屏、插字鍵、英文鍵盤、核心、畫面 | [#13](https://github.com/Bruce1986/BopomofoBruce/pull/13)、[#14](https://github.com/Bruce1986/BopomofoBruce/pull/14)、[#22](https://github.com/Bruce1986/BopomofoBruce/pull/22)、[#29](https://github.com/Bruce1986/BopomofoBruce/pull/29)、[#30](https://github.com/Bruce1986/BopomofoBruce/pull/30)、[#31](https://github.com/Bruce1986/BopomofoBruce/pull/31)、[#32](https://github.com/Bruce1986/BopomofoBruce/pull/32) | 2027-01-01 06:04 |
| W2-C | W2 | `:settings` 設定頁 + FirstRun | 🔵 Backlog | — | — | — | — | — |
| W2-D | W2 | emoji 鍵盤 + 簡繁／字串工具（`:common` 例外擴充） | 🟣 In review | claude-lead | ../../worktrees/BopomofoBruce-w2-emoji-entry | 字串工具與 emoji 鍵盤已合併，鍵盤入口 feat/w2-emoji-entry 審查中；簡繁轉換待 owner 裁決 | [#12](https://github.com/Bruce1986/BopomofoBruce/pull/12)、[#19](https://github.com/Bruce1986/BopomofoBruce/pull/19)、[#36](https://github.com/Bruce1986/BopomofoBruce/pull/36) | 2027-01-01 17:10 |
| W2-E | W2 | 善解補充字典：取檔、評測、轉檔與啟用（`decoder-native/dict-src/bopomola/`、`decoder-native/scripts/build_eval_engine.sh`；[計畫](IMPROVEMENT_PLAN-20261207-0544-bopomola-dict.md)） | 🟣 In review | claude | ../BopomofoBruce-dict-eval | feat/bopomola-dict-eval | [#24](https://github.com/Bruce1986/BopomofoBruce/pull/24)（第 1 步）；第 2 步 [#25](https://github.com/Bruce1986/BopomofoBruce/pull/25)；第 3 步 [#26](https://github.com/Bruce1986/BopomofoBruce/pull/26)；第 4 步在 `feat/bopomola-dict-gates`，依序等前一支合併 | 2026-12-25 12:15 |
| W3-1 | W3 | `:app` wiring（手動 DI、Manifest 補完、整合） | 🟣 In review | claude-lead | ../../worktrees/BopomofoBruce-w3-wiring | feat/w3-app-wiring | [#33](https://github.com/Bruce1986/BopomofoBruce/pull/33) | 2027-01-01 17:10 |
| W3-2 | W3 | Beta 5 人試打 + P0 修 | 🔵 Backlog | — | — | — | — | — |
| W4-A | W4 | Privacy policy、README 上線版、Play 截圖／資料安全表 | 🔵 Backlog | — | — | — | — | — |
| W4-B | W4 | 無障礙最低限度（TalkBack） | 🔵 Backlog | — | — | — | — | — |
| W4-C | W4 | Macrobenchmark：冷啟動、打字延遲、電量 | 🔵 Backlog | — | — | — | — | — |
| W4-D | W4 | Internal track 上架 | 🔵 Backlog | — | — | — | — | — |

---

## Active worktrees

> 認領 / 開工時 append；merge 後刪。

- W1-B  ../../worktrees/BopomofoBruce-w1b-coil  feat/w1b-theme  PR #9  agent=sonnet-B  since=2026-08-10 15:03
- W2-D  ../../worktrees/BopomofoBruce-w2-emoji-entry  feat/w2-emoji-entry  PR #36  agent=claude-lead  since=2026-12-25
- W3-1  ../../worktrees/BopomofoBruce-w3-wiring  feat/w3-app-wiring  PR #33  agent=claude-lead  since=2026-12-25

> 註：本波三包的 STATUS 記帳由 lead 統一維護（三個子代理同時開工，避免同一檔案三方衝突）；子代理不改本檔。
> `.claude/worktrees/` 下四個 W0 殘留 worktree 仍在，其中三個含未提交殘值，見 [REVIEW-ProjectStatus-20260807-0209.md §三](REVIEW-ProjectStatus-20260807-0209.md)，撿完殘值後清除。

範例格式：
```
- W1-B  ../BopomofoBruce-w1-theme  feat/w1-theme  PR #12  agent=sonnet-A  since=2026-07-03 09:15
```

---

## Recently merged

> 最近 5 筆。再往前的搬 `docs/devlog/` 歸檔。

- W2-D2  feat/w2-emoji-keyboards  PR [#19](https://github.com/Bruce1986/BopomofoBruce/pull/19)  merged 2027-01-01 (squash)  commit=d1808cb
- W2-A5  feat/w2-no-learning-fields  PR [#28](https://github.com/Bruce1986/BopomofoBruce/pull/28)  merged 2027-01-01 (squash)  commit=10fd590
- W2-B3  feat/w2-ime-ui  PR [#32](https://github.com/Bruce1986/BopomofoBruce/pull/32)  merged 2027-01-01 (squash)  commit=6dbb724
- W2-A4  feat/w2-decoder-wiring  PR [#23](https://github.com/Bruce1986/BopomofoBruce/pull/23)  merged 2026-12-30 (squash)  commit=a9b96e5
- W2-D1  feat/w2-common-text-utils  PR [#12](https://github.com/Bruce1986/BopomofoBruce/pull/12)  merged 2026-12-28 (squash)  commit=ff4a8e1

範例（格式對齊現有列）：
```
- <ID>  <branch>  PR [#<N>](url)  merged YYYY-MM-DD by <merger> (squash)  commit=<sha7>
```

---

## Blockers

> ⛔ 狀態的包必在這裡留條目（為什麼卡、誰要解、ETA）。

- **W4-D（Internal track 上架）— LGPL-2.1 靜態連結尚未履行合規義務。**
  ADR-0006 走 Corrosion staticlib 路線，把 LGPL-2.1 的 libchewing 靜態連進
  `libbpmf.so`，換掉了 ADR-0001「動態連結故合規」的前提，但授權論證沒有跟著更新，
  repo 內也沒有任何 `NOTICE`／授權履行文件。**上架前必須先擇一完成**：依 LGPL §6(a)
  提供 relink 所需材料（或公開整個 repo），或改回 `cdylib` 動態載入。
  誰要解：owner（這是授權決策，不是實作決策）。ETA：未定，但為 W4-D 的硬前提。
  出處：[ADR-0006 K1](adr/0006-libchewing-rust-build-pipeline.md)。
  （列在這裡的理由：原本只記在 ADR 內文，認領 W4-D 的人若只看本表會完全看不到。）

---

## Lead 巡視紀錄

> 每週一次。檢查：stale Claimed (> 48 h)、無進度 In progress (> 7 d)、Blockers ETA。

| 日期 | 巡視人 | 動作 |
|------|--------|------|
| 2026-06-20 | Bruce | 初始化 STATUS.md，17 包全部 Backlog |
| 2026-08-07 | claude-lead（審查） | W1-A/B/C 幽靈認領（06-20 認領後 48 天無 heartbeat、worktree/分支從未建立）依 stale 規則退回 Backlog；全案審查報告見 [REVIEW-ProjectStatus-20260807-0209.md](REVIEW-ProjectStatus-20260807-0209.md)；續跑 vs 冷凍待 owner 拍板 |
