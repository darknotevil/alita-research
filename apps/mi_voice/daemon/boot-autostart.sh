# Append this block to the device's root boot script so the daemon starts on every boot.
# On this TV that script is /sdcard/adbroot/boot.sh (runs as root via Projectivy autostart).
# --- far-field voice dictation daemon (mi_voc_daemon) — idempotent ---
if pgrep mi_voc_daemon >/dev/null 2>&1; then
  echo "[boot.sh] mi_voc_daemon: already running"
elif [ -x /data/local/tmp/mi_voc_daemon ] && [ -d /data/local/tmp/rumodel/vosk-model-small-ru-0.22 ]; then
  nohup /data/local/tmp/mi_voc_daemon /data/local/tmp/rumodel/vosk-model-small-ru-0.22 /data/local/tmp/libvosk.so 47119 >/data/local/tmp/vocd.log 2>&1 &
  echo "[boot.sh] mi_voc_daemon: started"
else
  echo "[boot.sh] mi_voc_daemon: binary/model missing"
fi
