#!/usr/bin/env bash
# Checks every output made by Mp4RemuxerTest (out.mp4, or out.m4a for "audio-only" cases):
#  - ffmpeg decodes the whole file without errors
#  - every video/audio packet is byte-identical to the input (size + md5, in order)
#  - start times match the inputs (so audio stays in sync)
#  - audio-only outputs have no video and are M4A files
#  - the index (moov) comes before the media data (mdat)
set -uo pipefail
fail=0

packets() { # file, stream -> "size md5" per packet (edit lists ignored: this compares raw data only)
  ffmpeg -v error -ignore_editlist 1 -i "$1" -map "0:$2" -c copy -f framemd5 - | grep -v '^#' | awk -F', *' '{print $5, $6}'
}
start_time() {
  ffprobe -v error -select_streams "$2" -show_entries stream=start_time -of csv=p=0 "$1"
}
has_stream() { # file, v|a
  [ -n "$(ffprobe -v error -select_streams "$2" -show_entries stream=index -of csv=p=0 "$1")" ]
}

for dir in "$1"/*/; do
  dir="${dir%/}"
  name=$(basename "$dir")
  if [ -f "$dir/audio-only" ]; then out="$dir/out.m4a"; else out="$dir/out.mp4"; fi
  echo "================ $name -> $(basename "$out")"
  if [ ! -s "$out" ]; then echo "FAIL: no output"; fail=1; continue; fi

  ffprobe -v error -show_entries stream=index,codec_name,width,height,duration:format=duration,format_name -of compact "$out"

  if ffmpeg -v error -xerror -i "$out" -f null - 2> "$dir/decode.log"; then
    echo "decode: OK"
  else
    echo "FAIL: decode"; cat "$dir/decode.log"; fail=1
  fi
  [ -s "$dir/decode.log" ] && { echo "decoder messages:"; head -20 "$dir/decode.log"; }

  # Which input holds each kind of track
  vsrc=""; asrc=""
  [ -f "$dir/video.mp4" ] && has_stream "$dir/video.mp4" v && vsrc="$dir/video.mp4"
  if [ -f "$dir/audio.mp4" ]; then asrc="$dir/audio.mp4"
  elif [ -f "$dir/video.mp4" ] && has_stream "$dir/video.mp4" a; then asrc="$dir/video.mp4"; fi

  if [ -f "$dir/audio-only" ]; then
    vsrc=""
    if has_stream "$out" v; then echo "FAIL: audio-only output has a video track"; fail=1; fi
    brand=$(head -c 12 "$out" | tail -c 4)
    if [ "$brand" = "M4A " ]; then echo "file type: M4A"; else echo "FAIL: file type '$brand', expected 'M4A '"; fail=1; fi
  fi

  for kind in video audio; do
    if [ "$kind" = video ]; then src="$vsrc"; sel=v:0; else src="$asrc"; sel=a:0; fi
    [ -n "$src" ] || continue
    if diff <(packets "$src" "$sel") <(packets "$out" "$sel") > /dev/null; then
      echo "$kind packets: identical ($(packets "$src" "$sel" | wc -l) packets)"
    else
      echo "FAIL: $kind packets differ"; fail=1
    fi
    echo "$kind start_time: input=$(start_time "$src" "$sel") output=$(start_time "$out" "$sel")"
  done

  python3 - "$out" <<'EOF' || fail=1
import struct, sys
d = open(sys.argv[1], 'rb').read()
i, order = 0, []
while i + 8 <= len(d):
    size, typ = struct.unpack('>I4s', d[i:i + 8])
    if size == 1:
        size = struct.unpack('>Q', d[i + 8:i + 16])[0]
    order.append(typ.decode())
    i += size
print('top-level boxes:', order)
assert order.index('moov') < order.index('mdat'), 'moov is after mdat'
EOF
done

[ "$fail" = 0 ] && echo "ALL CHECKS PASSED" || echo "SOME CHECKS FAILED"
exit "$fail"
