# HXA-197 有界字节缓冲与门禁修复

日期：2026-09-20。范围是 proot-core 的 PTY 传输基础及独立探针维护；生产会话服务、Binder、终端页面尚未接线，不关闭 197。

## 实现

- `PtyOutputBuffer`：固定 256 KiB 环形内存，单次追加/读取最多 8 KiB；原始 UTF-8/ANSI 字节不提前解码。游标绑定 session/generation，拒绝外来、畸形和未来游标。慢消费者收到近期内容与显式缺口；重读未被覆盖的数据不改变字节。UI 后续需在缺口处重建解析器并提示，不能隐瞒丢失。EOF 只代表输出排空，不能结算进程或执行占用。
- `PtyInputBuffer`：同时限制 32 KiB 与 64 块，每块最多 8 KiB。整块复制接收或拒绝，不截断粘贴；单 writer 在队列外另持有至多一块。关闭返回被丢弃的待写字节数并拒绝新输入，不声称已停止在途 native 写入或 shell。
- 两类均不持有授权、不创建线程、不访问文件，不替代 session owner、持久身份或 Runtime 结果对账。后续服务负责校验当前写连接、处理部分写入和通信不确定性，禁止自动重放。

将探针迁至标准 `src/main`、`src/androidTest` 包目录并更新复制脚本，使其接受原有格式与静态检查；重写返回结构并拆分长行。回收测试必须主动触发 GC 才能检查 native callback 强引用释放，沿用项目诊断测试惯例，只在该测试函数标记 `ExplicitGarbageCollectionCall`，保留 20 个对象全部回收的断言。没有修改全局 detekt 配置、移除测试或缩小测试数量。

`PtyBuffersTest` 按绝对偏移核对跨页 UTF-8/ANSI、环形覆盖和并发读写。慢读可收到显式缺口，错误 generation、静默丢字节、EOF 后追加和超出输入预算均应被拒绝。

## 复跑入口

- `./gradlew spotlessCheck`
- `./scripts/check-all.sh --all`
- `./gradlew :app:assembleDeveloperDebugAndroidTest`
