# HXA-274：插件就绪投影与恢复导航验收

## 实现与采用的设计

- PluginReadinessSnapshot同源提供UI与请求装配的事实：组件来源、安装revision、配置是否保存、当前配置是否已加载、会话选择和本请求资格。MCP比较实际bridge的endpoint/账号引用/启用配置；旧连接不证明新配置生效。Mobile Use复用宿主配置与后端只读事实，Browser只检查现有host，不创建WebView或注册新插件。
- 一次投影统一读取Skill清单及当前调用资格，避免按组件重复加载。内容可用与模型本请求可读分开；用户专用内容未由可信输入激活时显示REQUEST_UNAVAILABLE。模型目录不授予工具权限，执行仍由Dispatcher重新准入。
- UI删除原因字符串判断，缺项先解释再由用户进入现有恢复入口；取消不选择、不保存。部分Skill可用不因MCP未连接而整体禁用。版本、后端、endpoint提供方与账号引用收进默认折叠详情，变更提示下一请求生效。
- TurnRecoveryActions返回携带会话/Turn/原因/目标类型的数据，重新检查Room事实和准入；ChatScreen只处理本次点击返回的当前目标。删除服务持有页面导航回调，不新增事件总线。页面旋转、重订阅不重放，切换会话后旧目标拒绝。

参考[Claude Code插件故障指引](https://code.claude.com/docs/en/plugins/troubleshooting)：组件配置失败应明确说明原因并保留其余组件；参考[Android UI events](https://developer.android.com/topic/architecture/ui-layer/events)：页面拥有导航，业务检查提供可消费数据。Helix保留现有Room/权限owner，不引入桌面端自动服务启动或整包授权。

## 验证方法

完整命令：

```sh
./gradlew spotlessCheck detekt test :app:lintConsumerDebug :app:lintDeveloperDebug :app:assembleConsumerDebug :app:assembleDeveloperDebug :app:assembleDeveloperDebugAndroidTest :app:assembleConsumerDebugAndroidTest -PincludeSpikes=true
./scripts/check-all.sh --source
```

新增/保留断言包括：部分可用、保存不等于加载、未选择、实际请求资格、MCP目标与账号变化、旧恢复目标身份失效、取消、原非自动重放和权限边界。没有放宽全仓门禁。

包声明 endpoint 不代表已有保存的连接。夹具验证安装后尚未保存，再经生产 `registerDisabled` 显式配置并验证仍未连接。

Browser这里只读host状态；统一原生贡献由276承接，资源释放由277承接。274不是Root/Shizuku/无障碍操作成功或真机黑屏闭合的证明。完整OEM、长期生命周期及真实认证仍需独立有界验收。
