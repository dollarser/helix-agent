# Mobile Use 授权状态与恢复交互

## 发现与修正

DeviceAccess 原来将本应用无障碍配置集合和全局 ACCESSIBILITY_ENABLED 同时用于授权判定。AOSP 全局值反映正在处理事件/UiAutomation 的系统运行状态，不能证明本应用授权撤销。现在授权读取组件配置，连接读取 AccessibilityManager 的系统绑定服务列表；实际 Mobile Use 执行仍要求自身连接和操作级能力，不从授权存在推导执行就绪。

授权页区分未授权、已授权未连接、可用和检查失败；断连提供系统设置恢复入口和简短操作指导。无障碍、Shizuku 前台查询在工作线程执行，取消正常传播，失败清除旧状态。Root 已有缓存授权时点击连接已启用功能；当前拒绝改为显式请求授权，宿主连接不禁用其他消费者的修复入口。授权仍授予 Helix 应用，消费者保持各自服务和范围。

Mobile Use 展示包装器按真实会话范围、取消、期限、锁屏与对应操作能力提供具体拒绝原因。旧非空范围身份失配优先于断连，取消优先；隐藏浮窗后复查，被接管时释放隐藏租约且不执行。委托执行器失败继续传播，不假造成功或回滚；应用发现仍保持无需屏幕服务的部分能力。

```sh
./gradlew spotlessApply
./gradlew spotlessCheck detekt test :app:lintConsumerDebug :app:lintDeveloperDebug :app:assembleConsumerDebug :app:assembleDeveloperDebug :app:assembleDeveloperDebugAndroidTest -PincludeSpikes=true
./scripts/check-all.sh --source
./scripts/check-docs.sh
```
