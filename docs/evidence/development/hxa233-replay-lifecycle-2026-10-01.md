# HXA-233 回放生命周期：实现与主机验证

## 生产实现

- Antigravity 请求封装新增可信宿主会话归属；实际传输与写前日志使用同一 payload/hash。短期探测明确为 ephemeral，模型不提供归属。
- 私有 Runtime 保留签名 parts，向宿主只提供每页最多 32 项的 opaque 身份、内容指纹、归属和字节数。已有同调用身份不能覆盖另一账号/模型或签名内容；不恢复 LRU。
- 宿主事务内检查全部保留会话和 TOOL_CALLS 历史，包含归档、分支及被替代/压缩前行。活跃会话保护结果交付至历史发布之间的间隙；历史损坏或超限不进入删除。
- Runtime 在提交/ACK 共用锁内检查活跃和未确认结果，复核候选文件指纹后才删除。取消请求、丢失回执、清理成功与任务成功分开。单物理维护通道无队列；超时的非协作 IPC 未退出时不会无限新增工作线程。
- 永久删除会话后尝试一页清理；仅归档不清理。Developer 存储统计提供显式检查/继续分页入口，Consumer 不加载订阅 Runtime。回执丢失显示结果未知并隐藏未经确认的删除数字；重试重新读取清单。

## 本轮修复与边界

分页使用 nullable 起点，避免漏掉空 ID 的极端历史行；元数据数值类型、总量溢出、重复/倒退游标、部分 Binder 回执、符号链接和超大文件都有拒绝或保留路径。顺带将上下文说明中的字面百分号资源标记为非格式化文本，保留中英文原内容。

旧记录没有 owner 时，只要还有会话就保守保留。异常文件、未知命名/临时文件不被当成可删除证据。每页检查有行数、字节和目录扫描上限，不宣称全量自动垃圾回收或无限历史性能。宿主引用检查与 Runtime 删除不是跨进程事务；现有历史引用、当前会话归属、在途任务和精确候选复核共同防止正常生产路径错误回收。共享应用 UID 仍不是恶意代码隔离。

## 主机验证命令

联合命令经共享 host slot：

```bash
python3 scripts/with-host-slot.py -- ./gradlew test detekt spotlessCheck \
  :app:lintConsumerDebug :app:lintDeveloperDebug \
  :app:assembleConsumerDebug :app:assembleDeveloperDebug \
  :app:assembleConsumerDebugAndroidTest :app:assembleDeveloperDebugAndroidTest \
  :runtime:cli-client:assembleDebugAndroidTest --continue --console=plain
```

## 复跑入口

- `bash scripts/check-all.sh --artifacts`
- `bash scripts/check-all.sh --source`
