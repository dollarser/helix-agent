# HXA-231 R1：原子工具绑定主机验收

## 主机验证

```sh
python3 scripts/with-host-slot.py -- ./gradlew spotlessCheck detekt -PincludeSpikes=true test \
  :app:testConsumerDebugUnitTest :app:testDeveloperDebugUnitTest \
  :app:lintConsumerDebug :app:lintDeveloperDebug \
  :app:assembleConsumerDebug :app:assembleDeveloperDebug \
  :app:assembleConsumerDebugAndroidTest :app:assembleDeveloperDebugAndroidTest
```

## 反例覆盖

- AtomicToolBindingTest：并发批次读写、重复/跨 owner 冲突、删除/替换、无关更新、原样重复发布、稳定安装身份与进程 incarnation 分离、持久准备失败保留旧集合、准备期间读/准入不中断、拒绝递归发布、生产方可变集合不能修改已发布契约。
- ModelToolBindingsTest / RequestContextManifestTest：只按实际曝光名称解析，alias 不能伪造内部名，空工具面和无绑定 schema 拒绝、旧请求保持旧引用、manifest 记录和控制字符转义/大小边界。
- ToolDispatcherTest / ToolSchedulerTest：审批中替换不执行/不消费旧证明；无关发布不误伤；排队旧 read 被替换为 write 后拒绝而非套用旧 footprint；冻结的缺失绑定不会变成后来注册的同名工具。
- PluginRegistryTest：最后一项发生碰撞时，前面的候选也不发布，原快照和已安装列表保留。
- 三 Provider encoder 测试：增加 host BindingRef 前后的 wire 字节完全一致；无内部绑定元数据外发。
- McpToolDiscoveryTest：精确全名/名称命中优先；零命中保留仍可用窗口，并清除已撤销、替换或模式不再允许的项。
- 旧工具注册测试、双渠道设备夹具均迁移到统一 Binding API；删除反射修改独立实现表的路径。

## 快照与执行身份边界

- 复查发现发布候选仍可能引用可变 schema/能力集合，已加入深复制/不可变快照测试。A2A 提交保持内容发布锁先于 Room 的既有顺序，未新建第二套清理或执行 owner。
- 远端 implementationRevision 是连接/声明身份摘要，不证明远端代码未改变。旧 executor 只随在途工作存活，Registry 不保存历史版本链；真实服务重连/进程骤停仍须后续明确授权的有界设备/服务测试。
- 本轮不调整 64-tool 上限、审批/权限范围、effect owner 或 UNKNOWN 事实；不启动 R2/J1、完整插件生命周期及新的 Activity IA。
