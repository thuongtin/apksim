import Foundation

/// The settings the app saved while it had another bundle id, which macOS keeps under that id.
public enum EarlierSettings {
    static let done = "broughtEarlierSettings"

    /// Copies what `domain` has and `settings` lacks, the first time only: what is removed here later stays removed.
    /// `domain` is left as it is, for the app that still has that id.
    public static func bring(from domain: String, to settings: UserDefaults) {
        guard !settings.bool(forKey: done) else { return }
        for (key, value) in settings.persistentDomain(forName: domain) ?? [:] where settings.object(forKey: key) == nil {
            settings.set(value, forKey: key)
        }
        settings.set(true, forKey: done)
    }
}
