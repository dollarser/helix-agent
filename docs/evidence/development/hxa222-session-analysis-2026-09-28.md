# HXA-222 本地模型会话分析方法

按请求将 Provider 输入、native 输出、Room 持久化轨迹和回读文件对齐。若地区合计只取到了首条订单，先检查请求中是否包含全部订单，再定位首次写出错误参数的工具调用。审查重放的历史 business args 是否已剥离 `__helix_intent`。

后续 fixture 另保存 `request-<generationId>.json`，即送往 JNI 的 bounded codec payload，便于精确重放；只在 opt-in 合成测试里保存，不增加生产 prompt 日志。

重新生成可读回放：

```bash
python3 scripts/debug/2026-09-28/render-local-session.py "${RUN_DIR:?请指定包含 requests.txt 和 events.txt 的合成会话目录}"
```

`COMPLETED` 表示执行协议正常结束，不表示 Harness 能自动证明任意业务计算正确；本任务的独立 oracle 正是为了检查这一区别。不能用模型自己的“已完成”代替 oracle。

以 reasoning OFF 和 greedy 为对照。Qwen 对非 thinking 的采样建议为 temperature 0.7、top-p 0.8、top-k 20，可用同一输入和独立 oracle 比较；模型名称不授予 reasoning 或工具权限。[Qwen 官方模型卡](https://huggingface.co/Qwen/Qwen3-1.7B#best-practices) · [任务与权重配置](hxa222-closeout-2026-09-28.md)
