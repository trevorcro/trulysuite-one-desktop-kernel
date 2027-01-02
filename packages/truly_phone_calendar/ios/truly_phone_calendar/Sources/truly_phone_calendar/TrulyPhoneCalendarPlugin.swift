// The phone's own calendar, read only (the user asked, 2026-12-25). Nothing
// read here leaves the phone. trulysuite/phone_calendar, as Android's
// TrulyPhoneCalendarPlugin.kt:
//   access             -> "granted", "undetermined" or "denied"
//   ask                -> the system's question, only while undetermined
//   read {from, to}    -> each showing of each event; none while not allowed
//   open {start}       -> the Calendar app on that day (iOS opens no single
//                         event from outside)
import EventKit
import Flutter
import UIKit

public class TrulyPhoneCalendarPlugin: NSObject, FlutterPlugin {
    private let store = EKEventStore()
    private let reader = DispatchQueue(label: "trulysuite.phone_calendar")

    public static func register(with registrar: FlutterPluginRegistrar) {
        let channel = FlutterMethodChannel(
            name: "trulysuite/phone_calendar",
            binaryMessenger: registrar.messenger())
        registrar.addMethodCallDelegate(TrulyPhoneCalendarPlugin(), channel: channel)
    }

    public func handle(_ call: FlutterMethodCall, result: @escaping FlutterResult) {
        let args = call.arguments as? [String: Any] ?? [:]
        switch call.method {
        case "access":
            result(access())
        case "ask":
            ask { ok in DispatchQueue.main.async { result(ok) } }
        case "read":
            guard access() == "granted", let from = date(args["from"]), let to = date(args["to"]) else {
                return result([])
            }
            reader.async {
                let list = self.read(from, to)
                DispatchQueue.main.async { result(list) }
            }
        case "open":
            guard let start = date(args["start"]),
                  let url = URL(string: "calshow:\(Int(start.timeIntervalSinceReferenceDate))")
            else { return result(false) }
            UIApplication.shared.open(url, options: [:]) { ok in result(ok) }
        default:
            result(FlutterMethodNotImplemented)
        }
    }

    private func date(_ ms: Any?) -> Date? {
        guard let n = ms as? NSNumber else { return nil }
        return Date(timeIntervalSince1970: n.doubleValue / 1000)
    }

    private func access() -> String {
        let status = EKEventStore.authorizationStatus(for: .event)
        // iOS 17's "Add Events Only" reads nothing: refused.
        if #available(iOS 17.0, *) {
            if status == .fullAccess { return "granted" }
        } else if status == .authorized {
            return "granted"
        }
        return status == .notDetermined ? "undetermined" : "denied"
    }

    private func ask(_ done: @escaping (Bool) -> Void) {
        guard access() == "undetermined", hasUsageWords() else {
            return done(access() == "granted")
        }
        if #available(iOS 17.0, *) {
            store.requestFullAccessToEvents { ok, _ in done(ok) }
        } else {
            store.requestAccess(to: .event) { ok, _ in done(ok) }
        }
    }

    /// Asking without the app's Info.plist reason crashes the app.
    private func hasUsageWords() -> Bool {
        let key: String
        if #available(iOS 17.0, *) {
            key = "NSCalendarsFullAccessUsageDescription"
        } else {
            key = "NSCalendarsUsageDescription"
        }
        let words = Bundle.main.object(forInfoDictionaryKey: key) as? String
        return !(words ?? "").isEmpty
    }

    private func read(_ from: Date, _ to: Date) -> [[String: Any]] {
        let found = store.events(
            matching: store.predicateForEvents(withStart: from, end: to, calendars: nil))
        return found.filter { e in
            if e.status == .canceled { return false }
            let me = e.attendees?.first { $0.isCurrentUser }
            return me?.participantStatus != .declined
        }.map { e in
            [
                "id": e.eventIdentifier ?? e.calendarItemIdentifier,
                "title": e.title ?? "",
                "start": Int64(e.startDate.timeIntervalSince1970 * 1000),
                "end": Int64(e.endDate.timeIntervalSince1970 * 1000),
                "allDay": e.isAllDay,
                "utcDays": false,
                "place": e.location ?? "",
                "calendar": e.calendar?.title ?? "",
            ]
        }
    }
}
