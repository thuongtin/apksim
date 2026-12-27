import Foundation
import Testing
@testable import ManagerCore

/// Which of the files somebody dropped are one app.
@MainActor @Suite final class AppFilesTests {
    /// With a real path, as the files' own are told by theirs.
    private let root = FileManager.default.temporaryDirectory.resolvingSymlinksInPath().appending(path: "apksim-drop-\(UUID())")
    private var made: URL { root.appending(path: "made") }

    init() throws { try FileManager.default.createDirectory(at: root, withIntermediateDirectories: false) }
    deinit { try? FileManager.default.removeItem(at: root) }

    private func file(_ path: String) throws -> URL {
        let url = root.appending(path: path)
        try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        try Data(path.utf8).write(to: url)
        return url
    }

    @Test func picturesAndVideosAreNotCalledNoApps() throws {
        let files = try AppFiles([file("a.apk"), file("trip.PNG"), file("clip.mkv"), file("e.txt")])
        #expect(files.count == 1)
        #expect(files.leftOut == "Chưa chép ảnh, video: trip.PNG, clip.mkv. Thả riêng lên một app để chép. Không có, hoặc không phải file app: e.txt")
        #expect(try AppFiles([file("b.apk")]).leftOut == "")
    }

    /// Answers as `apksim instance inspect` does: `lotus-base.apk` is the app of `lotus`, `lotus-config.vi.apk` a part of
    /// it, which only a folder without the app gives away.
    private func inspect(_ apks: [String]) async throws -> [AppFile] {
        apks.map { path in
            func package(_ name: String) -> String { String(name.prefix { $0 != "-" && $0 != "." }) }
            let name = URL(filePath: path).lastPathComponent
            guard let parts = try? FileManager.default.contentsOfDirectory(atPath: path) else {
                return name.hasPrefix("broken") ? AppFile(apk: path, error: "it is not a zip file") : AppFile(apk: path, package: package(name))
            }
            let bases = parts.filter { !$0.contains("config") }
            return bases.count == 1 ? AppFile(apk: path, package: package(bases[0]))
                : AppFile(apk: path, error: bases.isEmpty ? "no base APK in it" : "more than one base APK in it")
        }
    }

    private func targets(_ files: [URL]) async throws -> [String] {
        try await AppFiles(files).targets(in: made) { try await self.inspect($0) }
    }

    private func names(_ folder: String) throws -> [String] { try FileManager.default.contentsOfDirectory(atPath: folder).sorted() }

    @Test func aCopyIsKnownByWhatIsInIt() throws {
        let one = try file("one.apk"), copy = root.appending(path: "copy.apk"), other = try file("two.apk")
        try FileManager.default.copyItem(at: one, to: copy)
        #expect(AppFiles.same(one.path, copy.path) && !AppFiles.same(one.path, other.path))
        // A set of the manager's is a folder of links, and apksim's copy of it has the files.
        let links = root.appending(path: "links"), kept = root.appending(path: "kept")
        for folder in [links, kept] { try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: false) }
        try FileManager.default.createSymbolicLink(at: links.appending(path: "base.apk"), withDestinationURL: one)
        try FileManager.default.copyItem(at: one, to: kept.appending(path: "base.apk"))
        #expect(AppFiles.same(links.path, kept.path) && !AppFiles.same(links.path, one.path) && !AppFiles.same(one.path, links.path))
        try FileManager.default.copyItem(at: other, to: kept.appending(path: "part.apk"))
        #expect(!AppFiles.same(links.path, kept.path))
        #expect(!AppFiles.same(one.path, root.appending(path: "gone.apk").path))
    }

    @Test func filesAreSortedByWhatTheyCanBe() throws {
        let all = try ["a.apk", "b.XAPK", "c.apks", "d.apkm", "e.txt"].map(file), gone = root.appending(path: "gone.apk")
        let files = AppFiles(all + [root, gone, all[0], URL(string: "https://example.com/f.apk")!])
        #expect(files.apks == [all[0].path])
        #expect(files.sets == all[1...3].map(\.path) + [root.path])
        #expect(files.refused == ["e.txt", "gone.apk", "f.apk"])
        #expect(files.count == 5 && files.apps == 5)
        #expect(AppFiles(try [file("a.apk"), file("z.apk")]).apps == nil)
    }

    @Test func oneFileIsNotReadToTellThemApart() async throws {
        let files = try [file("a.apk"), file("b.xapk")]
        let targets = try await AppFiles(files).targets(in: made) { _ in Issue.record("asked"); return [] }
        #expect(targets == [files[1].path, files[0].path])
    }

    @Test func partsOfOneAppBecomeOneFolder() async throws {
        let files = try ["x/lotus-base.apk", "chat.apk", "y/lotus-config.vi.apk"].map(file)
        let found = try await targets(files)
        #expect(found.count == 2 && found[1] == files[1].path)
        #expect(try names(found[0]) == ["lotus-base.apk", "lotus-config.vi.apk"])
        #expect(URL(filePath: found[0]).lastPathComponent == "lotus")
        #expect(try FileManager.default.destinationOfSymbolicLink(atPath: found[0] + "/lotus-base.apk") == files[0].path)
        // The same files again are the same app: instances made of it before go on using this folder.
        #expect(try await targets(files.reversed()).contains(found[0]))
    }

    @Test func theFolderTheyAreInIsNotTheApp() async throws {
        let found = try await targets(["set/lotus-base.apk", "set/lotus-config.vi.apk"].map(file))
        #expect(found.count == 1 && found[0].hasPrefix(made.path))
        // Another app that comes to lie beside them is no part of it.
        _ = try file("set/chat.apk")
        #expect(try names(found[0]) == ["lotus-base.apk", "lotus-config.vi.apk"])
    }

    @Test func twoBuildsOfOneAppStayApart() async throws {
        let files = try ["old/lotus-1.apk", "new/lotus-2.apk"].map(file)
        #expect(try await targets(files) == files.map(\.path))
        // Each with its parts beside it.
        let split = try ["old/lotus-base.apk", "old/lotus-config.vi.apk", "new/lotus-base.apk", "new/lotus-config.vi.apk"].map(file)
        let found = try await targets(split)
        #expect(found.count == 2)
        #expect(try found.map { try FileManager.default.destinationOfSymbolicLink(atPath: $0 + "/lotus-config.vi.apk") } == [split[3].path, split[1].path])
    }

    @Test func buildsMayShareAPart() async throws {
        let files = try ["old/lotus-1.apk", "old/lotus-config.vi.apk", "new/lotus-2.apk"].map(file), shared = root.appending(path: "new/lotus-config.vi.apk")
        try FileManager.default.copyItem(at: files[1], to: shared)
        let found = try await targets(files + [shared])
        #expect(try found.map(names) == [["lotus-2.apk", "lotus-config.vi.apk"], ["lotus-1.apk", "lotus-config.vi.apk"]])
    }

    @Test func aCopyCountsOnce() async throws {
        let base = try file("x/lotus-base.apk"), part = try file("x/lotus-config.vi.apk"), set = try file("x/chat.xapk")
        func copy(_ one: URL, _ name: String) throws -> URL {
            let to = root.appending(path: "x/" + name)
            try FileManager.default.copyItem(at: one, to: to)
            return to
        }
        let copies = try [copy(base, "lotus-base (1).apk"), copy(part, "lotus-config.vi (1).apk"), copy(set, "chat (1).xapk")]
        let found = try await targets([base, part, set] + copies)
        #expect(found.count == 2 && found[0] == set.path)
        #expect(try names(found[1]) == ["lotus-base.apk", "lotus-config.vi.apk"])
        #expect(try await targets([base, copies[0]]) == [base.path])
    }

    @Test func aLinkIsACopyOfItsFile() async throws {
        let base = try file("x/lotus-base.apk"), part = try file("x/lotus-config.vi.apk"), set = try file("x/chat.xapk")
        func link(_ one: URL, _ name: String) throws -> URL {
            let to = root.appending(path: name)
            try FileManager.default.createSymbolicLink(at: to, withDestinationURL: one)
            return to
        }
        let links = try [link(part, "again.apk"), link(set, "chat.xapk"), link(root.appending(path: "x"), "folder")]
        let found = try await targets([base, part, set] + links.prefix(2))
        #expect(found.count == 2 && found[0] == set.path)
        #expect(try names(found[1]) == ["lotus-base.apk", "lotus-config.vi.apk"])
        // A copy of what a link leads to as well, and a folder with a link to it.
        let copy = root.appending(path: "copy.apk")
        try FileManager.default.copyItem(at: base, to: copy)
        #expect(try await targets([link(base, "first.apk"), copy, base]) == [root.appending(path: "first.apk").path])
        // Links to a copy, which is not the first of them, are no other app beside a part.
        let copies = try [link(copy, "copy again.apk"), link(copy, "and again.apk")]
        let whole = try await targets([base, part, copy] + copies)
        #expect(try whole.count == 1 && names(whole[0]) == ["lotus-base.apk", "lotus-config.vi.apk"])
        #expect(try await targets([links[2], root.appending(path: "x")]) == [links[2].path])
    }

    @Test func partsWithoutTheirAppAreOneAppThatCannotBeMade() async throws {
        let files = try ["x/lotus-config.vi.apk", "y/lotus-config.en.apk"].map(file)
        let found = try await targets(files)
        #expect(found.count == 1)
        #expect(try await inspect(found)[0].error?.contains("no base APK") == true)
    }

    @Test func oneThatCannotBeReadLeavesTheOthers() async throws {
        let files = try ["broken.apk", "x/lotus-base.apk", "y/lotus-config.vi.apk", "broken2.apk"].map(file)
        let found = try await targets(files)
        #expect(found.count == 3 && found[0] == files[0].path && found[2] == files[3].path)
    }

    @Test func filesOfOneNameAreAllKept() async throws {
        let files = try ["x/lotus-config.apk", "y/lotus-config.apk", "z/lotus-base.apk"].map(file)
        #expect(try names(await targets(files)[0]).count == 3)
        // Nor is one lost to the name another was given.
        let more = try ["a/lotus-config.apk", "b/lotus-config.apk", "c/1 lotus-config.apk", "d/lotus-base.apk"].map(file)
        let folder = try AppFiles.folder(of: more.map(\.path), named: "lotus", in: made)
        #expect(try Set(names(folder).map { try FileManager.default.destinationOfSymbolicLink(atPath: folder + "/" + $0) }) == Set(more.map(\.path)))
    }
}
