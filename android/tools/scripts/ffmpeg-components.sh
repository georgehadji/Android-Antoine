# shellcheck shell=bash disable=SC2034,SC2054
# What the trimmed ffmpeg keeps: everything yt-dlp asks it for, and nothing else.
# yt-dlp uses it to merge a video and an audio file, to make an mp3, to fix up
# HLS and m4a files, and (with --download-sections) to fetch a part of a video
# over http(s). Video is copied, never re-encoded, so there is no video encoder.
# The h264, hevc and vp9 decoders stay: without them ffmpeg cannot read a stream's size
# or pixel format when probing, and then refuses to write it into an mp4. test-host.sh
# has a case for each. Nothing else decodes video.
# The Android build and the host test build both read this list.

FF_COMPONENTS=(
  --disable-everything
  --enable-protocol=file,pipe,http,https,tcp,tls,hls,crypto
  --enable-demuxer=mov,matroska,mp3,wav,aac,flac,ogg,hls,mpegts
  --enable-muxer=mp4,ipod,matroska,webm,mp3,wav
  --enable-decoder=h264,hevc,vp9,aac,opus,vorbis,mp3,mp3float,flac,pcm_s16le,pcm_s16be,pcm_f32le
  --enable-encoder=libmp3lame,pcm_s16le
  --enable-parser=aac,opus,vorbis,mpegaudio,flac,h264,hevc,vp9,av1
  --enable-bsf=aac_adtstoasc,extract_extradata,null
  --enable-filter=abuffer,abuffersink,aresample,aformat,anull
)
