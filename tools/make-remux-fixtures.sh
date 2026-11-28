#!/usr/bin/env bash
# Makes test inputs shaped like Instagram's DASH files: separate fragmented MP4s
# (empty moov + sidx + moof/mdat, default-base-is-moof), one video-only, one audio-only.
set -euo pipefail
OUT="$1"
mkdir -p "$OUT"

VFRAG=(-movflags +frag_keyframe+empty_moov+default_base_moof+global_sidx -f mp4)
AFRAG=(-movflags +empty_moov+default_base_moof+global_sidx -frag_duration 2000000 -f mp4)
SRC=(-f lavfi -i "testsrc2=size=720x406:rate=30" -t 8)

# Audio like Instagram's: 44.1 kHz AAC (ffmpeg adds encoder delay, stored as an edit list)
ffmpeg -v error -y -f lavfi -i "sine=frequency=440:sample_rate=44100:duration=8" \
  -c:a aac -b:a 64k "${AFRAG[@]}" "$OUT/audio.tmp.mp4"

# 1. VP9 video + AAC audio (like reel DgKnMHZzkDm)
mkdir -p "$OUT/vp9_aac"
ffmpeg -v error -y "${SRC[@]}" -an -c:v libvpx-vp9 -b:v 800k -g 60 -deadline realtime -cpu-used 8 \
  "${VFRAG[@]}" "$OUT/vp9_aac/video.mp4"
cp "$OUT/audio.tmp.mp4" "$OUT/vp9_aac/audio.mp4"

# 2. H.264 with B-frames (needs composition offsets) + AAC
mkdir -p "$OUT/h264_bframes_aac"
ffmpeg -v error -y "${SRC[@]}" -an -c:v libx264 -preset veryfast -bf 2 -g 60 -pix_fmt yuv420p \
  "${VFRAG[@]}" "$OUT/h264_bframes_aac/video.mp4"
cp "$OUT/audio.tmp.mp4" "$OUT/h264_bframes_aac/audio.mp4"

# 3. Silent reel: VP9 video only
mkdir -p "$OUT/vp9_only"
cp "$OUT/vp9_aac/video.mp4" "$OUT/vp9_only/video.mp4"

# 4. A normal (non-fragmented) MP4 with video + sound in one file, like X's videos
#    and Instagram's single-file fallback. moov at the end, B-frames, AAC.
mkdir -p "$OUT/progressive_h264_aac"
ffmpeg -v error -y "${SRC[@]}" -f lavfi -i "sine=frequency=330:sample_rate=44100:duration=8" \
  -c:v libx264 -preset veryfast -bf 2 -g 60 -pix_fmt yuv420p -c:a aac -b:a 128k -shortest \
  -f mp4 "$OUT/progressive_h264_aac/video.mp4"

# 5. Audio only (M4A) from a DASH audio track. The "audio-only" file marks the mode.
mkdir -p "$OUT/audio_only_dash"
cp "$OUT/audio.tmp.mp4" "$OUT/audio_only_dash/audio.mp4"
touch "$OUT/audio_only_dash/audio-only"

# 6. Audio only (M4A) taken out of a normal MP4 (how X audio is saved)
mkdir -p "$OUT/audio_only_from_mp4"
cp "$OUT/progressive_h264_aac/video.mp4" "$OUT/audio_only_from_mp4/video.mp4"
touch "$OUT/audio_only_from_mp4/audio-only"

rm "$OUT/audio.tmp.mp4"
ls -la "$OUT"/*
