# 双渠道有界资源 pilot

日期：2026-10-10；Owner本轮明确授权模拟器及既有模型；范围：[HXA-265](../../completion-records/HXA-265.md)。使用现有ContinuousAppResourceDeviceTest及scripts/run-hxa103-browser-soak.py，不新建资源框架。依据[Android内存诊断](https://developer.android.com/topic/performance/memory)和[Debug.getPss](https://developer.android.com/reference/android/os/Debug#getPss())，保持生命周期资源观测；不以强制GC或系统干预替代验收。

修正三个测试工具缺陷：现有runner的finalize虽然按证据返回失败，run却固定return0；现已传播真实结果。app workload显式支持Consumer/Developer包名与instrumentation component，不将独立browser库误标为Developer。当前Room一项、前台服务六项、Activity资源一项共8项，而旧长稳入口仍断言7项；修正计数和诊断信息，完整保留所有用例及零ignore/assumption要求。预热失败不能计成成功的8项；独立browser loop不再被计成app嵌套JUnit套件。资源阈值FD+8、线程+16、PSS+96MiB不变，observe=false，无强制GC。
通过 `with-host-slot.py` 与 `run-owned-emulator.py` 选择独占只读实例。after-script 核对 owner/AVD，再以 `--workload app --flavor CHANNEL --preset pilot --seconds 900 --output FRESH_PATH` 调用 soak，独立核对完整时长及同一 PID。
