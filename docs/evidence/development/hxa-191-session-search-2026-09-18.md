# HXA-191 会话搜索切片证据：有界标题/正文搜索与四象限设备验收（2026-09-18）

本切片涉及 HXA-191 会话搜索。

- **无 schema 变更 = 已验证的缺失**：`MessageDao.contentSearchCandidates(limit)` 是新增只读 JOIN 查询（`ORDER BY s.createdAt DESC, m.sequence DESC LIMIT :limit`），不改任何表/索引/迁移文件；`HelixStorage` 仅新增只读 `sessionSearch` 仓储入口。候选 = 任何非空且有 `contentRef` 的正文；内容匹配是仓储（非查询）职责。
- **不在 Compose 主线程扫全量历史**：`ChatService.searchSessions` 先写查询态、`workScope` 200ms 防抖后再扫描、一次性写回（query+hits+scanned+skipped+truncated）；范围行（`chat-session-search-scope`）显式呈现「已检索 N 条正文」，不默默只搜当前页；截断时 `truncated` 置位并呈现范围。

## 本轮新增测试（实现要求，非既有证据）

1. `core/storage/src/test/kotlin/com/helix/core/storage/repository/SessionSearchRepositoryTest.kt`（宿主单测 **12 例**，假 DAO + 真实 `FileContentStore`）：
   - 标题命中大小写不敏感且仅 `TITLE`、无片段；正文命中给出有界片段（`…` 前后省略、含 needle）；标题+正文同中报 `{TITLE, MESSAGE}`；
   - 归档会话 `isArchived`；无命中空 hits 但仍计 `scannedMessages`；空白查询不读取、直接空结果；
   - 候选上限触发 `truncated` 且命中按会话去重；扫描偏新会话、会话内偏新消息；
   - 超尺寸正文跳过且继续（`skippedMessages`）；不可读正文（孤儿 contentRef）跳过不失败；`maxHits` 截断到最新会话；
   - 越界参数（负候选 / 0 字节 / 0 hits）fail-closed。
2. `core/storage/src/androidTest/kotlin/com/helix/core/storage/SessionSearchQueryDeviceTest.kt`（Room 设备查询 **4 例**，真数据库 + 真内容文件；每例 `deleteDatabase` + 删内容目录建全新 fixture，避免已安装 APK 跨 run 保留数据）：
   - `searchCandidatesAreLimitedAndOrderedNewestSessionFirst`：候选 = 有 `contentRef` 的正文（内容匹配是仓储职责），限 2 取最新会话的最新两条消息，无界取全序（最新会话 → 会话内最新消息）；
   - `messagesWithoutContentAreNeverCandidates`：空白正文（无 `contentRef`）永不成候选；
   - `searchMatchesTitleAndBodyWithArchiveState`：归档会话 MESSAGE 命中带片段；纯标题查询 2 命中（最新在前）且片段为 null；
   - `smallCandidateCapTruncatesAndStatesTheScope`：小候选上限 → `truncated`、`scannedMessages=2`、片段取最新正文。
3. `app/src/androidTest/kotlin/com/helix/app/ui/SessionSearchDeviceTest.kt`（app 真实 UI **7 例**，两阶段重启协议同 TaskJourneyDeviceTest / D8 已接受形态）：
   - `searchShowsTitleHitsAndMessageHitsWithSnippets`：标题命中（进程级 service 态主证）+ 正文命中带片段（主证）+ 范围行（UI 辅证）；
   - `searchGroupsArchivedHitsSeparatelyFromActive`：归档/活跃分组互斥；`searchShowsTheEmptyStateWithoutAMatch`：空态；
   - `clearingTheSearchRestoresTheSessionList`：清空恢复列表 + service 态复位；`openingAResultCancelsTheSearch`：打开结果即取消搜索、返回列表未过滤；
   - `searchStateSurvivesActivityRebuilds`：活动重建（旋转等价；portrait-locked AVD 上 `recreate`×2）持久；
   - `searchStateIsFreshButSeedsSurviveAProcessRestart`：**真实进程重启**——setup 运行仅执行本方法（其余 6 个 UI 面 `assumeTrue` 跳过、`@Before` 不 seed），断言新进程无 in-memory 搜索态、seed 固定 id fixture、写 PID 标记并 `Process.killProcess`；verify 运行（`recoveryPhase=verify`）断言新 PID ≠ 标记 PID、持久 seeds 可读、搜到 `sunrise`→alpha 命中。

两阶段重启协议：setup 运行仅执行 `searchStateIsFreshButSeedsSurviveAProcessRestart`（其余 6 个 UI 面 `assumeTrue` 跳过、`@Before` 不 seed），该进程断言 `sessionSearch.value.query==""`（新进程无 in-memory 搜索态）、seed 固定 id fixture、写 PID 标记并强杀；verify 运行（`recoveryPhase=verify`）断言新 PID ≠ 标记 PID、持久 seeds 可读、搜到 `sunrise`→alpha 命中。`closed.json`（`{"pid": …, "exit": 0}`）与 `owner.json`（自有 pid + serial + AVD）留痕。

- **深色主题不在本轮范围**：HXA-191 的深色主题（统一跟随系统/用户选择与持久化、三语言/对比度/大字体）未做；本切片只覆盖「会话搜索」，故 **HXA-191 整体仍待实现，不写完成记录**。
- **无 schema 变更（已验证的缺失）**：本轮不改任何 `@Database` 版本、迁移或索引；`contentSearchCandidates` 是新增只读查询，`HelixStorage.sessionSearch` 是新增只读入口，复用既有 `SessionDao`/`MessageDao`/`ContentStore`，**无第二会话状态源**。
- **测试框架产物（非 app 缺陷）**：`collectAsStateWithLifecycle()` + v2 compose 规则 `EmptyActivity` 跳板在后台化 activity 时冻结状态收集，可致片段行在后台帧上未 compose；片段改以进程级 service 态（命中行渲染真源）为主证。不改 `collectAsState()`（会改变 app 电池行为，超范围）。
- **after-script 修正（本轮脚本，非 app 代码）**：AGP 9.x 的 connected 结果 XML 按「设备 + 包」命名（如 `TEST-Helix191_API36(AVD) - 16-_core_storage-.xml`）而非测试类名，原 glob `TEST-{class}.xml` 命中不到（此前因 Gradle 步先失败而未暴露）；改为宽 glob + 提取本类 `<testsuite>`，并在跑前删除旧结果 XML 以防 Gradle 复用旧产物判过（`run-191-storage-connected.py`）。

## 复现入口

```bash
# 四象限之一（独占 AVD/端口，顺序执行 consumer36→consumer29→developer36→developer29）
bash scripts/debug/2026-09-18/run-191-search-device.sh <consumer|developer> <29|36> <port> <output-dir>
# storage connected 查询测试（矩阵 after-script 亦自动调用）
python3 scripts/debug/2026-09-18/run-191-storage-connected.py <serial> <output-dir>
# 门禁
./gradlew spotlessCheck detekt test
bash scripts/check-all.sh --source
bash scripts/check-all.sh --artifacts
git diff --check
```
