import Flutter
import UIKit

/// The app's window, showing the Flutter app the AppDelegate started, or
/// starts now: one a call started with no screen is shown as it is, the call
/// going on.
class SceneDelegate: FlutterSceneDelegate {
  override func scene(
    _ scene: UIScene,
    willConnectTo session: UISceneSession,
    options connectionOptions: UIScene.ConnectionOptions
  ) {
    if let windowScene = scene as? UIWindowScene,
      let app = UIApplication.shared.delegate as? AppDelegate
    {
      let engine = app.startedEngine()
      // iOS may have let an earlier window go; an engine has one at a time.
      engine.viewController = nil
      let controller = FlutterViewController(engine: engine, nibName: nil, bundle: nil)
      // The launch screen until Flutter's first frame.
      _ = controller.loadDefaultSplashScreenView()
      let window = UIWindow(windowScene: windowScene)
      window.rootViewController = controller
      self.window = window
      window.makeKeyAndVisible()
    }
    super.scene(scene, willConnectTo: session, options: connectionOptions)
  }
}
