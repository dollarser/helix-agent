# 插件市场设备与真实模型补验

## 验收路径

1. 导入Claude市场索引及目录内插件包，验证目录添加不安装；安装取消不提交；安装、会话选择和目录删除各自独立，删除目录保留安装及会话选择。
2. 通过真实Compose市场界面预览、确认版本2.0安装、展开详情并进入会话，核对回调携带准确安装ID。中英文320dp/大字体搜索、筛选及实际拼音候选/中文提交独立验证。
3. Developer及真机：市场内Codex格式Skill/MCP包走原安装器，显式启用内容、配置真实loopback JSON-RPC握手、选择会话；真实Qwen读取Skill、发现并调用当前Helix MCP名称，最终文本包含工具真实返回的SYNTHETIC_READ_OK。另有原Dispatcher纯Skill、MCP首次审批与取消选择后网络零调用检查。
4. Standard不能切换Advanced或访问loopback MCP，按既有ADR边界验证市场与独立导入Claude格式Skill；真实Qwen读取合成CSV，尝试缺失主输入后用授权备用输入恢复、写出并读回JSON，独立校验East=140、West=100、total=240。不是放宽LAN策略来让夹具通过。
