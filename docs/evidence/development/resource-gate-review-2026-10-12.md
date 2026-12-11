# 长稳门禁复核与同机复测

日期：2026-10-12。Owner要求先评估门禁再复测OnePlus/API34两小时资源失败；沿用HXA-271阶段11，不操作日常模拟器、账号或Qwen，不重建数据库。[原失败](mobile-backend-closeout-2026-10-12.md)及重启影响保留。

## 测试前评估

| 检查 | 本轮判断与处理 |
| --- | --- |
| 真实业务断言、非空/无skip | 保留：实际Room/FGS/前后台门控，不用套件固定总数代替结果 |
| 制品身份、单一进程 | 保留，并拒绝host/fixture PID不一致；固定实际安装hash和工作树身份 |
| 完整时长 | 保留；补设备实际elapsedMs，主机等待/预热不能补足短设备运行 |
| 实际方法终结 | 加强：复用统一instrumentation解析器，要求指定方法开始/成功结束、无skip，不凭OK摘要通过 |
| FD+8、线程+16 | 保留为当前重复创建/关闭工作负载的增长报警，不是通用Android安全上限；结合描述符/线程类型和趋势归因 |
| PSS峰值+96 MiB | 原压力预算保留作同条件对照，但不能单独认定泄漏；单轮预热、GC/页回收、Graphics/ART缓存和采样阶段均影响差值。未校准不直接调大 |
| 30秒采样/90秒缺口 | 保留连续取证；缺口记INFRA_INTERRUPTED，不能推断产品失败，采集失败不写零值 |
| duration+180秒watchdog | 保留最后一轮/收尾余量及有界终止，不代替24小时验收 |

[Android内存管理](https://developer.android.com/topic/performance/memory-overview)说明PSS含共享比例分摊的物理页，GC时机不等于Activity关闭立即回收。[dumpsys](https://developer.android.com/tools/dumpsys)提供Java/Native/Graphics及Activity等对象计数；[Perfetto排查](https://perfetto.dev/docs/case-studies/memory)结合时间序列与堆/原生分配证据定位保留对象。读取日期2026-10-12，仅采用诊断原则，不复制代码或引入依赖。

## 管理器修正及验证

显式`--detach`闭合stdin、输出到ignored日志、使用独立session，worker父进程为系统init；临时caffeinate仅跟随worker。仍必须当轮明确授权设备，Mac关机、休眠或USB断开可能中断。

补设备时长、方法完成、PID 一致性判定及完整 meminfo 路径。

离线分析逐行解码并计数损坏行，使用严格 instrumentation 解析，核对采样间隔和连续循环编号。

## 报告器修复与原证据重处理

Owner授权完成剩余工作后，日志扫描改为逐行读取字节、替换解码并记录损坏行数；关键fixture行损坏时不允许PASS。finalize处理异常写INCONCLUSIVE和独立report finalization归因，不虚构设备失败。
