# 主 worktree 集成：2026-09-28

所有者要求把 `codex/tool-discovery-eval` 合并到主 checkout 的 `refactor/clean-slate-engine`，未要求推送或设备测试。

## 归属与保全

- 主目录起点 `a6d84707`，包含 Mobile Use Plugin MVP `019699e0` 和插件路线文档；源分支起点 `8f26b704`，包含工具发现、精确文件提示和评测记录。
- 本轮已验证改动形成源提交 `79e0d6a8`：操作权限、无进展保护，连同此前尚未提交的系统设置授权、恢复、滑块和预算改动。
- 合并前分别保存两个 worktree 中未提交路径的内容、校验摘要、HEAD、工作区与暂存区补丁。
- 对照当前源文件、源分支历史和 diff 判断重叠文件归属。独立的 `isolate-public-eval-work.py` 保留在原工作区。
- CLI DNS 缓存测试需要连续两次相同查询来验证缓存命中。合并时恢复被自动去重误删的第二次查询。

## 冲突与验证

在源 worktree 合入主分支，再把主目录快进到合并结果。AutomationTools 两个文件的冲突保留 PluginOrigin 与本轮版本/说明/滑块 schema；自动合并的 AutomationModule 保留插件注册和设置授权 UI。新增插件测试夹具的旧 RiskLevel/baseRisk 参数同步移除；不删测试断言，不改变插件权限来源。

```sh
./gradlew spotlessCheck test detekt \
  :app:lintConsumerDebug :app:lintDeveloperDebug \
  :app:assembleConsumerDebug :app:assembleDeveloperDebug \
  :app:assembleConsumerDebugAndroidTest :app:assembleDeveloperDebugAndroidTest --continue
./scripts/check-all.sh --source
git diff --check
```
