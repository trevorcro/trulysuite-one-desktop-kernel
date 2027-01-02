import Foundation
import Security
import UIKit

/// The account's own secrets in the iPhone's keychain: the sign-in and the
/// message keys truly_account keeps through flutter_secure_storage.
///
/// They were kept "readable while the phone is unlocked", so an app woken by
/// a call on a locked phone could not sign in to answer it. Kept "readable
/// once the phone was unlocked since it was switched on" instead (as the
/// sign-in our apps share already was), a call can be answered from the lock
/// screen. Only their accessibility is changed: what they hold is never read
/// out, rewritten or deleted here. truly_account asks for them without
/// naming an accessibility (accountSecureStorage), so it finds them either
/// way.
enum AccountKeychain {
  /// flutter_secure_storage's default service.
  private static let service = "flutter_secure_storage_service"
  private static let tokenKey = "account_device_token"

  /// AccountStore's and DeviceKeys' keys. Nothing else in the store (the
  /// vault's, say) is touched.
  private static let prefixes = ["account_", "truly_e2e."]

  /// The items' names as last seen with the phone unlocked: on a locked one
  /// iOS may refuse to list them, because of any other item in the store.
  private static let namesKey = "truly_ios_calls.account_items"

  /// Whether the app may start now: everything it needs can be read. If it
  /// started while they could not be, it would look signed out, or worse,
  /// take its message key for missing and make a new one. Each item is tried
  /// by itself; what is read is let go at once.
  static var readable: Bool {
    if UIApplication.shared.isProtectedDataAvailable { return true }
    let kept = UserDefaults.standard.stringArray(forKey: namesKey)
    let listed = ours()?.compactMap { $0[kSecAttrAccount as String] as? String }
    if kept == nil && listed == nil { return false }
    for name in Set((kept ?? []) + (listed ?? []) + [tokenKey]) {
      var found: CFTypeRef?
      let status = SecItemCopyMatching(
        [
          kSecClass: kSecClassGenericPassword,
          kSecAttrService: service,
          kSecAttrAccount: name,
          kSecReturnData: true,
        ] as [CFString: Any] as CFDictionary, &found)
      if status != errSecSuccess && status != errSecItemNotFound {
        NSLog("truly_ios_calls: a sign-in item cannot be read now (%d)", status)
        return false
      }
    }
    return true
  }

  /// Makes the account's items readable after the first unlock. Cheap, and
  /// done again each time, for those written since.
  static func openAfterFirstUnlock() {
    guard UIApplication.shared.isProtectedDataAvailable, let items = ours() else { return }
    for item in items {
      guard let account = item[kSecAttrAccount as String] as? String,
        let how = item[kSecAttrAccessible as String] as? String,
        how == kSecAttrAccessibleWhenUnlocked as String
      else { continue }
      let status = SecItemUpdate(
        [
          kSecClass: kSecClassGenericPassword,
          kSecAttrService: service,
          kSecAttrAccount: account,
          kSecAttrAccessible: kSecAttrAccessibleWhenUnlocked,
        ] as [CFString: Any] as CFDictionary,
        [kSecAttrAccessible: kSecAttrAccessibleAfterFirstUnlock] as CFDictionary)
      if status != errSecSuccess {
        NSLog("truly_ios_calls: a sign-in item keeps its accessibility (%d)", status)
      }
    }
    UserDefaults.standard.set(
      items.compactMap { $0[kSecAttrAccount as String] as? String }, forKey: namesKey)
  }

  /// The account's items' attributes (never their values); nil when even
  /// those cannot be read now.
  private static func ours() -> [[String: Any]]? {
    var found: CFTypeRef?
    let status = SecItemCopyMatching(
      [
        kSecClass: kSecClassGenericPassword,
        kSecAttrService: service,
        kSecMatchLimit: kSecMatchLimitAll,
        kSecReturnAttributes: true,
      ] as [CFString: Any] as CFDictionary, &found)
    if status == errSecItemNotFound { return [] }
    guard status == errSecSuccess, let all = found as? [[String: Any]] else { return nil }
    return all.filter { item in
      guard let account = item[kSecAttrAccount as String] as? String else { return false }
      return prefixes.contains { account.hasPrefix($0) }
    }
  }
}
