# Notion 自然到期刷新与重启复用

先核对设备时间，以设备 SDK 的正常刷新窗口为准。

在既有 SDK 提前 60 秒的窗口内，比较 prepare 前后的 issuedAt 和 issuer/resource/client/redirect 绑定；分别核对审批拒绝时零业务请求、批准后返回指定页面。

force-stop 后用不同 PID 再运行，从 SecretStore 读取新的期限，并重新检查审批与只读业务结果。

AppOps 对比权限模式，排除随时间变化的 rejectTime。按进程归属从 logcat 采集安全日志；instrumentation 结果流不包含 System.out。

[HXA-126](../../development/tasks/HXA-126.md)。
