# 对话交互与工作台分支收敛

日期：2026-09-22。所有者授权整合其他分支的必要成果，并清理无独立内容的分支及worktree。候选完成联合验证后，已将本地main从 `645fa680` 快进到 `b7c4c0b4`；本记录的后续提交只收口整合和清理结果。

## 整合范围

- `codex/hxa-216-input-delivery`：214/215联合修复、216 Queue/Steer及恢复、129实施准备和217成本预评估；基线 `7a42bcd4`。
- `codex/ui-interaction-refactor`：218会话工作台与219产物预览；基线 `0fb77a2d`。合并提交 `3838d478` 保留持久草稿/Queue状态和产物预览两个插槽，合并三语言资源及fork状态等待，不用一侧覆盖另一侧。
- `codex/conversation-convergence`：`240e6cce`的代码修复已等价cherry-pick为`a99416b5`，`6d0c8b43`已整合为`7742a8f8`。核对恢复脚本字节完全一致，差异仅216后续决策/任务进度；`1e255708`只补齐已整合历史的祖先关系，不恢复旧状态文案。

整合前已记录 main 原有 29 个路径的内容、删除状态、HEAD、补丁及哈希。其中本轮生成的归档脚本随后移入集成分支提交；其余28路径逐字未变，已再次核对快照。原有stash不清理，未提交内容不被当作无用文件删除。

HXA-216 将忙时附件改为持久 Queue。附件测试据此核验持久归属、重复确认复用输入身份，以及当前 Turn 完成后恰好交付一次。

实际命令（均在集成工作树，构建与设备命令由 `with-host-slot.py` 串行调度）：

```sh
./scripts/check-all.sh --all
./gradlew spotlessApply spotlessCheck detekt :app:assembleConsumerDebugAndroidTest :app:assembleDeveloperDebugAndroidTest
python3 scripts/debug/2026-09-22/accept-branch-convergence.py --scope 216 --first-port 5620 --output build/branch-convergence-20260922/matrix-r2
python3 scripts/debug/2026-09-22/summarize-branch-convergence.py build/branch-convergence-20260922/matrix-r2
./scripts/check-all.sh --source
```

main独立文档WIP通过快照和额外安全stash保全，快进后恢复28路径并逐项核验；README、状态、工作计划采用审阅后的三方文档合并，深度复审仅修复已关闭任务链接并注明历史基线，UI研究保留已实施版本。原始内容仍在快照/stash，未混入本轮提交。

## 保留的独立分支

`BioHelix`包含独立产品材料及未跟踪文件，不属于本次Helix功能整合；保留分支及worktree。`v0.0.1`承载历史决策，不作为废弃分支删除。

`codex/browser-redesign`的`80c62295`、`39985854`暂不合并，保留源码与worktree。只读审查发现：

| 优先级 | 阻断或待修复问题 | 最小处理与验证 |
| --- | --- | --- |
| P1 | 新建标签从tryNewTab改为抛异常的newTab，按钮不限制容量 | 恢复非抛异常准入，覆盖满额普通/无痕新建 |
| P1 | 所谓无痕仅跳过history.json，仍共享默认Cookie/DOM storage/cache | 明确并验证隐私契约，或准确命名为不记录历史，不能声称站点数据隔离 |
| P2 | BrowserStorage吞掉IOException，UI先显示成功；rename失败后覆盖复制不原子 | 明确失败结果并保留旧文件，覆盖空间不足和提交失败 |
| P2 | 页面完成及书签/脚本动作在主线程同步写整个文件，字段无字节边界 | 串行IO和有界内容，覆盖大数据与写入失败 |
| P2 | 惰性WebView创建前设置无图模式不生效，桌面模式未在新宿主恢复 | 创建时应用逻辑配置，验证新标签和重建 |

分支中未新增Agent工具或特权JS bridge；脚本IIFE不是隔离执行世界，不能据此宣称Tampermonkey兼容或隔离。这些问题属于保留的候选分支，不描述成main已上线缺陷。

## 清理与证据保全

旧归档3391个文件逐一复核，源/目标缺失及SHA错配均为0。新增convergence归档1320文件、4,635,836,692字节，UI归档647文件、2,095,427,803字节；均验证文件集合与SHA。connector-install-design无build，按祖先关系和干净状态清理，不伪造归档证据。

当前集成树另归档2,461文件、6,604,965,596字节，文件集合及SHA全部一致。机器配置另存忽略目录，生成缓存可重建。

所有删除均先核实main祖先关系、工作树无未提交文件与证据归档，使用普通 `git worktree remove` / `git branch -d`，未强制删除。共清理11个worktree、15个本地分支（含本轮临时收敛分支）：

- 先前已整合：acceptance-199-206、connector-install-design、compaction、hxa-126、session-fork、small-model-preparation六个worktree及对应分支，另删无worktree的marketplace-catalog。
- 本轮整合后：conversation-convergence、hxa-214、hxa-215、hxa-216、ui-interaction-refactor五个worktree；删除conversation-convergence、hxa-214-core、hxa-214-ui、hxa-215-revision、hxa-216-input-delivery、marketplace-ui-tests、ui-interaction-refactor及临时branch-convergence-20260922八个分支。

最终保留main、BioHelix、browser-redesign三个worktree；本地分支另保留历史 `v0.0.1`，共四个。远端分支和原有stash未删除，独立文档WIP仍保持未提交。

物理设备、真实账号及发行范围仍沿各任务保留；本轮未推送、未执行远端CI或发布。
