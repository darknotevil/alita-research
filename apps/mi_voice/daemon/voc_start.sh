#!/system/bin/sh
# Start the far-field-mic recognition daemon for the VOC Mic Test app.
# Requires root (adb root). Listens on 127.0.0.1:47119.
PORT=47119
for p in /proc/[0-9]*; do c=$(cat $p/cmdline 2>/dev/null | tr "\0" " "); case "$c" in *mi_voc_daemon*) kill ${p##*/} 2>/dev/null;; esac; done
sleep 1
nohup /data/local/tmp/mi_voc_daemon /data/local/tmp/rumodel/vosk-model-small-ru-0.22 /data/local/tmp/libvosk.so $PORT >/data/local/tmp/vocd.log 2>&1 &
sleep 5
echo "started:"; tail -3 /data/local/tmp/vocd.log
