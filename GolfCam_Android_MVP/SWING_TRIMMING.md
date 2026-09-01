# Synchronized swing trimming

This developer-only workflow detects on the Face-On recording, converts the
selected candidate plus 0.5-second pre-roll and 0.8-second post-roll to one
absolute clock window, and maps that window into both recordings using their
independent `recordingStartedAt` timestamps.

New captures persist the precise timestamps returned by each Pi's `/status` in
`timing.json` beside the two raw MP4 files. Older captures without that metadata
fail planning explicitly; the app does not assume the two local videos started
at the same instant.

## Frame-accurate default

`AndroidFrameAccurateMp4ClipTrimmer` uses AndroidX Media3 Transformer. Clipping
is configured with `startsAtKeyFrame=false`, and a non-no-op pass-through video
effect forces a decode/re-encode path. The export is rejected if Media3 reports
that video was only transmuxed. Frames decoded from the preceding GOP are used
as dependencies but content before the requested start is not written.

The first source video timestamp at or after the requested start is probed and
reported as `actualStartSeconds`. It must be within one source frame of the
request. The debug UI reports requested and actual windows for both cameras,
requested and actual absolute-start differences, the `FRAME_ACCURATE` backend,
and the preceding keyframe timestamp that caused the original physical issue.

Video is encoded as AVC/H.264 at the original dimensions and frame cadence.
Bitrate is the greater of the source bitrate and a high-quality pixel/rate
estimate, bounded to 4–40 Mbit/s; the encoder may apply a supported fallback.
The original display aspect and orientation are retained by Media3. Audio, when
present, is clipped on the same timeline and encoded as AAC. Files without
audio need no special handling.

`AndroidKeyframeCopyMp4ClipTrimmer` remains available only as the explicitly
named `KEYFRAME_COPY` diagnostic backend. It is not constructed by the swing
trimming workflow.

## Files and failure behavior

Raw files stay at `captures/<capture-id>/face.mp4` and `dtl.mp4`. New files use
collision-safe, capture/candidate-derived names under
`captures/<capture-id>/processed/`. Both cameras are first written to unique
`.part` files. Final names are published only after both trims succeed; a
failure removes the new partial pair and never overwrites existing processed
clips or raw recordings.

Automatic production trimming and ball detection remain out of scope.
