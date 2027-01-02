//
//  CameraMirror.h
//  camerawesome, Truly Suite patch (2026-12-28)
//
//  The ONE place that says when an iPhone's picture is a mirror image: only
//  the front (selfie) camera's, and only when it is asked for. The back
//  camera is never mirrored. The live picture, the photo and the video all
//  ask here.
//
//  Plain C with no Apple header, so test/ios_mirror_test.dart can compile it
//  and try every case on any computer. Keep it that way.
//

#ifndef CameraMirror_h
#define CameraMirror_h

#include <stdbool.h>

/// Whether the camera's frames are mirrored: the live picture and the video
/// are made of the same frames.
static inline bool CameraMirrorsFrames(bool front, bool mirrorFrontCamera) {
  return front && mirrorFrontCamera;
}

/// UIDeviceOrientation's numbers.
enum {
  CameraDevicePortrait = 1,
  CameraDeviceUpsideDown = 2,
  CameraDeviceLandscapeLeft = 3,
  CameraDeviceLandscapeRight = 4,
};

/// UIImageOrientation's numbers.
enum {
  CameraImageUp = 0,
  CameraImageDown = 1,
  CameraImageLeft = 2,
  CameraImageRight = 3,
  CameraImageUpMirrored = 4,
  CameraImageDownMirrored = 5,
  CameraImageLeftMirrored = 6,
  CameraImageRightMirrored = 7,
};

/// How a photo, whose pixels are as the sensor gave them, is to be shown (a
/// UIImageOrientation), the phone held as [device] (a UIDeviceOrientation).
static inline int CameraPhotoOrientation(int device, bool front, bool mirrorFrontCamera) {
  int shown;
  switch (device) {
    case CameraDevicePortrait:
      shown = CameraImageRight;
      break;
    case CameraDeviceLandscapeRight:
      shown = front ? CameraImageDown : CameraImageUp;
      break;
    case CameraDeviceLandscapeLeft:
      shown = front ? CameraImageUp : CameraImageDown;
      break;
    default:
      shown = CameraImageLeft;
      break;
  }
  if (!CameraMirrorsFrames(front, mirrorFrontCamera)) {
    return shown;
  }
  // The same picture, its left and right swapped as it is shown.
  switch (shown) {
    case CameraImageRight:
      return CameraImageLeftMirrored;
    case CameraImageLeft:
      return CameraImageRightMirrored;
    case CameraImageDown:
      return CameraImageDownMirrored;
    default:
      return CameraImageUpMirrored;
  }
}

/// Quarter turns clockwise that stand a video upright, recorded with the
/// phone held as [device]. A selfie that is NOT mirrored leans the other way.
static inline int CameraVideoQuarterTurns(int device, bool front, bool mirrorFrontCamera) {
  int turns;
  switch (device) {
    case CameraDeviceLandscapeLeft:
      turns = -1;
      break;
    case CameraDeviceLandscapeRight:
      turns = 1;
      break;
    case CameraDeviceUpsideDown:
      return 2;
    default:
      return 0;
  }
  return front && !CameraMirrorsFrames(front, mirrorFrontCamera) ? -turns : turns;
}

#endif /* CameraMirror_h */
