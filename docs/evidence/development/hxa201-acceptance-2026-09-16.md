# HXA-201 验收证据与边界

## 功能映射

| 要求 | 实现与验证 |
| --- | --- |
| 允许/询问/禁止与恢复默认 | 同一 ToolApprovalSettingsModel/PreferenceService；选择 GLOBAL、SESSION、WORKSPACE，恢复只删除选定范围，继承 DENY/ASK 不被较窄 ALLOW 覆盖 |
| 设置与执行一致 | 生产组合根将持久会话目录接入偏好 source；设置、工具曝光、Dispatcher 共用该 source；真实 Room 与执行器断言验证会话隔离和 Workspace 适用范围 |
| 来源与实际结果 | 设置行展示状态及规则来源，变更流刷新；卡片明确保存 GLOBAL，保存结果与本次批准分离；null/异常/失效契约不显示成功 |
| 旧卡与高风险 | 呈现 contractHash 随回调传递，旧契约 ALLOW 拒绝；动态风险 L2/L3 隐藏未来 ALLOW；保存 DENY 后批准旧卡不能执行 |
| UI 与生命周期 | 三语言、深色、2x 字体、360dp/宽屏响应式；真实 Activity recreate 恢复搜索/范围和持久设置；真实不同 PID 重启保留 ALLOW |
| 停止与审批回归 | 通过 ChatService.send/stop 创建并停止请求，检查迟到批准无法重新启动调用。 |

## 主机门禁

主机检查使用 JDK 17 和项目锁定的依赖。

```sh
./gradlew spotlessApply spotlessCheck detekt \
 :core:model:test :core:policy:test :core:agent:test :tools:framework:test \
 :core:storage:testDebugUnitTest \
 :app:testConsumerDebugUnitTest :app:testDeveloperDebugUnitTest \
 :core:storage:assembleDebugAndroidTest \
 :app:assembleConsumerDebug :app:assembleDeveloperDebug \
 :app:assembleConsumerDebugAndroidTest :app:assembleDeveloperDebugAndroidTest \
 :app:lintConsumerDebug :app:lintDeveloperDebug --continue --console=plain
```

## 模拟器恢复方法

```sh
python3 scripts/debug/2026-09-15/run-hxa201-acceptance.py
```

恢复测试直接使用 `am instrument`，跨轮保留应用数据。每轮只关闭 runner 自建的模拟器。用真实点击、Room 和执行器断言检查审批操作，用独立的 Activity recreate 用例验证重建。


比较基线与候选时，对两份源码使用相同 runner、API、flavor 与测试选择。历史基线准备脚本的退役背景见[整理摘要](historical-version-retirement-2026-10-10.md)。
