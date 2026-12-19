#!/usr/bin/env bash
set -euo pipefail
TEST_ROOT=$(cd -- "$(dirname -- "$0")/.." && pwd)
cd "$TEST_ROOT"
mkdir -p build/host-tests
# The SDK android.jar supplies org.json for compiling Telemetry; at runtime it is a
# throw-on-use stub, so render-order checks run only when a real org.json jar is found
# (override with ORG_JSON_JAR=/path/to/json.jar; ORG_JSON_JAR= forces the skip).
OVERLAY_SDK=${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/.local/opt/android-sdk}}
AJAR=${OVERLAY_ANDROID_JAR:-$OVERLAY_SDK/platforms/android-34/android.jar}
if [[ ! -f "$AJAR" && -f "$HOME/Android/Sdk/platforms/android-34/android.jar" ]]; then AJAR="$HOME/Android/Sdk/platforms/android-34/android.jar"; fi
[[ -f "$AJAR" ]] || { echo "Missing android.jar (org.json compile classpath), tried $AJAR" >&2; exit 1; }
if [[ -z "${ORG_JSON_JAR+x}" ]]; then
 ORG_JSON_JAR=$(find "$HOME/.gradle/caches/modules-2/files-2.1/org.json/json" -type f -name 'json-*.jar' 2>/dev/null | sort | tail -n1 || true)
fi
javac --release 8 -classpath "$AJAR" -d build/host-tests \
 backend/src/alita/overlay/GameModeMonitor.java tests/tv/GameModeMonitorTest.java \
 app/src/local/mitv/diagnostics/LoopbackAdb.java tests/tv/LoopbackAdbTest.java \
 app/src/local/mitv/diagnostics/Reading.java tests/tv/MemcStateTest.java \
 app/src/local/mitv/diagnostics/LogLine.java tests/tv/LogLineTest.java \
 app/src/local/mitv/diagnostics/Telemetry.java tests/tv/CpuCoreRowTest.java \
 app/src/local/mitv/diagnostics/MoonLatency.java tests/tv/MoonLatencyTest.java \
 backend/src/alita/overlay/CollectorMath.java backend/src/alita/overlay/DmsTextProbe.java backend/tests/CollectorMathTest.java \
 tests/tv/CpuCoreTest.java \
 backend/src/alita/overlay/GpuCounters.java backend/src/alita/overlay/GpuMonitor.java tests/tv/GpuMonitorTest.java
java -cp build/host-tests local.mitv.diagnostics.LoopbackAdbTest
java -cp build/host-tests CollectorMathTest
java -cp build/host-tests alita.overlay.GameModeMonitorTest
java -cp build/host-tests local.mitv.diagnostics.MemcStateTest
java -cp build/host-tests CpuCoreTest
if [[ -n "${ORG_JSON_JAR:-}" && -f "$ORG_JSON_JAR" ]]; then
 java -cp "build/host-tests:$ORG_JSON_JAR:$AJAR" local.mitv.diagnostics.CpuCoreRowTest
 java -cp "build/host-tests:$ORG_JSON_JAR:$AJAR" local.mitv.diagnostics.MoonLatencyTest
 java -cp "build/host-tests:$ORG_JSON_JAR:$AJAR" alita.overlay.GpuMonitorTest
 java -cp "build/host-tests:$ORG_JSON_JAR:$AJAR" local.mitv.diagnostics.LogLineTest
else
 echo "No real org.json jar; CpuCoreRowTest and LogLineTest run their pure checks only"
 java -cp "build/host-tests:$AJAR" local.mitv.diagnostics.CpuCoreRowTest
 java -cp "build/host-tests:$AJAR" local.mitv.diagnostics.MoonLatencyTest
 java -cp "build/host-tests:$AJAR" local.mitv.diagnostics.LogLineTest
fi
sh -n backend/collector.sh
bash -n build.sh
python3 - <<'PY'
import subprocess
bad=subprocess.run(['sh','-c','cat <&0 & wait'],input='PING\n',text=True,capture_output=True,check=True)
good=subprocess.run(['sh','-c','exec 3<&0; cat <&3 3<&- & child=$!; exec 3<&-; wait "$child"'],input='PING\n',text=True,capture_output=True,check=True)
assert good.stdout=='PING\n'
print('Async child inherits saved stdin; original fd0-only form returns '+repr(bad.stdout))
PY
if command -v shellcheck >/dev/null 2>&1; then shellcheck -s sh backend/collector.sh; shellcheck -s bash build.sh tests/run-tv-tests.sh; fi
