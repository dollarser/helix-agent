# README 双语、文件工具回填与视觉验证

日期：2026-10-01。工作树定向验证，未提交/推送；不是全量产品或发布验收。

## 问题与实现

- README.md 保持默认中文；README.en.md 提供对应英文，顶部相互导航。两版保留开发预览、下载、数据库不兼容清空记录及升级前导出提醒。
- 最近两次用户报告的 files.list：工具 durable 状态 COMPLETED，结果 SUCCEEDED 且 verified=1；所属 Turn 在下一次模型请求阶段 FAILED/PROTOCOL。日志 START 后 EXCEPTION、未到 ENCODED，确认是本地编码而非列目录权限或远端账号封控。
- 私有原始参数的 path 为相对路径，Harness 已按会话 Workspace 绑定为 scoped path。Antigravity 回放比较原始与 canonical 业务参数，错误拒绝合法规范化。
- 修复保持原始私有记录完整性、账号/模型/调用身份及名称检查；协议签名保留，function args 使用 Harness 的 canonical business args，剥离展示字段。适配器不重新决定 Workspace/权限。这是共享回放修复，覆盖同一路径规范化链路，不能据此宣称每个工具均已实测。
- RealToolVisionDeviceTest 支持显式指定现有 provider/model，默认仍用本地 SGLang；增加 files.list 前置步骤、合成浏览器截图场景及真实像素结果断言。只批准测试 tab 的截图和测试会话图片披露，不授予全局权限。临时 SGLang provider 与测试 tab 在 finally 清理；合成会话可保留用于诊断。
