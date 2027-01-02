import Flutter
import UIKit

/// Joins the Flutter app to TrulyIosCalls, which outlives it: a call can
/// ring before the app has started.
public class TrulyIosCallsPlugin: NSObject, FlutterPlugin {
  public static func register(with registrar: FlutterPluginRegistrar) {
    let channel = FlutterMethodChannel(
      name: "trulysuite/ios_calls", binaryMessenger: registrar.messenger())
    registrar.addMethodCallDelegate(TrulyIosCallsPlugin(), channel: channel)
    TrulyIosCalls.shared.attach(channel)
  }

  public func handle(_ call: FlutterMethodCall, result: @escaping FlutterResult) {
    TrulyIosCalls.shared.handle(call, result: result)
  }
}
