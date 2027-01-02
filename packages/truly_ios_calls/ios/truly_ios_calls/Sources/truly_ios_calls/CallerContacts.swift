import CallKit
import Contacts
import Foundation

/// The caller's picture on Apple's call screen (the user, 2026-12-27).
///
/// iOS takes no picture from an app. It shows the photo of the iPhone's own
/// contact whose phone number, or email address, is the call's handle. So a
/// friend linked to a contact (truly_profile's MemberContacts, chosen by the
/// user, never guessed) rings with that contact's number.
///
/// The numbers are looked up while the app runs and kept, as a call must be
/// shown at once, and the contacts may not be readable then. They stay on
/// this iPhone: the handle goes to iOS's call screen only. Contacts are never
/// asked for here: without the permission there is no picture.
enum CallerContacts {
  private static let key = "truly_ios_calls.caller_handles"
  private static let queue = DispatchQueue(label: "truly_ios_calls.contacts", qos: .utility)

  /// `links`: a friend's user id to the id of their contact, all there are.
  static func keep(_ links: [String: String]) {
    queue.async {
      let defaults = UserDefaults.standard
      let status = CNContactStore.authorizationStatus(for: .contacts)
      if links.isEmpty || status == .notDetermined || status == .denied || status == .restricted {
        defaults.removeObject(forKey: key)
        return
      }
      let before = defaults.dictionary(forKey: key) as? [String: [String]] ?? [:]
      let store = CNContactStore()
      let wanted =
        [CNContactPhoneNumbersKey, CNContactEmailAddressesKey] as [CNKeyDescriptor]
      var kept: [String: [String]] = [:]
      for (user, id) in links {
        do {
          let contact = try store.unifiedContact(withIdentifier: id, keysToFetch: wanted)
          // Their own phone before a number a household may share.
          let own = contact.phoneNumbers.first {
            $0.label == CNLabelPhoneNumberMobile || $0.label == CNLabelPhoneNumberiPhone
          }
          if let phone = own ?? contact.phoneNumbers.first {
            kept[user] = ["phone", phone.value.stringValue]
          } else if let email = contact.emailAddresses.first {
            kept[user] = ["email", email.value as String]
          }
        } catch let error as NSError {
          // Deleted: no picture. Not readable just now: as it was.
          let gone =
            error.domain == CNErrorDomain
            && error.code == CNError.Code.recordDoesNotExist.rawValue
          if !gone { kept[user] = before[user] }
        }
      }
      defaults.set(kept, forKey: key)
    }
  }

  /// What `user`'s call is shown as coming from; nil when they are not
  /// linked to a contact with a number or an address.
  static func handle(of user: Int) -> CXHandle? {
    let all = UserDefaults.standard.dictionary(forKey: key) as? [String: [String]]
    guard let kept = all?[String(user)], kept.count == 2, !kept[1].isEmpty else { return nil }
    return CXHandle(type: kept[0] == "email" ? .emailAddress : .phoneNumber, value: kept[1])
  }
}
