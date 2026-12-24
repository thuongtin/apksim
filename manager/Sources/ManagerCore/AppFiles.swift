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
        let (sets, apks) = await Task.detached { [sets, apks] in (Self.distinct(sets), Self.distinct(apks)) }.value
        guard apks.count > 1 else { return sets + apks }
        var packages: [String] = [], parts: [String: [String]] = [:]
        let read = Dictionary(try await inspect(apks).map { ($0.apk, $0) }) { $1 }
        for apk in apks {
            // One that cannot be read is one by itself, and the form says why.
            let package = read[apk].flatMap { $0.error == nil ? $0.package : nil } ?? apk
            if parts[package] == nil { packages.append(package) }
            parts[package, default: []].append(apk)
        }
        var all = sets
        for package in packages {
            let list = parts[package]!
            guard list.count > 1 else { all += list; continue }
            let folder = try Self.folder(of: list, named: package, in: root)
            if try await inspect([folder]).contains(where: { $0.error != nil }), try await areWhole(list, inspect) {
                all += list
            } else {
                all.append(folder)
            }
        }
        return all
    }

    /// These without the copies among them, "app (1).apk" say: apksim refuses a set that has a part twice.
    private static func distinct(_ paths: [String]) -> [String] {
        let files = FileManager.default
        var sizes: [Int: [String]] = [:]
        return paths.filter { path in
            guard let about = try? files.attributesOfItem(atPath: path), about[.type] as? FileAttributeType == .typeRegular,
                  let size = about[.size] as? Int else { return true }
            if sizes[size, default: []].contains(where: { files.contentsEqual(atPath: $0, andPath: path) }) { return false }
            sizes[size, default: []].append(path)
            return true
        }
    }

    /// Whether each of them is an app without the others. A part by itself is read as an APK like any other, and only in a
    /// folder of its own does apksim say that its base is missing.
    @MainActor private func areWhole(_ apks: [String], _ inspect: ([String]) async throws -> [AppFile]) async throws -> Bool {
        let root = FileManager.default.temporaryDirectory.appending(path: "apksim-parts-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: root) }
        let alone = try apks.enumerated().map { try Self.link([$1], root.appending(path: "\($0)")) }
        let answers = try await inspect(alone)
        return answers.count == alone.count && answers.allSatisfy { $0.error == nil }
    }

    /// The folder that has these APKs and no others: their own when it is that, or one of links to them, the same one each
    /// time.
    static func folder(of apks: [String], named name: String, in root: URL) throws -> String {
        let parents = Set(apks.map { URL(filePath: $0).deletingLastPathComponent().path })
        if parents.count == 1, let parent = parents.first {
            let there = try FileManager.default.contentsOfDirectory(atPath: parent).filter { $0.lowercased().hasSuffix(".apk") }
            if Set(there.map { parent + "/" + $0 }) == Set(apks) { return parent }
        }
        let digest = SHA256.hash(data: Data(apks.sorted().joined(separator: "\n").utf8)).prefix(6).map { String(format: "%02x", $0) }.joined()
        return try link(apks.sorted(), root.appending(path: digest).appending(path: name))
    }

    private static func link(_ apks: [String], _ folder: URL) throws -> String {
        let files = FileManager.default
        try files.createDirectory(at: folder, withIntermediateDirectories: true)
        var names: Set<String> = []
        for (n, apk) in apks.enumerated() {
            var name = URL(filePath: apk).lastPathComponent
            if !names.insert(name.lowercased()).inserted { name = "\(n) \(name)" }
            let link = folder.appending(path: name).path
            if (try? files.destinationOfSymbolicLink(atPath: link)) == apk { continue }
            try? files.removeItem(atPath: link)
            try files.createSymbolicLink(atPath: link, withDestinationPath: apk)
        }
        return folder.path
    }
}
