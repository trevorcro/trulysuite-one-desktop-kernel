import AVFoundation
import CallKit
import Flutter
import PushKit
import UIKit

/// Truly calls on the iPhone's own call screen (the user, 2026-12-27: "truly
/// one isnt ringing when i call jen on her iphone, she only gets the call if
/// truly one is open").
///
/// trulysuite.com sends a VoIP push for a call's offer (serverws ApnsVoip).
/// iOS starts the app for it, closed or locked, and asks one thing: that the
/// call is shown on its call screen at once, before anything else. An app
/// that does not is closed, and soon sent no more. So the call is rung here,
/// in Swift, and only then is the Flutter app started, to connect it.
///
/// Dart hears `event` on `trulysuite/ios_calls` ("token", "incoming",
/// "answer", "end", "mute", "failed"; kept until it says `ready`), and says `ready`,
/// `answered`, `ended`, `muted` and `contacts` (packages/truly_ios_calls, TrulyIosCalls).
///
/// The sound: iOS turns the audio on for a call once it is answered, and an
/// app that opens the microphone before that gets a silent call. `answered`
/// therefore returns only when the sound is on.
///
/// CallKit may not be used by apps offered in China's App Store.
public final class TrulyIosCalls: NSObject {
  public static let shared = TrulyIosCalls()

  /// How long an unanswered call rings here at most. Dart ends it sooner
  /// (45 s, or when the caller gives up); this is for when it cannot.
  private static let ringFor: TimeInterval = 50

  /// How long an answered call waits for an app that has not started (a
  /// phone restarted and not unlocked since).
  private static let startWait: TimeInterval = 30

  /// How long `answered` waits for the sound.
  private static let soundWait: TimeInterval = 4

  private final class Call {
    init(id: String, from: Int) {
      self.id = id
      self.from = from
    }
    let uuid = UUID()
    let id: String
    let from: Int
    var answered = false
    var answeredInApp = false
    var muted = false
    var timer: Timer?
  }

  private var startApp: (() -> Void)?
  private var registry: PKPushRegistry?
  private var provider: CXProvider?
  private let controller = CXCallController()
  private var calls: [Call] = []
  private var token = ""
  private var soundOn = false
  private var waitingForSound: [() -> Void] = []
  private var waitingForUnlock = false

  private var channel: FlutterMethodChannel?
  private var ready = false
  private var queued: [[String: Any]] = []

  // ------------------------------------------------------- from the app

  /// From the AppDelegate, as the app launches: iOS hands over the push that
  /// launched it only to a registry made by then. `startApp` starts the
  /// Flutter app when it is not running, and does nothing when it is.
  public func start(startApp: @escaping () -> Void) {
    guard registry == nil else { return }
    self.startApp = startApp

    let settings = CXProviderConfiguration()
    settings.supportsVideo = true
    settings.maximumCallGroups = 1
    settings.maximumCallsPerCallGroup = 1
    // A number or an address: a friend's contact, for its photo
    // (CallerContacts).
    settings.supportedHandleTypes = [.generic, .phoneNumber, .emailAddress]
    // The calls are in their chat; the Phone app's Recents could not call
    // them back.
    settings.includesCallsInRecents = false
    let provider = CXProvider(configuration: settings)
    provider.setDelegate(self, queue: .main)
    self.provider = provider

    let registry = PKPushRegistry(queue: .main)
    registry.delegate = self
    registry.desiredPushTypes = [.voIP]
    self.registry = registry

    // Put away, and about to be locked.
    for name in [
      UIApplication.didEnterBackgroundNotification,
      UIApplication.protectedDataWillBecomeUnavailableNotification,
    ] {
      NotificationCenter.default.addObserver(forName: name, object: nil, queue: .main) { _ in
        AccountKeychain.openAfterFirstUnlock()
      }
    }
  }

  func attach(_ channel: FlutterMethodChannel) {
    self.channel = channel
    ready = false
  }

  // ---------------------------------------------------------- from Dart

  func handle(_ call: FlutterMethodCall, result: @escaping FlutterResult) {
    let args = call.arguments as? [String: Any] ?? [:]
    let id = args["callId"] as? String ?? ""
    switch call.method {
    case "ready":
      // An app that never started this (no AppDelegate line): not used.
      guard registry != nil else {
        result(nil)
        return
      }
      AccountKeychain.openAfterFirstUnlock()
      ready = true
      result([
        "token": token,
        "background": UIApplication.shared.applicationState == .background,
      ])
      let waiting = queued
      queued = []
      for event in waiting { channel?.invokeMethod("event", arguments: event) }
    case "answered":
      answered(id, then: { result(nil) })
    case "ended":
      ended(id, reason: Self.reason(args["reason"] as? String))
      result(nil)
    case "contacts":
      CallerContacts.keep(args["links"] as? [String: String] ?? [:])
      result(nil)
    case "muted":
      setMuted(id, args["on"] as? Bool ?? false)
      result(nil)
    default:
      result(FlutterMethodNotImplemented)
    }
  }

  /// The call accepted in the app (on its own screen, or by "answer"): the
  /// call screen told if it does not know, and `then` once the sound is on.
  private func answered(_ id: String, then: @escaping () -> Void) {
    guard let call = calls.first(where: { $0.id == id }) else {
      then()
      return
    }
    if call.answered && soundOn {
      then()
      return
    }
    var done = false
    let once = {
      if done { return }
      done = true
      then()
    }
    waitingForSound.append(once)
    DispatchQueue.main.asyncAfter(deadline: .now() + Self.soundWait, execute: once)
    if call.answered { return }
    call.answeredInApp = true
    controller.request(CXTransaction(action: CXAnswerCallAction(call: call.uuid))) { error in
      guard let error = error else { return }
      NSLog("truly_ios_calls: answer: %@", error.localizedDescription)
      DispatchQueue.main.async(execute: once)
    }
  }

  private func setMuted(_ id: String, _ on: Bool) {
    guard let call = calls.first(where: { $0.id == id }), call.answered, call.muted != on else {
      return
    }
    call.muted = on
    let action = CXSetMutedCallAction(call: call.uuid, muted: on)
    controller.request(CXTransaction(action: action)) { error in
      if let error = error {
        NSLog("truly_ios_calls: mute: %@", error.localizedDescription)
      }
    }
  }

  private func ended(_ id: String, reason: CXCallEndedReason) {
    guard let call = take(where: { $0.id == id }) else { return }
    provider?.reportCall(with: call.uuid, endedAt: nil, reason: reason)
  }

  private static func reason(_ word: String?) -> CXCallEndedReason {
    switch word {
    case "failed": return .failed
    case "missed": return .unanswered
    case "elsewhere": return .answeredElsewhere
    case "declined": return .declinedElsewhere
    default: return .remoteEnded
    }
  }

  // ------------------------------------------------------------ helpers

  private func take(where which: (Call) -> Bool) -> Call? {
    guard let at = calls.firstIndex(where: which) else { return nil }
    let call = calls.remove(at: at)
    call.timer?.invalidate()
    return call
  }

  private func tell(_ event: [String: Any]) {
    if ready {
      channel?.invokeMethod("event", arguments: event)
    } else {
      queued.append(event)
    }
  }

  private func after(_ seconds: TimeInterval, _ call: Call, _ work: @escaping () -> Void) {
    call.timer?.invalidate()
    call.timer = Timer.scheduledTimer(withTimeInterval: seconds, repeats: false) { _ in work() }
  }

  /// Starts the Flutter app, unless what it signs in with cannot be read
  /// yet: then when the phone is unlocked. The call rings meanwhile.
  private func wake() {
    if AccountKeychain.readable {
      startApp?()
      return
    }
    if waitingForUnlock { return }
    waitingForUnlock = true
    var seen: NSObjectProtocol?
    seen = NotificationCenter.default.addObserver(
      forName: UIApplication.protectedDataDidBecomeAvailableNotification, object: nil,
      queue: .main
    ) { [weak self] _ in
      if let seen = seen { NotificationCenter.default.removeObserver(seen) }
      guard let self = self else { return }
      self.waitingForUnlock = false
      // Over by now: nothing to start for.
      if !self.calls.isEmpty { self.startApp?() }
    }
  }

  /// Time to work, for an app iOS would put back to sleep: to connect a call
  /// until its sound is on, and to tell the caller as one ends.
  private func stayAwake(_ seconds: TimeInterval = 12) {
    var task = UIBackgroundTaskIdentifier.invalid
    let finish = {
      if task == .invalid { return }
      UIApplication.shared.endBackgroundTask(task)
      task = .invalid
    }
    task = UIApplication.shared.beginBackgroundTask(expirationHandler: finish)
    DispatchQueue.main.asyncAfter(deadline: .now() + seconds, execute: finish)
  }

  /// WebRTC's audio session told what CallKit did with the sound, so that it
  /// starts again after another call. Looked up by name: this package does
  /// not depend on WebRTC.
  private func tellWebRtc(_ selector: String, _ session: AVAudioSession) {
    guard let type = NSClassFromString("RTCAudioSession") as? NSObject.Type else { return }
    let shared = NSSelectorFromString("sharedInstance")
    let told = NSSelectorFromString(selector)
    guard type.responds(to: shared),
      let its = type.perform(shared)?.takeUnretainedValue() as? NSObject,
      its.responds(to: told)
    else { return }
    _ = its.perform(told, with: session)
  }
}

// MARK: - The push

extension TrulyIosCalls: PKPushRegistryDelegate {
  public func pushRegistry(
    _ registry: PKPushRegistry, didUpdate credentials: PKPushCredentials, for type: PKPushType
  ) {
    token = credentials.token.map { String(format: "%02x", $0) }.joined()
    tell(["event": "token", "token": token])
  }

  public func pushRegistry(
    _ registry: PKPushRegistry, didInvalidatePushTokenFor type: PKPushType
  ) {
    token = ""
    tell(["event": "token", "token": ""])
  }

  public func pushRegistry(
    _ registry: PKPushRegistry, didReceiveIncomingPushWith payload: PKPushPayload,
    for type: PKPushType, completion: @escaping () -> Void
  ) {
    let data = payload.dictionaryPayload
    func text(_ key: String) -> String {
      if let value = data[key] as? String { return value }
      if let value = data[key] as? NSNumber { return value.stringValue }
      return ""
    }
    // Every push must ring something, even one that makes no sense: that
    // one is ended again at once.
    let id = text("callId")
    let from = Int(text("caller")) ?? 0
    let video = text("video") == "true"
    let sound = !id.isEmpty && from > 0
    let known = calls.first { $0.id == id }
    let call = known ?? Call(id: id, from: from)
    if known == nil { calls.append(call) }

    let name = text("name").trimmingCharacters(in: .whitespacesAndNewlines)
    let shown = CXCallUpdate()
    // The handle of their contact here shows its photo; the name stays ours.
    shown.remoteHandle =
      CallerContacts.handle(of: from)
      ?? CXHandle(type: .generic, value: name.isEmpty ? "Truly One" : name)
    shown.localizedCallerName = name.isEmpty ? "Truly One" : name
    shown.hasVideo = video
    shown.supportsHolding = false
    shown.supportsGrouping = false
    shown.supportsUngrouping = false
    shown.supportsDTMF = false

    provider?.reportNewIncomingCall(with: call.uuid, update: shown) { [weak self] error in
      DispatchQueue.main.async {
        defer { completion() }
        guard let self = self, known == nil else { return }
        if !sound {
          _ = self.take { $0 === call }
          self.provider?.reportCall(with: call.uuid, endedAt: nil, reason: .failed)
          return
        }
        if let error = error {
          // Do Not Disturb, a blocked caller, or a call already on: iOS did
          // not ring it. The app, if it is open, does as it always has.
          NSLog("truly_ios_calls: not rung: %@", error.localizedDescription)
          _ = self.take { $0 === call }
          self.tell(["event": "end", "callId": id, "from": from, "rung": false])
          return
        }
        // Already answered or ended in the moment it took.
        guard self.calls.contains(where: { $0 === call }), !call.answered else { return }
        self.after(Self.ringFor, call) { [weak self] in
          self?.ended(id, reason: .unanswered)
        }
      }
    }

    guard sound, known == nil else { return }
    AccountKeychain.openAfterFirstUnlock()
    stayAwake(28)
    tell([
      "event": "incoming",
      "callId": id,
      "from": from,
      "name": name,
      "video": video,
      "userId": Int(text("userId")) ?? 0,
    ])
    wake()
  }
}

// MARK: - The call screen

extension TrulyIosCalls: CXProviderDelegate {
  public func providerDidReset(_ provider: CXProvider) {
    let all = calls
    calls = []
    for call in all {
      call.timer?.invalidate()
      tell(["event": "end", "callId": call.id, "from": call.from, "rung": true])
    }
  }

  public func provider(_ provider: CXProvider, perform action: CXAnswerCallAction) {
    guard let call = calls.first(where: { $0.uuid == action.callUUID }) else {
      action.fail()
      return
    }
    call.answered = true
    call.timer?.invalidate()
    // Until its sound is on, which keeps the app going by itself.
    stayAwake(28)
    // As a call's, before iOS turns it on (didActivate).
    try? AVAudioSession.sharedInstance().setCategory(
      .playAndRecord, mode: .voiceChat,
      options: [.allowBluetooth, .allowBluetoothA2DP, .allowAirPlay])
    action.fulfill()
    if !call.answeredInApp {
      tell(["event": "answer", "callId": call.id, "from": call.from])
    }
    if !ready {
      let id = call.id
      after(Self.startWait, call) { [weak self] in
        guard let self = self, !self.ready else { return }
        self.ended(id, reason: .failed)
        // Said once the app is opened.
        self.tell(["event": "failed", "callId": id, "from": call.from])
      }
    }
  }

  /// Decline while it rings, or End.
  public func provider(_ provider: CXProvider, perform action: CXEndCallAction) {
    if let call = take(where: { $0.uuid == action.callUUID }) {
      stayAwake()
      tell(["event": "end", "callId": call.id, "from": call.from, "rung": true])
    }
    action.fulfill()
  }

  public func provider(_ provider: CXProvider, perform action: CXSetMutedCallAction) {
    if let call = calls.first(where: { $0.uuid == action.callUUID }),
      call.muted != action.isMuted
    {
      call.muted = action.isMuted
      tell(["event": "mute", "callId": call.id, "from": call.from, "on": action.isMuted])
    }
    action.fulfill()
  }

  public func provider(_ provider: CXProvider, didActivate audioSession: AVAudioSession) {
    soundOn = true
    tellWebRtc("audioSessionDidActivate:", audioSession)
    let waiting = waitingForSound
    waitingForSound = []
    for go in waiting { go() }
  }

  public func provider(_ provider: CXProvider, didDeactivate audioSession: AVAudioSession) {
    soundOn = false
    tellWebRtc("audioSessionDidDeactivate:", audioSession)
  }
}
