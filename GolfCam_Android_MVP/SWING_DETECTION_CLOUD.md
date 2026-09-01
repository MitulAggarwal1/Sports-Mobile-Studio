# Future cloud swing detection

GolfCam depends on the platform-neutral `SwingDetectionEngine` interface. The
current Android implementation stays on-device; a future cloud engine can be
substituted without changing recording, review, synchronization, or trimming.

## Android local

- Works offline with low latency and no per-swing cloud cost.
- Keeps raw recordings private on the phone.
- Uses Android `MediaExtractor`/`MediaCodec` and a low-resolution luma motion
  sequence.
- Compute capability varies with the Android device and limits how sophisticated
  future computer-vision models can become.

## Cloud

- Offers scalable, centrally upgradeable compute and future GPU-capable CV.
- Adds upload latency, connectivity requirements, operating cost, credentials,
  and media-retention/privacy obligations.

The intended API boundary is asynchronous:

```text
upload or create short-lived object reference
  -> POST /v1/swing-analysis
  -> receive jobId
  -> process asynchronously
  -> poll or receive completion notification
  -> map response to SwingDetectionResult
  -> delete/expire raw media under the configured retention policy
```

Conceptual completed response:

```json
{
  "jobId": "job-123",
  "status": "completed",
  "result": {
    "candidates": [
      {
        "startSeconds": 1.8,
        "endSeconds": 4.0,
        "peakMotionSeconds": 2.9,
        "score": 0.72
      }
    ],
    "sourceDurationSeconds": 9.596,
    "analysisDurationSeconds": 1.1,
    "backend": "cloud-v1",
    "framesAnalyzed": 96
  }
}
```

`CloudSwingAnalysisTransport` is deliberately unimplemented. No endpoint,
credential, upload client, provider SDK, or paid infrastructure is part of this
milestone.

## Canonical two-camera boundary

Detection will run once on the canonical Face-On recording. `LocalVideo` and
`SwingDetectionResult` retain the source video ID, source camera ID, and optional
`recordingStartedAtEpochMillis`. A later synchronization component can convert
the selected candidate's source-relative offsets to absolute timestamps, then
map that same window into both Face-On and DTL recordings. This milestone does
not trim either recording and does not run independent detection on DTL.
