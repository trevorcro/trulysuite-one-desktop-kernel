//
//  VideoController.m
//  camerawesome
//
//  Created by Dimitri Dessus on 17/12/2020.
//

#import "VideoController.h"
#import "CameraMirror.h"
#import "RecordingClock.h"
#import <CoreImage/CoreImage.h>

FourCharCode const videoFormat = kCVPixelFormatType_32BGRA;

@implementation VideoController {
  // TRULY PATCH (2026-12-31): the cameras switched while recording.
  RecordingClock _clock;
  /// The first frame's size: every frame of the video has it.
  size_t _frameWidth;
  size_t _frameHeight;
  /// How the phone was held when the recording began (UIDeviceOrientation),
  /// and the way the video is turned for it.
  int _heldAtStart;
  int _turnsAtStart;
  /// The camera open now needs its frames the other way up.
  BOOL _upsideDown;
  CVPixelBufferPoolRef _pool;
  CIContext *_drawing;
}

- (void)dealloc {
  CVPixelBufferPoolRelease(_pool);
}

- (instancetype)init {
  self = [super init];
  _isRecording = NO;
  _isAudioEnabled = YES;
  _isPaused = NO;
  
  return self;
}

# pragma mark - User video interactions

/// Start recording video at given path
- (void)recordVideoAtPath:(NSString *)path captureDevice:(AVCaptureDevice *)device orientation:(NSInteger)orientation audioSetupCallback:(OnAudioSetup)audioSetupCallback videoWriterCallback:(OnVideoWriterSetup)videoWriterCallback options:(CupertinoVideoOptions *)options quality:(VideoRecordingQuality)quality completion:(nonnull void (^)(FlutterError * _Nullable))completion {
  _options = options;
  _recordingQuality = quality;
  _isPaused = NO;
  RecordingClockStart(&_clock);
  _frameWidth = 0;
  _frameHeight = 0;
  _upsideDown = NO;
  CVPixelBufferPoolRelease(_pool);
  _pool = NULL;
  _heldAtStart = (int)[[UIDevice currentDevice] orientation];
  _turnsAtStart = CameraVideoQuarterTurns(_heldAtStart, _front, _mirrorFrontCamera);
  
  // Create audio & video writer
  if (![self setupWriterForPath:path audioSetupCallback:audioSetupCallback options:options completion:completion]) {
    completion([FlutterError errorWithCode:@"VIDEO_ERROR" message:@"impossible to write video at path" details:path]);
    return;
  }
  // Call parent to add delegates for video & audio (if needed)
  videoWriterCallback();
  
  _isRecording = YES;
  _orientation = orientation;
  _captureDevice = device;
  
  // Change video FPS if provided
  if (_options && _options.fps != nil && _options.fps > 0) {
    [self adjustCameraFPS:_options.fps];
  }
}

/// Stop recording video
- (void)stopRecordingVideo:(nonnull void (^)(NSNumber * _Nullable, FlutterError * _Nullable))completion {
  if (_options && _options.fps != nil && _options.fps > 0) {
    // Reset camera FPS
    [self adjustCameraFPS:@(30)];
  }
  
  if (_isRecording) {
    _isRecording = NO;
    if (_videoWriter.status != AVAssetWriterStatusUnknown) {
      [_videoWriter finishWritingWithCompletionHandler:^{
        if (self->_videoWriter.status == AVAssetWriterStatusCompleted) {
          completion(@(YES), nil);
        } else {
          completion(@(NO), [FlutterError errorWithCode:@"VIDEO_ERROR" message:@"impossible to completely write video" details:@""]);
        }
      }];
    } else {
      // TRULY PATCH: stopped before its first frame; upstream never answered.
      completion(@(NO), [FlutterError errorWithCode:@"VIDEO_ERROR" message:@"nothing was recorded" details:@""]);
    }
  } else {
    completion(@(NO), [FlutterError errorWithCode:@"VIDEO_ERROR" message:@"video is not recording" details:@""]);
  }
}

- (void)pauseVideoRecording {
  _isPaused = YES;
}

- (void)resumeVideoRecording {
  RecordingClockJoin(&_clock);
  _isPaused = NO;
}

/// TRULY PATCH: another camera from the next frame on, into the same video.
/// Called with the capture session stopped.
- (void)switchedToDevice:(AVCaptureDevice *)device front:(bool)front {
  if (!_isRecording) {
    return;
  }
  _captureDevice = device;
  _front = front;
  RecordingClockJoin(&_clock);
  // The video was turned once, for the first camera (CameraMirror.h): one
  // that leans the other way is half a turn off.
  _upsideDown = CameraVideoQuarterTurns(_heldAtStart, _front, _mirrorFrontCamera) != _turnsAtStart;
  if (_options && _options.fps != nil && [_options.fps intValue] > 0) {
    [self adjustCameraFPS:_options.fps];
  }
}

/// [frame] as the video takes it: itself, or, after a switch to a camera of
/// another size or leaning the other way, drawn at the first one's size.
- (nullable CVPixelBufferRef)fitted:(CVPixelBufferRef)frame CF_RETURNS_RETAINED {
  size_t width = CVPixelBufferGetWidth(frame);
  size_t height = CVPixelBufferGetHeight(frame);
  if (_frameWidth == 0) {
    _frameWidth = width;
    _frameHeight = height;
  }
  if (width == _frameWidth && height == _frameHeight && !_upsideDown) {
    return CVPixelBufferRetain(frame);
  }
  if (_pool == NULL) {
    NSDictionary *attributes = @{
      (NSString *)kCVPixelBufferPixelFormatTypeKey: @(videoFormat),
      (NSString *)kCVPixelBufferWidthKey: @(_frameWidth),
      (NSString *)kCVPixelBufferHeightKey: @(_frameHeight),
      (NSString *)kCVPixelBufferIOSurfacePropertiesKey: @{},
    };
    CVPixelBufferPoolCreate(kCFAllocatorDefault, NULL, (__bridge CFDictionaryRef)attributes, &_pool);
  }
  if (_drawing == nil) {
    // The colours as they are: nothing converted.
    _drawing = [CIContext contextWithOptions:@{kCIContextWorkingColorSpace: [NSNull null]}];
  }
  CVPixelBufferRef drawn = NULL;
  if (_pool == NULL || CVPixelBufferPoolCreatePixelBuffer(kCFAllocatorDefault, _pool, &drawn) != kCVReturnSuccess) {
    return NULL;
  }
  // Filling the frame, from its middle; half a turn is both ways negative.
  CGFloat scale = MAX((CGFloat)_frameWidth / width, (CGFloat)_frameHeight / height);
  CGFloat way = _upsideDown ? -scale : scale;
  CGAffineTransform place = CGAffineTransformMakeTranslation(-(CGFloat)width / 2, -(CGFloat)height / 2);
  place = CGAffineTransformConcat(place, CGAffineTransformMakeScale(way, way));
  place = CGAffineTransformConcat(place, CGAffineTransformMakeTranslation((CGFloat)_frameWidth / 2, (CGFloat)_frameHeight / 2));
  CIImage *picture = [CIImage imageWithCVPixelBuffer:frame options:@{kCIImageColorSpace: [NSNull null]}];
  [_drawing render:[picture imageByApplyingTransform:place]
   toCVPixelBuffer:drawn
            bounds:CGRectMake(0, 0, _frameWidth, _frameHeight)
        colorSpace:nil];
  CVBufferPropagateAttachments(frame, drawn);
  return drawn;
}

# pragma mark - Audio & Video writers

/// Setup video channel & write file on path
- (BOOL)setupWriterForPath:(NSString *)path audioSetupCallback:(OnAudioSetup)audioSetupCallback options:(CupertinoVideoOptions *)options completion:(nonnull void (^)(FlutterError * _Nullable))completion {
  NSError *error = nil;
  NSURL *outputURL;
  if (path != nil) {
    outputURL = [NSURL fileURLWithPath:path];
  } else {
    return NO;
  }
  if (_isAudioEnabled && !_isAudioSetup) {
    audioSetupCallback();
  }
  
  // Read from options if available
  AVVideoCodecType codecType = [self getBestCodecTypeAccordingOptions:options];
  AVFileType fileType = [self getBestFileTypeAccordingOptions:options];
  CGSize videoSize = [self getBestVideoSizeAccordingQuality: _recordingQuality];
    
  NSDictionary *videoSettings = @{
    AVVideoCodecKey   : codecType,
    AVVideoWidthKey   : @(videoSize.height),
    AVVideoHeightKey  : @(videoSize.width),
  };
  
  _videoWriterInput = [AVAssetWriterInput assetWriterInputWithMediaType:AVMediaTypeVideo outputSettings:videoSettings];
  [_videoWriterInput setTransform:[self getVideoOrientation]];
  
  _videoAdaptor = [AVAssetWriterInputPixelBufferAdaptor
                   assetWriterInputPixelBufferAdaptorWithAssetWriterInput:_videoWriterInput
                   sourcePixelBufferAttributes:@{
    (NSString *)kCVPixelBufferPixelFormatTypeKey: @(videoFormat)
  }];
  
  NSParameterAssert(_videoWriterInput);
  _videoWriterInput.expectsMediaDataInRealTime = YES;
  
  _videoWriter = [[AVAssetWriter alloc] initWithURL:outputURL
                                           fileType:fileType
                                              error:&error];
  NSParameterAssert(_videoWriter);
  if (error) {
    completion([FlutterError errorWithCode:@"VIDEO_ERROR" message:@"impossible to create video writer, check your options" details:error.description]);
    return NO;
  }
  
  [_videoWriter addInput:_videoWriterInput];
  
  if (_isAudioEnabled) {
    AudioChannelLayout acl;
    bzero(&acl, sizeof(acl));
    acl.mChannelLayoutTag = kAudioChannelLayoutTag_Mono;
    NSDictionary *audioOutputSettings = nil;
    
    audioOutputSettings = [NSDictionary
                           dictionaryWithObjectsAndKeys:[NSNumber numberWithInt:kAudioFormatMPEG4AAC], AVFormatIDKey,
                           [NSNumber numberWithFloat:44100.0], AVSampleRateKey,
                           [NSNumber numberWithInt:1], AVNumberOfChannelsKey,
                           [NSData dataWithBytes:&acl length:sizeof(acl)],
                           AVChannelLayoutKey, nil];
    _audioWriterInput = [AVAssetWriterInput assetWriterInputWithMediaType:AVMediaTypeAudio
                                                           outputSettings:audioOutputSettings];
    _audioWriterInput.expectsMediaDataInRealTime = YES;
    
    [_videoWriter addInput:_audioWriterInput];
  }
  
  return YES;
}

- (CGAffineTransform)getVideoOrientation {
  // TRULY PATCH: CameraMirror.h.
  int turns = CameraVideoQuarterTurns((int)[[UIDevice currentDevice] orientation], _front, _mirrorFrontCamera);
  return turns == 0 ? CGAffineTransformIdentity : CGAffineTransformMakeRotation(turns * M_PI_2);
}

/// Append audio data
- (void)newAudioSample:(CMSampleBufferRef)sampleBuffer {
  if (_videoWriter.status != AVAssetWriterStatusWriting) {
    if (_videoWriter.status == AVAssetWriterStatusFailed) {
      //      *error = [FlutterError errorWithCode:@"VIDEO_ERROR" message:@"writing video failed" details:_videoWriter.error];
    }
    return;
  }
  if (_audioWriterInput.readyForMoreMediaData) {
    if (![_audioWriterInput appendSampleBuffer:sampleBuffer]) {
      //      *error = [FlutterError errorWithCode:@"VIDEO_ERROR" message:@"adding audio channel failed" details:_videoWriter.error];
    }
  }
}

/// Adjust time to sync audio & video
- (CMSampleBufferRef)adjustTime:(CMSampleBufferRef)sample by:(CMTime)offset CF_RETURNS_RETAINED {
  CMItemCount count;
  CMSampleBufferGetSampleTimingInfoArray(sample, 0, nil, &count);
  CMSampleTimingInfo *pInfo = malloc(sizeof(CMSampleTimingInfo) * count);
  CMSampleBufferGetSampleTimingInfoArray(sample, count, pInfo, &count);
  for (CMItemCount i = 0; i < count; i++) {
    pInfo[i].decodeTimeStamp = CMTimeSubtract(pInfo[i].decodeTimeStamp, offset);
    pInfo[i].presentationTimeStamp = CMTimeSubtract(pInfo[i].presentationTimeStamp, offset);
  }
  CMSampleBufferRef sout = NULL;
  CMSampleBufferCreateCopyWithNewTiming(nil, sample, count, pInfo, &sout);
  free(pInfo);
  return sout;
}

/// Adjust video preview & recording to specified FPS
- (void)adjustCameraFPS:(NSNumber *)fps {
  NSArray *frameRateRanges = _captureDevice.activeFormat.videoSupportedFrameRateRanges;
  
  if (frameRateRanges.count > 0) {
    AVFrameRateRange *frameRateRange = frameRateRanges.firstObject;
    NSError *error = nil;
    
    if ([_captureDevice lockForConfiguration:&error]) {
      CMTime frameDuration = CMTimeMake(1, [fps intValue]);
      if (CMTIME_COMPARE_INLINE(frameDuration, <=, frameRateRange.maxFrameDuration) && CMTIME_COMPARE_INLINE(frameDuration, >=, frameRateRange.minFrameDuration)) {
        _captureDevice.activeVideoMinFrameDuration = frameDuration;
      }
      [_captureDevice unlockForConfiguration];
    }
  }
}

# pragma mark - Camera Delegates
- (void)captureOutput:(AVCaptureOutput *)output didOutputSampleBuffer:(CMSampleBufferRef)sampleBuffer fromConnection:(AVCaptureConnection *)connection captureVideoOutput:(AVCaptureVideoDataOutput *)captureVideoOutput {
  
  if (self.isPaused) {
    return;
  }
  
  if (_videoWriter.status == AVAssetWriterStatusFailed) {
    //    _result([FlutterError errorWithCode:@"VIDEO_ERROR" message:@"impossible to write video " details:_videoWriter.error]);
    return;
  }
  
  // TRULY PATCH: when it goes into the video is RecordingClock.h's to say.
  int64_t at = [self nanoseconds:CMSampleBufferGetPresentationTimeStamp(sampleBuffer)];
  int64_t into = 0;
  BOOL isVideo = output == captureVideoOutput;
  if (isVideo) {
    if (!RecordingClockVideo(&_clock, at, &into)) {
      return;
    }
  } else if (!RecordingClockAudio(&_clock, at, [self nanoseconds:CMSampleBufferGetDuration(sampleBuffer)], &into)) {
    return;
  }

  if (_videoWriter.status == AVAssetWriterStatusUnknown) {
    [_videoWriter startWriting];
    [_videoWriter startSessionAtSourceTime:CMTimeMake(into, NSEC_PER_SEC)];
  }
  if (_videoWriter.status != AVAssetWriterStatusWriting) {
    return;
  }

  if (isVideo) {
    CVPixelBufferRef frame = CMSampleBufferGetImageBuffer(sampleBuffer);
    if (frame == NULL || !_videoWriterInput.readyForMoreMediaData) {
      return;
    }
    CVPixelBufferRef fitted = [self fitted:frame];
    if (fitted != NULL) {
      [_videoAdaptor appendPixelBuffer:fitted withPresentationTime:CMTimeMake(into, NSEC_PER_SEC)];
      CVPixelBufferRelease(fitted);
    }
  } else if (_clock.offset == 0) {
    [self newAudioSample:sampleBuffer];
  } else {
    CMSampleBufferRef moved = [self adjustTime:sampleBuffer by:CMTimeMake(_clock.offset, NSEC_PER_SEC)];
    if (moved != NULL) {
      [self newAudioSample:moved];
      CFRelease(moved);
    }
  }
}

- (int64_t)nanoseconds:(CMTime)time {
  return CMTIME_IS_NUMERIC(time) ? CMTimeConvertScale(time, NSEC_PER_SEC, kCMTimeRoundingMethod_RoundHalfAwayFromZero).value : 0;
}

# pragma mark - Settings converters

- (AVFileType)getBestFileTypeAccordingOptions:(CupertinoVideoOptions *)options {
  AVFileType fileType = AVFileTypeQuickTimeMovie;
  
  if (options && options != (id)[NSNull null]) {
    CupertinoFileType type = options.fileType;
    switch (type) {
      case CupertinoFileTypeQuickTimeMovie:
        fileType = AVFileTypeQuickTimeMovie;
        break;
      case CupertinoFileTypeMpeg4:
        fileType = AVFileTypeMPEG4;
        break;
      case CupertinoFileTypeAppleM4V:
        fileType = AVFileTypeAppleM4V;
        break;
      case CupertinoFileTypeType3GPP:
        fileType = AVFileType3GPP;
        break;
      case CupertinoFileTypeType3GPP2:
        fileType = AVFileType3GPP2;
        break;
      default:
        break;
    }
  }
  
  return fileType;
}

- (AVVideoCodecType)getBestCodecTypeAccordingOptions:(CupertinoVideoOptions *)options {
  AVVideoCodecType codecType = AVVideoCodecTypeH264;
  if (options && options != (id)[NSNull null]) {
    CupertinoCodecType codec = options.codec;
    switch (codec) {
      case CupertinoCodecTypeH264:
        codecType = AVVideoCodecTypeH264;
        break;
      case CupertinoCodecTypeHevc:
        codecType = AVVideoCodecTypeHEVC;
        break;
      case CupertinoCodecTypeHevcWithAlpha:
        codecType = AVVideoCodecTypeHEVCWithAlpha;
        break;
      case CupertinoCodecTypeJpeg:
        codecType = AVVideoCodecTypeJPEG;
        break;
      case CupertinoCodecTypeAppleProRes4444:
        codecType = AVVideoCodecTypeAppleProRes4444;
        break;
      case CupertinoCodecTypeAppleProRes422:
        codecType = AVVideoCodecTypeAppleProRes422;
        break;
      case CupertinoCodecTypeAppleProRes422HQ:
        codecType = AVVideoCodecTypeAppleProRes422HQ;
        break;
      case CupertinoCodecTypeAppleProRes422LT:
        codecType = AVVideoCodecTypeAppleProRes422LT;
        break;
      case CupertinoCodecTypeAppleProRes422Proxy:
        codecType = AVVideoCodecTypeAppleProRes422Proxy;
        break;
      default:
        break;
    }
  }
  return codecType;
}

- (CGSize)getBestVideoSizeAccordingQuality:(VideoRecordingQuality)quality {
  CGSize size;
  switch (quality) {
    case VideoRecordingQualityUhd:
    case VideoRecordingQualityHighest:
      if (@available(iOS 9.0, *)) {
        if ([_captureDevice supportsAVCaptureSessionPreset:AVCaptureSessionPreset3840x2160]) {
          size = CGSizeMake(3840, 2160);
        } else {
          size = CGSizeMake(1920, 1080);
        }
      } else {
        return CGSizeMake(1920, 1080);
      }
      break;
    case VideoRecordingQualityFhd:
      size = CGSizeMake(1920, 1080);
      break;
    case VideoRecordingQualityHd:
      size = CGSizeMake(1280, 720);
      break;
    case VideoRecordingQualitySd:
    case VideoRecordingQualityLowest:
      size = CGSizeMake(960, 540);
      break;
  }
    
  // ensure video output size does not exceed capture session size
  if (size.width > _previewSize.width) {
    size = _previewSize;
  }
  
  return size;
}

# pragma mark - Setter
- (void)setIsAudioEnabled:(bool)isAudioEnabled {
  _isAudioEnabled = isAudioEnabled;
}
- (void)setIsAudioSetup:(bool)isAudioSetup {
  _isAudioSetup = isAudioSetup;
}

- (void)setPreviewSize:(CGSize)previewSize {
  _previewSize = previewSize;
}

@end
