# 会话交互、上下文与工具时间线验证

日期：2026-10-10。范围为 [HXA-271](../../completion-records/HXA-271.md)，Owner授权模拟器、现有Qwen与分阶段提交；本轮真机验证/更新 not requested。参考来源、选择与估算边界在任务及现有权限/Agent ADR，不新建执行框架。

## 改动与复现

1. Mobile Use 执行或等待审批时点击“查看会话”：只导航原会话；继续执行资格不变。“接管”仍停止。进入任意恢复中的Helix对话页（含空白草稿）隐藏浮窗，离开恢复原任务投影；不修改权限与物理执行槽。
2. 点击上下文指示器：只显示上限与占用。占用采用已确认输入加采样边界后实际保留surface估计，显示≈；旧边界未知显示≥输入，未知不伪装零；原预算和压缩准入不改。
3. 发起“先说明、写文件、再说明、读回、最后回复”的任务：文本/工具按持久消息sequence及原批次index交错。工具逆序完成、审批更新和重开保持位置；搜索按每条实际节点定位。
4. 默认工具展示动作/目标/状态，完整请求、结果、调用标识、时间和诊断展开查看。审批默认显示实际待操作内容和必要外发目标，原请求完整事实展开仍可查；批准/拒绝身份与一次消费语义保持。

主机全仓命令：

```sh
./gradlew spotlessApply spotlessCheck detekt test \
  :app:lintConsumerDebug :app:lintDeveloperDebug \
  :app:assembleConsumerDebug :app:assembleDeveloperDebug \
  :app:assembleDeveloperDebugAndroidTest :extensions:mobile-use:assembleDebugAndroidTest \
  -PincludeSpikes=true
./scripts/check-all.sh --source
```

## 工具披露交互追加

按固定DSH流程header/样式参考，去掉卡片背景/粗标题，使用灰色文字和紧贴标题前的16dp指示符；整个48dp标题行点击只修改本地详情开关，指示符没有独立执行动作。审批仍默认可见，错误/拒绝状态保留。普通过程说明与最终回复字号区分是后续设计建议，本次没有将所有assistant消息统一折叠或修改其语义。
