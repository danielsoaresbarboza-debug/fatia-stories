#!/bin/bash
# Vídeos sintéticos no jeito do Osmo: vertical, 30 fps (29,97), quadro-chave frequente, AAC 48 kHz.
set -e
D=${1:-android/app/src/androidTest/assets}; mkdir -p "$D"
g(){ ffmpeg -v error -y -f lavfi -i "testsrc2=s=$1:r=30000/1001:d=$2" -f lavfi -i "sine=f=440:r=48000:d=$2" "${@:4}" -pix_fmt yuv420p -c:a aac -b:a 128k -shortest "$D/$3"; }
g 270x480 150 h264.mp4 -c:v libx264 -preset ultrafast -g 15 -bf 0
g 270x480 117 hevc.mp4 -c:v libx265 -preset ultrafast -x265-params "keyint=30:min-keyint=30:bframes=0:open-gop=0:log-level=error" -tag:v hvc1
g 270x480 50 bframes.mp4 -c:v libx264 -preset veryfast -g 30 -bf 2
ffmpeg -v error -y -i "$D/h264.mp4" -t 45 -an -c copy "$D/mudo.mp4"
# Formatos que o Daniel usa: 1080p a 30 fps e 2K a 24 fps (HEVC de 10 bits), em pé.
g 1080x1920 45 osmo1080.mp4 -c:v libx265 -preset ultrafast -b:v 12M -x265-params "keyint=30:min-keyint=30:bframes=0:open-gop=0:log-level=error" -tag:v hvc1
ffmpeg -v error -y -f lavfi -i "testsrc2=s=1512x2688:r=24000/1001:d=45" -f lavfi -i "sine=f=300:r=48000:d=45" -c:v libx265 -preset ultrafast -b:v 14M -pix_fmt yuv420p10le -x265-params "keyint=24:min-keyint=24:bframes=0:open-gop=0:log-level=error" -tag:v hvc1 -c:a aac -b:a 128k -shortest "$D/osmo2k.mp4"
# "Fala": 1,3 s de som e 0,7 s só com ruído baixo.
ffmpeg -v error -y -f lavfi -i "testsrc2=s=270x480:r=30:d=70" -f lavfi -i "aevalsrc='0.3*sin(2*PI*300*t)*lt(mod(t,2),1.3)+0.004*(random(0)-0.5)':s=48000:d=70" -c:v libx264 -preset ultrafast -g 15 -bf 0 -pix_fmt yuv420p -c:a aac -b:a 128k -shortest "$D/fala.mp4"
ls -la "$D"
