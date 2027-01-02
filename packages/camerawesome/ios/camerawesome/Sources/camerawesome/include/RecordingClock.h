//
//  RecordingClock.h
//  camerawesome, Truly Suite patch (2026-12-31)
//
//  The ONE place that says at what time a frame or a piece of sound goes
//  into an iPhone's video. A recording can stop for a moment (paused, or the
//  cameras switched) and go on in the same file: the time nothing was
//  recorded is taken out of the picture and the sound ALIKE, so they stay in
//  step. Upstream took it out of each on its own, by when each happened to
//  start again, and a pause was not taken out at all.
//
//  Plain C with no Apple header, so test/camera_recording_clock_test.dart
//  (truly_ring_camera) can compile it and try it on any computer. Keep it
//  that way. Times are nanoseconds.
//

#ifndef RecordingClock_h
#define RecordingClock_h

#include <stdbool.h>
#include <stdint.h>

/// From the last frame before a stop to the first one after it.
#define RECORDING_CLOCK_FRAME 33333333LL

typedef struct {
  /// Taken off every time the camera gives.
  int64_t offset;
  /// The last frame's time in the video, and where its sound ends.
  int64_t video;
  int64_t audioEnd;
  bool hasVideo;
  bool hasAudio;
  /// Stopped: goes on with the next frame, the sound waiting for it.
  bool joining;
  /// The first sound after a stop is still to come.
  bool audioJoining;
} RecordingClock;

static inline void RecordingClockStart(RecordingClock *c) {
  RecordingClock fresh = {0};
  *c = fresh;
}

/// The recording stopped for a moment: what comes next is joined on.
static inline void RecordingClockJoin(RecordingClock *c) {
  c->joining = true;
}

/// A frame the camera took at [at]. Its time in the video in [into]; false:
/// it is left out.
static inline bool RecordingClockVideo(RecordingClock *c, int64_t at, int64_t *into) {
  if (c->joining) {
    if (c->hasVideo) {
      c->offset = at - (c->video + RECORDING_CLOCK_FRAME);
    } else if (c->hasAudio) {
      c->offset = at - c->audioEnd;
    }
    c->joining = false;
    c->audioJoining = c->hasAudio;
  }
  int64_t time = at - c->offset;
  if (c->hasVideo && time <= c->video) {
    return false;
  }
  c->video = time;
  c->hasVideo = true;
  *into = time;
  return true;
}

/// A piece of sound heard from [at] for [length]. As RecordingClockVideo.
static inline bool RecordingClockAudio(RecordingClock *c, int64_t at, int64_t length, int64_t *into) {
  if (c->joining) {
    return false;
  }
  int64_t time = at - c->offset;
  // Never over the sound already there, just after a stop.
  if (c->audioJoining) {
    if (time < c->audioEnd) {
      return false;
    }
    c->audioJoining = false;
  }
  c->audioEnd = time + length;
  c->hasAudio = true;
  *into = time;
  return true;
}

#endif /* RecordingClock_h */
