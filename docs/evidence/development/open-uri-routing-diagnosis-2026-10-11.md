# android.open_uri：已安装应用与链接处理诊断

## 修正与取舍

工具描述明确安装不保证进入 App，完整URL路径、域名批准和用户默认值决定处理器；opened 只表示系统接受启动，不证明实际应用或页面加载。要求观察后再报告成功；若目标是打开应用本身，使用当前可用且已授权的 ui.apps / ui.launch。outputSchema 中 status 的说明同步明确该边界，输出字段、状态值、HTTP(S)限制、执行与授权逻辑不变。

核对[Android 官方 Deep Links 说明](https://developer.android.com/training/app-links/create-deeplinks)：Intent filter 可按路径匹配，Android12+网页链接按域名批准与默认处理规则路由。参考既有 Agent 的结果验证原则，本阶段是现有工具事实说明纠正，无新增执行功能或参考代码复制。
