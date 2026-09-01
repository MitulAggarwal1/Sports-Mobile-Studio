# Synchronized swing trimming

This developer-only workflow detects on the Face-On recording, converts the
selected candidate plus 0.5-second pre-roll and 0.8-second post-roll to one
absolute clock window, and maps that window into both recordings using their
independent `recordingStartedAt` timestamps.

New captures persist the precise timestamps returned by each Pi's `/status` in
`timing.json` beside the two raw MP4 files. Older captures without that metadata
fail planning explicitly; the app does not assume the two local videos started
at the same instant.

## Stream-copy accuracy

`AndroidMp4ClipTrimmer` uses `MediaExtractor` and `MediaMuxer`. It copies the
existing compressed audio/video samples without re-encoding, preserving their
quality. An independently playable MP4 cannot normally begin on a predicted
inter-frame. The trimmer therefore seeks to the preceding video sync sample
(keyframe), preserving all requested swing content and pre-roll.

Consequences:

- The requested canonical window remains exact in the trim plan.
- Each output's actual local start can be earlier than its requested local
  start by as much as the source GOP/keyframe interval.
- Face-On and DTL may have different preceding-keyframe distances. Exact
  frame-aligned output starts would require re-encoding; the debug result
  reports both actual starts and their absolute-time difference instead of
  claiming frame accuracy.

## Files and failure behavior

Raw files stay at `captures/<capture-id>/face.mp4` and `dtl.mp4`. New files use
collision-safe, capture/candidate-derived names under
`captures/<capture-id>/processed/`. Both cameras are first written to unique
`.part` files. Final names are published only after both trims succeed; a
failure removes the new partial pair and never overwrites existing processed
clips or raw recordings.

Automatic production trimming and ball detection remain out of scope.
