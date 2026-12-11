# Antigravity 登录失败定位

修复：浏览器回调的授权码只在进程内暂存，登录 Activity 恢复前台后才启动令牌交换。一次性取出，取消/销毁清除，保持原 state/PKCE 校验；不自动重放已发出的请求，不关闭系统网络保护。主机测试覆盖后台等待、前台立即处理、重复 resume 只执行一次、取消后不执行。补充诊断仅记录允许列表中的错误分类和 HTTP 状态，不打印响应、URL 或令牌；登出标签修正为 Antigravity。

## 登录后模型不可选

代码核对发现流式 endpoint 遗漏 `?alt=sse`，与 SSE 解码器不匹配；本地参考适配器 `dsh-plugin-subscriptions` 的 endpoint 明确带该参数。修正查询参数，新增真实 Request 查询断言。这解释了一个具体协议缺陷，实际账号修复效果仍待另一次授权复验；不绕过失败状态或账号权限。

## 真实生成根因与修复

合法 MAX_TOKENS 的空结果曾被误分为 PROTOCOL。将单次基础生成预算提高至 2048 tokens，仍只发一次无工具合成短请求，不自动追加付费重试。空 length 结束独立记录 OUTPUT_TOKEN_LIMIT；空 stop、畸形流、缺少终止及真正模型错误仍失败。固定枚举诊断不记录响应正文、请求体、账号身份或凭据。

## 冷启动模型标识

重开时消息保留，但输入区曾显示“选择模型”。根因是会话投影先于 Provider rows 完成，ChatService 只监听 contextRevision，没有在 rows 就绪时重投影。现在合并监听两者，不改持久绑定和准入规则。修复后的 Developer 单元测试、应用/AndroidTest APK、格式化及 detekt 通过；安装后冷启动恢复同一模型标签和已生成消息，无额外账号请求。补充设备回归：修改来源显示名称后，已打开会话无需重开即刷新，同时保留原模型 ID。

设备命令：`adb -s <owned-api36> shell am instrument -w -r -e class com.helix.app.chat.ChatSessionLifecycleDeviceTest#providerRefreshUpdatesOpenConversationWithoutReopeningSession com.helix.agent.developer.test/com.helix.app.HelixAndroidJUnitRunner`。
