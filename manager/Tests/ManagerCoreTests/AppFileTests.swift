import Foundation
import Testing
@testable import ManagerCore

@Suite struct AppFileTests {
    /// As `apksim instance inspect --json` answers: one file it read and one it could not.
    func answer() throws -> [AppFile] {
        try JSONDecoder().decode([AppFile].self, from: Data(#"""
        [{"apk": "/a/shop.xapk", "package": "dev.example.shop", "label": "Lotus\u00a0Shop",
          "icon": {"type": "image/png", "data": "iVBORw=="}, "error": null},
         {"apk": "/a/b.apks", "error": "cannot read the APK /a/b.apks: no base APK in it"},
         {"apk": "/a/c.apk", "package": "dev.example.plain", "label": "", "icon": null, "error": null}]
        """#.utf8))
    }

    @Test func anAppIsCalledWhatItsAPKSays() throws {
        let files = try answer()
        #expect(files[0].icon?.data == Data([0x89, 0x50, 0x4E, 0x47]))

        let shop = AppInfo(package: "dev.example.shop", apk: "/a/shop.xapk").described(by: files[0], icon: "icon 0")
        #expect((shop.name, shop.alias, shop.symbol) == ("Lotus Shop", "Shop", "icon 0"))
        #expect(shop.id == "dev.example.shop" && shop.problem == nil)

        let plain = AppInfo(file: "/a/c.apk").described(by: files[2], icon: nil)
        #expect((plain.name, plain.symbol) == ("c", "app"))
    }

    @Test func aFileThatCannotBeReadSaysWhyInTheForm() throws {
        let bad = AppInfo(file: "/a/b.apks").described(by: try answer()[1], icon: nil)
        #expect(bad.name == "b" && bad.symbol == "doc")
        var library = Library(), spec = BatchSpec()
        library.apps = [bad]
        library.devices = SampleData.library(count: 1).devices
        (spec.appID, spec.deviceIDs) = (bad.id, [library.devices[0].id])
        let plan = BatchPlan(spec, library)
        #expect(plan.issues.contains { $0.code == "apk" && $0.message.contains("no base APK") })
        // apksim has the last word: the file may be right again.
        #expect(plan.canCreate)
    }

    @Test func aFilterSavedWithTheOldNameStillFinds() throws {
        var library = Library()
        library.apps = [AppInfo(package: "com.example.lotus", apk: "/a/shop.xapk").described(by: try answer()[0], icon: nil)]
        let catalog = Catalog(library)
        #expect(catalog.resolve(.app, "Lotus") == ["com.example.lotus"])
        #expect(catalog.resolve(.app, "lotus shop") == ["com.example.lotus"])
    }

    @Test func oneFileOrFolderIsTakenFromADrop() throws {
        let folder = FileManager.default.temporaryDirectory.appending(path: "apksim-drop-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: false)
        defer { try? FileManager.default.removeItem(at: folder) }
        let files = ["a.apk", "b.XAPK", "c.apks", "d.apkm", "e.txt"].map { folder.appending(path: $0) }
        for file in files { try Data().write(to: file) }
        #expect(files.map { AppFile.dropped([$0]) } == files.prefix(4).map(\.path) + [nil])
        #expect(AppFile.dropped([folder]) == folder.path)
        #expect(AppFile.dropped(Array(files.prefix(2))) == nil)
        #expect(AppFile.dropped([folder.appending(path: "gone.apk")]) == nil)
        #expect(AppFile.dropped([URL(string: "https://example.com/a.apk")!]) == nil)
    }
}
