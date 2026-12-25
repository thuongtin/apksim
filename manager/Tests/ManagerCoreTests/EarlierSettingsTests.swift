import Foundation
import Testing
@testable import ManagerCore

struct EarlierSettingsTests {
    /// Domains in a folder of their own: macOS writes a domain's file back to ~/Library/Preferences some seconds after it was
    /// removed, so one there would stay behind on the Mac of whoever runs this.
    private func inFolder(_ test: (_ old: String, _ new: String, _ settings: UserDefaults) -> Void) throws {
        let folder = FileManager.default.temporaryDirectory.appending(path: "apksim.test.\(UUID())")
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let old = folder.appending(path: "old").path, new = folder.appending(path: "new").path
        let settings = try #require(UserDefaults(suiteName: new))
        test(old, new, settings)
        [old, new].forEach(settings.removePersistentDomain)
        try FileManager.default.removeItem(at: folder)
    }

    @Test func bringsWhatIsMissingOnceAndLeavesTheOldAlone() throws {
        try inFolder { old, new, settings in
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
    }

    @Test func nothingToBring() throws {
        try inFolder { old, new, settings in
            EarlierSettings.bring(from: old, to: settings, named: new)
            #expect(settings.persistentDomain(forName: new)?.count == 1)
        }
    }
}
