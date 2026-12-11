# 自有设备日志持续采集收尾

原runner仅在instrumentation完成后读取最后2000条；HXA-262已观察到较早摘要指标消失。现有runner改为测试前启动同一owned serial的标签过滤logcat，直接持续写原字节；不清设备日志、不扩大系统缓冲、不修改安全权限。原文件名/证据解析保持，新增capture PID/退出码及stderr诊断；结束、超时、取消均只关闭自有采集句柄，提前死亡不假装成功。0.3秒结束排空为有限等待，不承诺ADB断连或磁盘故障时日志零丢失。

方法参考[Android logcat循环缓冲与过滤](https://developer.android.com/tools/logcat)，采用现有工具及生命周期，无产品框架/竞品代码采用。
