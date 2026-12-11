# 插件文件工作流夹具

新增可重复夹具 [PluginFileWorkflowModelDeviceTest](../../../app/src/androidTest/kotlin/com/hilex/app/plugin/PluginFileWorkflowModelDeviceTest.kt)。只使用自有合成会话、Provider、插件与工作区，清理由夹具负责；没有读取日常会话或配置。生产标准包解析、安装、Skill enablement、会话选择和权限服务配置均实际执行，所有模型动作仍经过现有 Dispatcher。

固定任务：发现/读取区域汇总 Skill；先读取不存在的主订单文件，按用户提供的 fallback 恢复；读取订单与退货 CSV；写入 JSON 汇总；读回输出，最后由夹具独立解析数字。
