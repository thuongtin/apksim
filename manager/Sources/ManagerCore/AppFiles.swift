import CryptoKit
import Foundation

/// The files somebody dropped or picked, by what they can be.
public struct AppFiles: Hashable, Sendable {
    /// Each is one app: an archive of splits, or a folder of APKs.
    public private(set) var sets: [String] = []
    /// Each is an app, or a part of one.
    public private(set) var apks: [String] = []
    /// What apksim runs none of, by name.
    public private(set) var refused: [String] = []

    /// The kinds `apksim FILE` runs; a folder of APKs is one too.
    public static let extensions = ["apk", "xapk", "apks", "apkm"]
    public static let kinds = "APK, XAPK, APKS, APKM hoặc thư mục"

    /// Whether these typed words can be the path of an app, and not only words to look for one with.
    public static func canBePath(_ typed: String) -> Bool {
        typed.contains("/") || extensions.contains(URL(filePath: typed).pathExtension.lowercased())
    }

    /// Why some of what was given is not taken as an app, or "" when all of it is. Pictures and videos are not called
    /// "not apps": they are for one instance, dropped on it by themselves.
    public var leftOut: String {
        let media = refused.filter { Self.media.contains(URL(filePath: $0).pathExtension.lowercased()) }
        let other = refused.filter { !media.contains($0) }
        return [media.isEmpty ? "" : "Chưa chép ảnh, video: \(media.joined(separator: ", ")). Thả riêng lên một app để chép.",
                other.isEmpty ? "" : "Không có, hoặc không phải file app: \(other.joined(separator: ", "))"]
            .filter { !$0.isEmpty }.joined(separator: " ")
    }

    /// What `apksim instance push` takes (scripts/media_push.py).
    static let media: Set<String> = ["mp4", "mov", "m4v", "webm", "mkv", "3gp", "jpg", "jpeg", "png", "webp", "heic", "heif", "gif"]

    public init(_ files: [URL]) {
        for file in files {
            var folder: ObjCBool = false
            let path = file.path, kind = file.pathExtension.lowercased()
            if !file.isFileURL || !FileManager.default.fileExists(atPath: path, isDirectory: &folder) {
                refused.append(file.lastPathComponent)
            } else if folder.boolValue || Self.extensions.contains(kind) && kind != "apk" {
                if !sets.contains(path) { sets.append(path) }
            } else if kind == "apk" {
                if !apks.contains(path) { apks.append(path) }
            } else {
                refused.append(file.lastPathComponent)
            }
        }
    }

    public var count: Int { sets.count + apks.count }

    /// How many apps they are, as far as their names say; nil when only reading the APKs can tell which belong together.
    public var apps: Int? { apks.count < 2 ? count : nil }

    /// What to make instances of: one path for each app. APKs of one package are one app in parts, which apksim takes as a
    /// folder. `inspect` reads files as apksim does and has the last word: when it finds a whole app in each of them, two
    /// builds of one app say, they stay apart. A copy of a file that is there too counts once. `root` keeps the folders made
    /// here.
    @MainActor public func targets(in root: URL, _ inspect: ([String]) async throws -> [AppFile]) async throws -> [String] {
        guard count > 1 else { return sets + apks }
        let (first, sets) = await Task.detached { [sets, apks] in
            let same = Self.firsts(sets)
            return (Self.firsts(apks), sets.filter { same[$0] == $0 })
        }.value
        let own = apks.filter { first[$0] == $0 }
        guard own.count > 1 else { return sets + own }
        var packages: [String] = [], parts: [String: [String]] = [:]
        let read = Dictionary(try await inspect(own).map { ($0.apk, $0) }) { $1 }
        for apk in apks {
            // One that cannot be read is one by itself, and the form says why.
            let package = read[first[apk]!].flatMap { $0.error == nil ? $0.package : nil } ?? first[apk]!
            if parts[package] == nil { packages.append(package) }
            parts[package, default: []].append(apk)
        }
        var all = sets
        for package in packages {
            for build in try await Self.builds(parts[package]!, first, inspect) {
                all.append(try build.count == 1 ? build[0] : Self.folder(of: build, named: package, in: root))
            }
        }
        return all
    }

    /// These APKs of one package as the apps they are: one in parts, or else several builds of it, each whole in its APK or
    /// in those of its folder. When apksim takes them in no way they stay together, and the form says what is wrong.
    /// `first`: as `firsts` answers. Copies count once in one app, but two builds in folders of their own may share a part.
    @MainActor private static func builds(_ apks: [String], _ first: [String: String],
                                          _ inspect: ([String]) async throws -> [AppFile]) async throws -> [[String]] {
        func once(_ apks: [String]) -> [String] {
            var seen: Set<String> = []
            return apks.filter { seen.insert(first[$0]!).inserted }
        }
        let own = once(apks)
        guard own.count > 1 else { return [own] }
        let there = Dictionary(grouping: apks) { URL(filePath: $0).deletingLastPathComponent().path }
        let ways = [[own], own.map { [$0] }, there.values.map(once).sorted { $0[0] < $1[0] }]
        for way in ways where try await areWhole(way, inspect) { return way }
        return [own]
    }

    /// Each file with the first of them that is the same byte for byte: itself, or what it is a copy of, as "app (1).apk"
    /// is, or a link to it. apksim refuses a set that has a part twice.
    private static func firsts(_ paths: [String]) -> [String: String] {
        let files = FileManager.default
        // By where they are, as a link is neither of its file's size nor equal to it.
        var sizes: [Int: [String]] = [:], first: [String: String] = [:], there: [String: String] = [:]
        for path in paths {
            let place = URL(filePath: path).resolvingSymlinksInPath().path
            first[path] = there[place].map { first[$0]! } ?? path
            guard there[place] == nil else { continue }
            there[place] = path
            guard let about = try? files.attributesOfItem(atPath: place), about[.type] as? FileAttributeType == .typeRegular,
                  let size = about[.size] as? Int else { continue }
            if let same = sizes[size, default: []].first(where: { files.contentsEqual(atPath: $0, andPath: place) }) {
                first[path] = there[same]
            } else {
                sizes[size, default: []].append(place)
            }
        }
        return first
    }

    /// Whether two files are the same byte for byte, or two folders have the same APKs. Slow: it reads all of both.
    public static func same(_ one: String, _ other: String) -> Bool {
        let files = FileManager.default
        func apks(_ folder: String) -> [String]? {
            var isFolder: ObjCBool = false
            guard files.fileExists(atPath: folder, isDirectory: &isFolder), isFolder.boolValue else { return nil }
            return ((try? files.contentsOfDirectory(atPath: folder)) ?? []).filter { $0.lowercased().hasSuffix(".apk") }.sorted()
        }
        // `contentsEqual` compares links by where they lead.
        func equal(_ one: String, _ other: String) -> Bool {
            files.contentsEqual(atPath: URL(filePath: one).resolvingSymlinksInPath().path,
                                andPath: URL(filePath: other).resolvingSymlinksInPath().path)
        }
        guard let parts = apks(one) else { return apks(other) == nil && equal(one, other) }
        return parts == apks(other) && parts.allSatisfy { equal("\(one)/\($0)", "\(other)/\($0)") }
    }

    /// Whether each of them is an app without the others. A part by itself is read as an APK like any other, and only in a
    /// folder of its own does apksim say that its base is missing.
    @MainActor private static func areWhole(_ builds: [[String]], _ inspect: ([String]) async throws -> [AppFile]) async throws -> Bool {
        let root = FileManager.default.temporaryDirectory.appending(path: "apksim-parts-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: root) }
        let alone = try builds.enumerated().map { try link($1, root.appending(path: "\($0)")) }
        let answers = try await inspect(alone)
        return answers.count == alone.count && answers.allSatisfy { $0.error == nil }
    }

    /// A folder of links that has these APKs and no others, the same one each time. Never the one they are in: what is put
    /// there later would be taken for a part of the app.
    static func folder(of apks: [String], named name: String, in root: URL) throws -> String {
        let digest = SHA256.hash(data: Data(apks.sorted().joined(separator: "\n").utf8)).prefix(6).map { String(format: "%02x", $0) }.joined()
        return try link(apks.sorted(), root.appending(path: digest).appending(path: name))
    }

    private static func link(_ apks: [String], _ folder: URL) throws -> String {
        let files = FileManager.default
        try files.createDirectory(at: folder, withIntermediateDirectories: true)
        var names: Set<String> = []
        for apk in apks {
            let own = URL(filePath: apk).lastPathComponent
            var name = own, n = 0
            while !names.insert(name.lowercased()).inserted {
                n += 1
                name = "\(n) \(own)"
            }
            let link = folder.appending(path: name).path
            if (try? files.destinationOfSymbolicLink(atPath: link)) == apk { continue }
            try? files.removeItem(atPath: link)
            try files.createSymbolicLink(atPath: link, withDestinationPath: apk)
        }
        return folder.path
    }
}
