# HXA-227 主机验证与 baseline

## 主机基线与比较器自检

先生成新的主机基线，再将同一份 envelope 同时作为 baseline 和 candidate，检查比较器能否接受同源输入。设备轨迹另见[设备验证方法](hxa227-device-baseline-2026-09-27.md)。

```bash
RUN_DIR="build/hxa227/host-$(date +%Y%m%d-%H%M%S)"
python3 -m unittest discover -s scripts/tests -p test_agent_eval.py
python3 scripts/run-agent-eval-host.py --output "$RUN_DIR"
./gradlew :core:model:test :infrastructure:storage:testDebugUnitTest :core:agent:test \
  :app:testConsumerDebugUnitTest :app:testDeveloperDebugUnitTest \
  :app:lintConsumerDebug :app:lintDeveloperDebug lintDebug \
  :app:assembleConsumerDebug :app:assembleDeveloperDebug \
  :app:assembleConsumerDebugAndroidTest :app:assembleDeveloperDebugAndroidTest \
  spotlessCheck detekt
python3 scripts/run-agent-eval.py compare \
  --baseline "$RUN_DIR/envelopes.json" \
  --baseline-root "$RUN_DIR" \
  --candidate "$RUN_DIR/envelopes.json" \
  --candidate-root "$RUN_DIR" \
  --output "$RUN_DIR/self-comparison.json"
./scripts/check-all.sh --source
git diff --check
```
