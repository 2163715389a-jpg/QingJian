#!/usr/bin/env bash
set -eu
cd "$(dirname "$0")"
mkdir -p assets
# Plain blue test footage. The white logo moves horizontally at 64 px/s.
ffmpeg -y -v error -f lavfi -i 'color=c=0x2086ae:s=320x180:r=12:d=2' \
  -f lavfi -i 'anullsrc=r=44100:cl=mono' -t 2 \
  -vf "drawtext=text='TEST':fontsize=17:fontcolor=white:x=20+64*t:y=20,drawtext=text='LOGO':fontsize=14:fontcolor=yellow:x=240:y=145,drawbox=x=100:y=80:w=120:h=30:color=0x6bce98:t=fill" \
  -pix_fmt yuv420p -c:v libx264 -threads 2 -crf 14 -g 12 -bf 0 -c:a aac -b:a 32k -movflags +faststart assets/test.mp4
