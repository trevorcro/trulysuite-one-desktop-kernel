// Where the sound plays on an iPhone (2026-12-22, the user: the Music
// Player played to the phone's speaker with the Kia connected; "Let user
// select where to route to, do this on all platforms."): iOS's own route
// picker, the AirPlay sheet that lists the iPhone, headphones, Bluetooth
// cars and speakers, and AirPlay.
//
// Channel `trulysuite/audio_output`, method `pick` answers "switcher" once
// the sheet is asked for, "none" when there is no window to show it from.
// Method `route` (2026-12-28) answers what a call really uses now, from the
// audio session's current route, in the Android plugin's words.
// AVRoutePickerView has no call to open it, so one is put in the window
// (tiny and clear, so nothing shows) and its own button is pressed.
import AVFoundation
import AVKit
import Flutter
import UIKit

public class TrulyAudioOutputPlugin: NSObject, FlutterPlugin {
  private var picker: AVRoutePickerView?

  public static func register(with registrar: FlutterPluginRegistrar) {
    let channel = FlutterMethodChannel(name: "trulysuite/audio_output",
                                       binaryMessenger: registrar.messenger())
    registrar.addMethodCallDelegate(TrulyAudioOutputPlugin(), channel: channel)
  }

  public func handle(_ call: FlutterMethodCall, result: @escaping FlutterResult) {
    switch call.method {
    case "pick":
      result(pick() ? "switcher" : "none")
    case "route":
      result(route())
    default:
      result(FlutterMethodNotImplemented)
    }
  }

  private func route() -> [String: String] {
    let now = AVAudioSession.sharedInstance().currentRoute
    var answer: [String: String] = [:]
    if let microphone = now.inputs.first {
      if microphone.portType == .builtInMic {
        // The one at the back goes with the speaker; the rest are the phone's.
        let back = microphone.selectedDataSource?.orientation == .back
        answer["input"] = back ? "speaker" : "earpiece"
      } else {
        answer["input"] = kindOf(microphone.portType)
        answer["inputName"] = microphone.portName
      }
    }
    if let output = now.outputs.first {
      answer["output"] = kindOf(output.portType)
    }
    return answer
  }

  private func kindOf(_ port: AVAudioSession.Port) -> String {
    switch port {
    case .bluetoothHFP, .bluetoothA2DP, .bluetoothLE: return "bluetooth"
    case .headphones, .headsetMic, .usbAudio, .lineIn, .lineOut: return "wired"
    case .builtInReceiver: return "earpiece"
    case .builtInSpeaker: return "speaker"
    default: return "other"
    }
  }

  private func window() -> UIWindow? {
    let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
    for scene in scenes where scene.activationState == .foregroundActive {
      if let w = scene.windows.first(where: { $0.isKeyWindow }) ?? scene.windows.first { return w }
    }
    return scenes.first?.windows.first
  }

  private func pick() -> Bool {
    guard let window = window() else { return false }
    let view = picker ?? AVRoutePickerView(frame: CGRect(x: 0, y: 0, width: 1, height: 1))
    picker = view
    view.alpha = 0.01
    view.prioritizesVideoDevices = false
    if view.superview !== window { window.addSubview(view) }
    guard let button = view.subviews.compactMap({ $0 as? UIButton }).first else { return false }
    button.sendActions(for: .touchUpInside)
    return true
  }
}
