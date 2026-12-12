#!/usr/bin/env bash
# Experiment A: is the SB64+CDEF bug resolution-gated?
# Same source, same encoder settings, only resolution varies. Plus a 4K SB128 control.
set -e
cd "$(dirname "$0")"
enc() {  # $1=name $2=WxH $3=sbsize $4=cdef
  ffmpeg -hide_banner -loglevel error -f lavfi -i "testsrc2=size=$2:rate=30" -t 3 \
    -c:v libaom-av1 -cpu-used 8 -crf 40 -b:v 0 -pix_fmt yuv420p -g 90 \
    -aom-params "sb-size=$3:enable-cdef=$4" -y "$1.mp4"
  echo "built $1.mp4 ($2 sb=$3 cdef=$4) $(stat -c %s "$1.mp4") bytes"
}
enc a_720p_sb64_cdef1   1280x720   64  1
enc a_1080p_sb64_cdef1  1920x1080  64  1
enc a_1440p_sb64_cdef1  2560x1440  64  1
enc a_2160p_sb64_cdef1  3840x2160  64  1
enc a_2160p_sb128_cdef1 3840x2160  128 1
enc a_2160p_sb64_cdef0  3840x2160  64  0
echo ALL_DONE
