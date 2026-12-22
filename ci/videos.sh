#!/bin/bash
# Vídeos sintéticos no jeito do Osmo: vertical, 30 fps (29,97), quadro-chave frequente, AAC 48 kHz.
set -e
D=${1:-android/app/src/androidTest/assets}; mkdir -p "$D"
g(){ ffmpeg -v error -y -f lavfi -i "testsrc2=s=$1:r=30000/1001:d=$2" -f lavfi -i "sine=f=440:r=48000:d=$2" "${@:4}" -pix_fmt yuv420p -c:a aac -b:a 128k -shortest "$D/$3"; }
g 270x480 150 h264.mp4 -c:v libx264 -preset ultrafast -g 15 -bf 0
g 270x480 117 hevc.mp4 -c:v libx265 -preset ultrafast -x265-params "keyint=30:min-keyint=30:bframes=0:open-gop=0:log-level=error" -tag:v hvc1
g 270x480 50 bframes.mp4 -c:v libx264 -preset veryfast -g 30 -bf 2
ffmpeg -v error -y -i "$D/h264.mp4" -t 45 -an -c copy "$D/mudo.mp4"
ls -la "$D"
