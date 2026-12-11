# P2 SAF 间歇空来源 bounded diagnosis（2026-09-28）

当前测试在相同超时处会额外打印 `knownScopeIds()` 与 `liveSources()`；历史 r7 发生在该诊断加入之前，所以无法从旧日志还原“registry 已知但 live re-check 为空”还是“registry 本身为空”。

## 当前生产链路审查

当前实现没有第二个 SAF registry：

1. `AppFileServices` 建立单一 `SafGrantStore(filesDir/workspaces/saf-grants.json)`；FileManager 与 import/export 共用它。
2. `SafGrantStore.grant()` 以 tree URI 派生 opaque scope ID，更新内存 registry 并原子持久化。
3. `SafTreeScopeService.liveSources()` 对 `store.list()` 的每个 grant 调用 `SafTreeScopeResolver.liveScope()`。
4. resolver 每次重新校验 scope derivation、provider/root identity、root liveness 和 READ mode；任何 `ScopeNotAvailable` 都被映射为“不在 live source list”。
5. `ContentResolverSafTreeCheck` 使用 `ContentResolver.query()` 检查 root document；异常或 null cursor 都 fail closed。成功空目录仍视为 live。
6. `FilesScopeEffects` 在 SAF dialog 打开时只执行一次 `liveSources()` 投影。若 re-check 返回空而不抛异常，UI 合法地显示 `files-saf-empty`；直到 reload/panel reopen 才会再次取值。

因此“某次瞬时 ContentResolver re-check 失败 → 一次性 UI 投影为空”与历史症状相容，但当前没有证据证明它就是根因。尤其不能据此把上一次成功结果缓存成 authority：那会破坏 revoked/provider-gone 时 fail-closed 的安全契约。

执行窗口严格限定为四次当前 `FilesImportExportUiTest`：

- 不改 `SafGrantStore`、`liveSources()`、ContentResolver liveness 判定或 UI 缓存；尤其不以缓存旧成功来源换取表面稳定。
- 历史问题继续作为 known limitation。若再次复现，当前测试会保留语义树，并在 timeout catch 读取 `knownScopeIds` + `liveSources`；应优先区分：registry empty、registry known/live empty、registry known/live recovered 三种情况，再决定是否需要 provider/query 时序诊断或最小修复。
