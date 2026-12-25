import Foundation
@testable import ManagerCore
import Testing

@Suite struct KeptAPKTests {
    private func kept(_ id: String, _ package: String, _ label: String?, _ version: String?, _ code: Int? = nil, error: String? = nil) -> KeptAPK {
        KeptAPK(id: id, apk: "/kept/\(id).apk", file: "\(id).apk", bytes: 5_000_000, package: package, label: label, version: version,
                versionCode: code, icon: "/kept/\(id).png", error: error)
    }

    private func choices(_ library: [KeptAPK], _ apps: [AppInfo] = [], copies: [String: String] = [:]) -> [Choice] {
        KeptAPK.choices(library, apps, apps.map { Choice(id: $0.id, title: $0.name) }, copies: copies) { "\($0.megabytes) MB" }
    }

    @Test func readsWhatApksimAnswers() throws {
        let answer = try JSONDecoder().decode(KeptAPKs.self, from: Data("""
            {"apks": [{"id": "aa", "apk": "/l/aa/quay.apk", "file": "quay.apk", "used": 100, "instances": ["i1"], "package": "dev.example.quay",
                       "label": "Quay", "version": "1.2", "versionCode": 12, "bytes": 2500000, "files": 1, "icon": null, "error": null},
                      {"id": "bb", "apk": null, "file": null, "used": 90, "instances": [], "bytes": 7,
                       "error": "files were taken out of it or put into it"}],
             "bytes": 2500007, "unknown": []}
            """.utf8)).apks
        #expect(answer.map(\.isWhole) == [true, false])
        #expect(answer[0].title == "Quay 1.2" && answer[0].megabytes == 2.5)
        #expect(answer[0].described?.package == "dev.example.quay" && answer[1].described == nil)
        #expect(answer[1].problem == "Bản lưu bị thiếu hoặc thừa file, hãy xóa rồi thêm lại" && answer[1].name == "bb")
    }

    /// Each build once, in the library's order, and the rest of the apps after them.
    @Test func offersEveryWholeBuildAndTheOtherApps() {
        let apps = [AppInfo(id: "dev.quay", name: "Quay", apk: "/kept/new.apk"), AppInfo(id: "/files/b.apk", name: "b", apk: "/files/b.apk"),
                    AppInfo(id: "/files/c.apk", name: "c", apk: "/files/c.apk")]
        let library = [kept("old", "dev.quay", "Quay", "1.0"), kept("bad", "dev.bad", nil, nil, error: "x"), kept("new", "dev.quay", "Quay", "2.0"),
                       kept("b", "dev.b", "Bee", nil)]
        let offered = choices(library, apps, copies: ["/files/b.apk": "/kept/b.apk"])
        #expect(offered.map(\.id) == ["/kept/old.apk", "dev.quay", "/files/b.apk", "/files/c.apk"])
        #expect(offered.map(\.title) == ["Quay 1.0", "Quay 2.0", "Bee", "c"])
        #expect(offered[0].detail == "5.0 MB" && offered[0].symbol == "/kept/old.png")
        #expect(choices([], apps).map(\.id) == apps.map(\.id))
    }

    @Test func tellsBuildsOfOneVersionApart() {
        #expect(choices([kept("a", "dev.quay", "Quay", "1", 10), kept("b", "dev.quay", "Quay", "1", 11), kept("c", "dev.quay", "Quay", "2", 11)]).map(\.title)
            == ["Quay 1 (10)", "Quay 1 (11)", "Quay 2"])
        #expect(choices([kept("a", "dev.quay", "Quay", "1", 10), kept("b", "dev.other", "Quay", "1", 10)]).map(\.title)
            == ["Quay 1 (dev.quay)", "Quay 1 (dev.other)"])
        #expect(choices([kept("a", "dev.quay", "Quay", "1", 10), kept("b", "dev.quay", "Quay", "1", 10)]).map(\.title)
            == ["Quay 1 (a.apk)", "Quay 1 (b.apk)"])
    }

    @Test func isFoundByEveryWordTyped() {
        let one = kept("a", "dev.example.quay", "Giao Cơm", "1.2")
        #expect(one.matches("") && one.matches("com 1.2") && one.matches("example giao") && one.matches("may 3", ["Máy 3"]))
        #expect(!one.matches("giao 2.0"))
        let other = kept("b", "com.example.quay", "Quay", "1.2")
        #expect(!other.matches("com") && other.matches("exam") && other.matches("com.exam"))
    }
}
