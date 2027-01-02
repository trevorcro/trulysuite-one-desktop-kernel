// The Share Extension's only screen. It shows nothing of its own: what was
// shared goes straight to Truly One (receive_sharing_intent hands it over
// through the app group and opens the app), where TrulyShareIn picks it up.
import receive_sharing_intent

class ShareViewController: RSIShareViewController {
    override func shouldAutoRedirect() -> Bool {
        return true
    }
}
