// ARKit for the Camera's AR sphere on the iPhone (2026-12-16, the user: "AR
// sphere on iPhone, which would use Apple's equivalent of ARCore ... DO
// THESE"): the SAME channels, answers and events as Android's
// TrulyArCorePlugin.kt, so truly_arcore's one Dart API serves both. World
// tracking only: no planes, no scene reconstruction, no light estimation,
// nothing sent anywhere (ARKit runs on the phone). The camera permission is
// the app's own NSCameraUsageDescription; no Info.plist key of ours, and no
// UIRequiredDeviceCapabilities: an iPhone without ARKit installs the app
// and simply is not offered AR sphere.
//
// trulysuite/arcore (method):
//   availability   "installed" (ARWorldTrackingConfiguration.isSupported) or
//                  "unsupported"; there is nothing to install on an iPhone
//   install        the same answer
//   open           {textureId, width, height (the picture as shown, the
//                  phone upright), imageWidth, imageHeight,
//                  sensorOrientation: 90}; errors "no_camera_permission",
//                  "unsupported", "failed"
//   pause / resume / close
//   torch {on}     the back camera's torch (iOS 16+: ARKit's own capture
//                  device), else false
//   grab           the next tracked frame: {jpeg, width, height (as stored,
//                  the sensor's way round), tracking, state, q, p, image,
//                  texture, t}, or null
// trulysuite/arcore/events (event): about 30 a second, {tracking, state,
//   reason, q: [x, y, z, w], p: [x, y, z], image: [fx, fy, w, h],
//   texture: [fx, fy, w, h], t}.
//
// The pose, as Android's: q and p are the camera's pose for the phone held
// upright (portrait), its axes the phone's own (x right along the screen, y
// up along it, z out of it; the back camera looks down -z), in ARKit's world
// (worldAlignment .gravity: y up against gravity, x and z level, -z where
// the camera first looked), the same world as ARCore's. ARKit's
// camera.transform has the SENSOR's axes (landscape: x along the long side
// from the front camera to the bottom, y across, z out of the screen);
// viewMatrix(for: .portrait) is ARKit's own turn of them to the phone held
// upright, so its inverse's columns are the phone's axes in the world:
// exactly ARCore's display-oriented pose for ROTATION_0. The Dart side
// turns that world into the panorama's (ArPose: (X, Y, Z) -> (X, -Z, Y)).
//
// The picture: each frame's capturedImage (YCbCr, landscape) turned upright
// (CIImage .oriented(.right), what EXIF orientation 6 means) and scaled to
// at most 1280 on its long side into a BGRA pixel buffer from a pool, which
// Flutter takes through FlutterTexture.copyPixelBuffer.
//
// A frame (grab): the capturedImage as it is stored (landscape) made a JPEG
// with EXIF orientation 6, as Android's are (the back sensor's 90 degrees),
// so the stitcher turns it upright the same way, with that frame's pose and
// the camera's intrinsics.
import ARKit
import AVFoundation
import CoreImage
import CoreVideo
import Flutter
import ImageIO
import UIKit

public class TrulyArCorePlugin: NSObject, FlutterPlugin, FlutterStreamHandler {
    private let textures: FlutterTextureRegistry
    private var sink: FlutterEventSink?
    private var camera: ArKitCamera?

    init(textures: FlutterTextureRegistry) {
        self.textures = textures
        super.init()
    }

    public static func register(with registrar: FlutterPluginRegistrar) {
        let instance = TrulyArCorePlugin(textures: registrar.textures())
        let methods = FlutterMethodChannel(
            name: "trulysuite/arcore",
            binaryMessenger: registrar.messenger())
        registrar.addMethodCallDelegate(instance, channel: methods)
        let events = FlutterEventChannel(
            name: "trulysuite/arcore/events",
            binaryMessenger: registrar.messenger())
        events.setStreamHandler(instance)
    }

    public func onListen(withArguments arguments: Any?,
                         eventSink events: @escaping FlutterEventSink) -> FlutterError? {
        sink = events
        return nil
    }

    public func onCancel(withArguments arguments: Any?) -> FlutterError? {
        sink = nil
        return nil
    }

    private var supported: Bool { ARWorldTrackingConfiguration.isSupported }

    public func handle(_ call: FlutterMethodCall, result: @escaping FlutterResult) {
        switch call.method {
        case "availability", "install":
            result(supported ? "installed" : "unsupported")
        case "open":
            open(result)
        case "pause":
            camera?.pause()
            result(nil)
        case "resume":
            camera?.resume()
            result(nil)
        case "close":
            closeCamera()
            result(nil)
        case "torch":
            let on = (call.arguments as? [String: Any])?["on"] as? Bool ?? false
            result(camera?.torch(on) ?? false)
        case "grab":
            if let cam = camera {
                cam.grab(result)
            } else {
                result(nil)
            }
        default:
            result(FlutterMethodNotImplemented)
        }
    }

    private func closeCamera() {
        camera?.close()
        camera = nil
    }

    private func open(_ result: @escaping FlutterResult) {
        guard supported else {
            result(FlutterError(code: "unsupported",
                                message: "This iPhone has no ARKit world tracking",
                                details: nil))
            return
        }
        switch AVCaptureDevice.authorizationStatus(for: .video) {
        case .authorized:
            start(result)
        case .notDetermined:
            AVCaptureDevice.requestAccess(for: .video) { granted in
                DispatchQueue.main.async {
                    if granted {
                        self.start(result)
                    } else {
                        result(FlutterError(code: "no_camera_permission",
                                            message: "The camera was not allowed",
                                            details: nil))
                    }
                }
            }
        default:
            result(FlutterError(code: "no_camera_permission",
                                message: "The camera is not allowed",
                                details: nil))
        }
    }

    private func start(_ result: @escaping FlutterResult) {
        closeCamera()
        let cam = ArKitCamera(textures: textures) { [weak self] event in
            self?.sink?(event)
        }
        camera = cam
        if let info = cam.open() {
            result(info)
        } else {
            if camera === cam { camera = nil }
            cam.close()
            result(FlutterError(code: "failed", message: "Could not open ARKit",
                                details: nil))
        }
    }
}

/// One ARKit session (one at a time), its picture a Flutter texture.
final class ArKitCamera: NSObject, ARSessionDelegate, FlutterTexture {
    private let textures: FlutterTextureRegistry
    private let onEvent: ([String: Any]) -> Void
    private let session = ARSession()
    private let configuration = ARWorldTrackingConfiguration()
    /// ARKit's frames arrive here; every field below but [latest] is
    /// touched on it only (open's set-up comes before the session runs).
    private let queue = DispatchQueue(label: "trulysuite.arkit")
    private let encoder = DispatchQueue(label: "trulysuite.arkit.jpeg")
    private let ciContext = CIContext(options: [.cacheIntermediates: false])
    private let colourSpace = CGColorSpaceCreateDeviceRGB()

    private var textureId: Int64 = -1
    private let lock = NSLock()
    private var latest: CVPixelBuffer?
    private var pool: CVPixelBufferPool?
    private var shownWidth = 0
    private var shownHeight = 0

    private var running = false
    private var closed = false
    private var pendingGrab: FlutterResult?
    /// ARKit runs at 60 a second; the picture and the poses go at about
    /// 30, as ARCore's do (grabs are answered from any frame).
    private var lastSent: TimeInterval = 0
    private static let every: TimeInterval = 1.0 / 32.0
    /// The picture's long side at most this (the preview only).
    private static let shownLong: CGFloat = 1280

    init(textures: FlutterTextureRegistry,
         onEvent: @escaping ([String: Any]) -> Void) {
        self.textures = textures
        self.onEvent = onEvent
        super.init()
    }

    /// Sets the session up and runs it: {textureId, width, height, ...}.
    func open() -> [String: Any]? {
        let format = ArKitCamera.bestFormat()
        if let f = format { configuration.videoFormat = f }
        configuration.worldAlignment = .gravity
        configuration.planeDetection = []
        configuration.isLightEstimationEnabled = false
        configuration.isAutoFocusEnabled = true
        configuration.environmentTexturing = .none

        let image = configuration.videoFormat.imageResolution
        let long = max(image.width, image.height)
        let scale = min(1, ArKitCamera.shownLong / max(1, long))
        // Upright: the sensor's height across, its width down. Even sizes.
        shownWidth = max(2, Int((image.height * scale).rounded()) & ~1)
        shownHeight = max(2, Int((image.width * scale).rounded()) & ~1)

        let attributes: [String: Any] = [
            kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA,
            kCVPixelBufferWidthKey as String: shownWidth,
            kCVPixelBufferHeightKey as String: shownHeight,
            kCVPixelBufferIOSurfacePropertiesKey as String: [String: Any](),
            kCVPixelBufferMetalCompatibilityKey as String: true,
        ]
        var made: CVPixelBufferPool?
        CVPixelBufferPoolCreate(nil, nil, attributes as CFDictionary, &made)
        guard let p = made else { return nil }
        pool = p

        textureId = textures.register(self)
        session.delegate = self
        session.delegateQueue = queue
        running = true
        session.run(configuration, options: [.resetTracking, .removeExistingAnchors])
        return [
            "textureId": textureId,
            "width": shownWidth,
            "height": shownHeight,
            "imageWidth": Int(image.width),
            "imageHeight": Int(image.height),
            "sensorOrientation": 90,
        ]
    }

    /// The biggest 4:3 format of 30 a second or more whose long side is at
    /// most 1920 (the frames stitched; 4K would slow tracking), else the
    /// biggest of those of any shape, else ARKit's default.
    private static func bestFormat() -> ARConfiguration.VideoFormat? {
        let formats = ARWorldTrackingConfiguration.supportedVideoFormats
        func long(_ f: ARConfiguration.VideoFormat) -> CGFloat {
            max(f.imageResolution.width, f.imageResolution.height)
        }
        func area(_ f: ARConfiguration.VideoFormat) -> CGFloat {
            f.imageResolution.width * f.imageResolution.height
        }
        func fourByThree(_ f: ARConfiguration.VideoFormat) -> Bool {
            let w = f.imageResolution.width, h = f.imageResolution.height
            return abs(max(w, h) / max(1, min(w, h)) - 4.0 / 3.0) < 0.03
        }
        let usable = formats.filter { $0.framesPerSecond >= 30 && long($0) <= 1920 }
        let square = usable.filter(fourByThree)
        return (square.isEmpty ? usable : square).max { area($0) < area($1) }
    }

    func pause() {
        queue.async {
            self.running = false
            self.answerGrab(nil)
            self.session.pause()
        }
    }

    func resume() {
        queue.async {
            if self.running || self.closed { return }
            self.running = true
            // No reset: the world, and where capturing started, kept.
            self.session.run(self.configuration)
        }
    }

    func close() {
        queue.async {
            if self.closed { return }
            self.closed = true
            self.running = false
            self.answerGrab(nil)
            self.session.pause()
            self.session.delegate = nil
            let id = self.textureId
            DispatchQueue.main.async {
                if id >= 0 { self.textures.unregisterTexture(id) }
            }
            self.lock.lock()
            self.latest = nil
            self.lock.unlock()
        }
    }

    /// The back camera's torch through ARKit's own capture device (iOS 16).
    func torch(_ on: Bool) -> Bool {
        if #available(iOS 16.0, *) {
            guard let device =
                ARWorldTrackingConfiguration.configurableCaptureDeviceForPrimaryCamera,
                device.hasTorch,
                device.isTorchModeSupported(on ? .on : .off)
            else { return false }
            do {
                try device.lockForConfiguration()
                device.torchMode = on ? .on : .off
                device.unlockForConfiguration()
                return true
            } catch {
                return false
            }
        }
        return false
    }

    func grab(_ result: @escaping FlutterResult) {
        queue.async {
            if self.pendingGrab != nil || !self.running {
                DispatchQueue.main.async { result(nil) }
            } else {
                self.pendingGrab = result
            }
        }
    }

    private func answerGrab(_ value: Any?) {
        guard let r = pendingGrab else { return }
        pendingGrab = nil
        DispatchQueue.main.async { r(value) }
    }

    // ------------------------------------------------------ FlutterTexture

    func copyPixelBuffer() -> Unmanaged<CVPixelBuffer>? {
        lock.lock()
        defer { lock.unlock() }
        guard let b = latest else { return nil }
        return Unmanaged.passRetained(b)
    }

    // --------------------------------------------------------- ARKit's side

    func session(_ session: ARSession, didUpdate frame: ARFrame) {
        guard running, !closed else { return }
        let event = ArKitCamera.eventOf(frame)
        let due = frame.timestamp - lastSent >= ArKitCamera.every
        if due {
            lastSent = frame.timestamp
            draw(frame.capturedImage)
            DispatchQueue.main.async { self.onEvent(event) }
        }
        guard let r = pendingGrab else { return }
        if event["tracking"] as? Bool != true {
            answerGrab(nil)
            return
        }
        pendingGrab = nil
        let pixels = frame.capturedImage
        let width = CVPixelBufferGetWidth(pixels)
        let height = CVPixelBufferGetHeight(pixels)
        encoder.async {
            let jpeg = self.jpegOf(pixels)
            var answer: [String: Any]? = nil
            if let jpeg = jpeg {
                var a = event
                a["jpeg"] = FlutterStandardTypedData(bytes: jpeg)
                a["width"] = width
                a["height"] = height
                answer = a
            }
            DispatchQueue.main.async { r(answer) }
        }
    }

    func session(_ session: ARSession, didFailWithError error: Error) {
        let code = (error as? ARError)?.code
        let reason: String
        switch code {
        case .cameraUnauthorized?:
            reason = "CAMERA_UNAVAILABLE"
        default:
            reason = "BAD_STATE"
        }
        running = false
        answerGrab(nil)
        sendProblem(reason)
    }

    func sessionWasInterrupted(_ session: ARSession) {
        answerGrab(nil)
        sendProblem("CAMERA_UNAVAILABLE")
    }

    private func sendProblem(_ reason: String) {
        let event: [String: Any] = ["tracking": false, "state": "STOPPED", "reason": reason]
        DispatchQueue.main.async { self.onEvent(event) }
    }

    /// The frame's tracking, pose (the phone upright) and intrinsics.
    private static func eventOf(_ frame: ARFrame) -> [String: Any] {
        let camera = frame.camera
        var event: [String: Any] = [:]
        switch camera.trackingState {
        case .normal:
            event["tracking"] = true
            event["state"] = "TRACKING"
        case .notAvailable:
            event["tracking"] = false
            event["state"] = "STOPPED"
            event["reason"] = "BAD_STATE"
        case .limited(let why):
            event["tracking"] = false
            event["state"] = "PAUSED"
            switch why {
            case .excessiveMotion:
                event["reason"] = "EXCESSIVE_MOTION"
            case .insufficientFeatures:
                event["reason"] = "INSUFFICIENT_FEATURES"
            case .initializing:
                event["reason"] = "INITIALIZING"
            case .relocalizing:
                event["reason"] = "RELOCALIZING"
            @unknown default:
                event["reason"] = "BAD_STATE"
            }
        }
        // The phone held upright's axes in the world (see the top).
        let upright = camera.viewMatrix(for: .portrait).inverse
        let turn = simd_float3x3(
            SIMD3(upright.columns.0.x, upright.columns.0.y, upright.columns.0.z),
            SIMD3(upright.columns.1.x, upright.columns.1.y, upright.columns.1.z),
            SIMD3(upright.columns.2.x, upright.columns.2.y, upright.columns.2.z))
        let q = simd_quatf(turn)
        event["q"] = [Double(q.imag.x), Double(q.imag.y), Double(q.imag.z), Double(q.real)]
        let at = camera.transform.columns.3
        event["p"] = [Double(at.x), Double(at.y), Double(at.z)]
        let k = camera.intrinsics
        let size = camera.imageResolution
        let intrinsics = [Double(k[0][0]), Double(k[1][1]),
                          Double(size.width), Double(size.height)]
        event["image"] = intrinsics
        // The texture is the same picture turned and scaled: the same view.
        event["texture"] = intrinsics
        event["t"] = Int64(frame.timestamp * 1_000_000_000)
        return event
    }

    /// The captured picture upright and scaled into a buffer for Flutter.
    private func draw(_ captured: CVPixelBuffer) {
        guard let pool = pool else { return }
        var made: CVPixelBuffer?
        CVPixelBufferPoolCreatePixelBuffer(nil, pool, &made)
        guard let buffer = made else { return }
        var image = CIImage(cvPixelBuffer: captured).oriented(.right)
        let e = image.extent
        image = image
            .transformed(by: CGAffineTransform(translationX: -e.origin.x, y: -e.origin.y))
            .transformed(by: CGAffineTransform(
                scaleX: CGFloat(shownWidth) / max(1, e.width),
                y: CGFloat(shownHeight) / max(1, e.height)))
        ciContext.render(
            image, to: buffer,
            bounds: CGRect(x: 0, y: 0, width: shownWidth, height: shownHeight),
            colorSpace: colourSpace)
        lock.lock()
        latest = buffer
        lock.unlock()
        textures.textureFrameAvailable(textureId)
    }

    /// The picture as stored (the sensor's landscape) as a JPEG carrying
    /// EXIF orientation 6 (turn 90 degrees clockwise to stand it up), as
    /// Android's frames do.
    private func jpegOf(_ pixels: CVPixelBuffer) -> Data? {
        let image = CIImage(cvPixelBuffer: pixels)
        guard let cg = ciContext.createCGImage(image, from: image.extent) else {
            return nil
        }
        let data = NSMutableData()
        guard let destination = CGImageDestinationCreateWithData(
            data as CFMutableData, "public.jpeg" as CFString, 1, nil)
        else { return nil }
        let properties: [CFString: Any] = [
            kCGImageDestinationLossyCompressionQuality: 0.92,
            kCGImagePropertyOrientation: 6,
        ]
        CGImageDestinationAddImage(destination, cg, properties as CFDictionary)
        guard CGImageDestinationFinalize(destination) else { return nil }
        return data as Data
    }
}
