import Flutter
import UIKit
import truly_ios_calls

/// The Flutter app is started here, not by a storyboard (2026-12-27): a call's
/// push starts this app with no screen at all, and the call must be connected
/// then too. It starts once, for whichever comes first, the screen
/// (SceneDelegate) or a call; never for any other push, so being woken for a
/// moment does not make someone look online.
@main
@objc class AppDelegate: FlutterAppDelegate {
  private var engine: FlutterEngine?

  /// The one Flutter app, started if it is not running.
  func startedEngine() -> FlutterEngine {
    if let engine = engine { return engine }
    let made = FlutterEngine(name: "truly_one", project: nil, allowHeadlessExecution: true)
    engine = made
    made.run()
    GeneratedPluginRegistrant.register(with: made)
    return made
  }

  override func application(
    _ application: UIApplication,
    didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]?
  ) -> Bool {
    // Before anything else: the push that started the app waits for this.
    TrulyIosCalls.shared.start { [weak self] in _ = self?.startedEngine() }
    return super.application(application, didFinishLaunchingWithOptions: launchOptions)
  }
}
