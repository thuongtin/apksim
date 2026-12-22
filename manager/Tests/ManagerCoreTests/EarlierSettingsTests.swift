import Foundation
import Testing
@testable import ManagerCore

struct EarlierSettingsTests {
    @Test func bringsWhatIsMissingOnceAndLeavesTheOldAlone() {
        let old = "apksim.test.\(UUID())", new = "apksim.test.\(UUID())"
        let settings = UserDefaults(suiteName: new)!
        defer { [old, new].forEach(settings.removePersistentDomain) }
        let saved: [String: Any] = ["viewMode": "grid", "launcher": "/a/apksim", "categories": Data([1, 2]), "AppleLanguages": ["vi"]]
        settings.setPersistentDomain(saved, forName: old)
        settings.set("table", forKey: "viewMode")

        EarlierSettings.bring(from: old, to: settings, named: new)
        #expect(settings.string(forKey: "viewMode") == "table")
        #expect(settings.string(forKey: "launcher") == "/a/apksim")
        #expect(settings.data(forKey: "categories") == Data([1, 2]))
        #expect(settings.persistentDomain(forName: new)?["AppleLanguages"] as? [String] == ["vi"])
        #expect(settings.persistentDomain(forName: old)! as NSDictionary == saved as NSDictionary)

        settings.removeObject(forKey: "launcher")
        EarlierSettings.bring(from: old, to: settings, named: new)
        #expect(settings.object(forKey: "launcher") == nil)
    }

    @Test func nothingToBring() {
        let new = "apksim.test.\(UUID())"
        let settings = UserDefaults(suiteName: new)!
        defer { settings.removePersistentDomain(forName: new) }
        EarlierSettings.bring(from: "apksim.test.\(UUID())", to: settings, named: new)
        #expect(settings.persistentDomain(forName: new)?.count == 1)
    }
}
