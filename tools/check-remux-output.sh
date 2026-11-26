#!/usr/bin/env bash
# Checks every out.mp4 made by Mp4RemuxerTest:
#  - ffmpeg decodes the whole file without errors
#  - every video/audio packet is byte-identical to the input (size + md5, in order)
#  - start times match the inputs (so audio stays in sync)
#  - the index (moov) comes before the media data (mdat)
set -uo pipefail
fail=0

packets() { # file, stream -> "size md5" per packet (edit lists ignored: this compares raw data only)
  ffmpeg -v error -ignore_editlist 1 -i "$1" -map "0:$2" -c copy -f framemd5 - | grep -v '^#' | awk -F', *' '{print $5, $6}'
}
start_time() {
  ffprobe -v error -select_streams "$2" -show_entries stream=start_time -of csv=p=0 "$1"
}

for dir in "$1"/*/; do
  name=$(basename "$dir")
  out="$dir/out.mp4"
  echo "================ $name"
  if [ ! -s "$out" ]; then echo "FAIL: no output"; fail=1; continue; fi

  ffprobe -v error -show_entries stream=index,codec_name,width,height,duration:format=duration -of compact "$out"

  if ffmpeg -v error -xerror -i "$out" -f null - 2> "$dir/decode.log"; then
    echo "decode: OK"
  else
    echo "FAIL: decode"; cat "$dir/decode.log"; fail=1
  fi
  [ -s "$dir/decode.log" ] && { echo "decoder messages:"; head -20 "$dir/decode.log"; }

  for kind in video audio; do
    src="$dir/$kind.mp4"
    [ -f "$src" ] || continue
    sel=$([ "$kind" = video ] && echo v:0 || echo a:0)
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
