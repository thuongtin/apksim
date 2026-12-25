import Foundation

/// One build of an app in apksim's library (`apksim instance apks`): the copy its instances run from, which stays when they
/// are gone.
public struct KeptAPK: Decodable, Identifiable, Hashable, Sendable {
    public var id: String
    /// What instances are made of: the copy, a file or a folder of parts. None when it is damaged beyond that.
    public var apk: String?
    /// What it was called where it came from.
    public var file: String?
    /// When an instance last opened it, or it was put here.
    public var used: Double
    /// The instances that had it when apksim was asked.
    public var instances: [String]
    public var bytes: Double
    public var package, label, version: String?
    public var versionCode: Int?
    /// How many APKs it has.
    public var files: Int?
    /// The path of its picture.
    public var icon: String?
    /// Why nothing can be made of it.
    public var error: String?

    public init(id: String, apk: String?, file: String? = nil, used: Double = 0, instances: [String] = [], bytes: Double = 0,
                package: String? = nil, label: String? = nil, version: String? = nil, versionCode: Int? = nil, files: Int? = 1,
                icon: String? = nil, error: String? = nil) {
        (self.id, self.apk, self.file, self.used, self.instances, self.bytes) = (id, apk, file, used, instances, bytes)
        (self.package, self.label, self.version, self.versionCode) = (package, label, version, versionCode)
        (self.files, self.icon, self.error) = (files, icon, error)
    }

    public var isWhole: Bool { apk != nil && error == nil }
    public var lastUsed: Date { Date(timeIntervalSince1970: used) }
    public var megabytes: Double { bytes / 1_000_000 }
    public var problem: String? { error.map { CoreWords.said($0) } }

    /// What `inspect` would say of the copy.
    public var described: AppFile? {
        guard let apk, isWhole else { return nil }
        var file = AppFile(apk: apk, package: package)
        file.label = label
        return file
    }

    /// Its app as the lists call it.
    public var name: String {
        let label = label?.label(Labels.longestName) ?? ""
        return !label.isEmpty ? label : package.map { AppInfo(package: $0, apk: "").name } ?? file?.printable() ?? String(id.prefix(12))
    }

    /// With its version, which is what tells the builds of an app apart.
    public var title: String {
        let version = version?.label(40) ?? ""
        return version.isEmpty ? name : "\(name) \(version)"
    }

    /// Every word typed is in its title, its file, one of its instances, or its package. Most packages begin with `com.`,
    /// so that part counts only in a word with a dot.
    public func matches(_ typed: String, _ instances: [String] = []) -> Bool {
        let named = ([title, file ?? ""] + instances).joined(separator: "\n").folded
        let package = (package ?? "").folded, inner = package.drop { $0 != "." }
        return typed.folded.split(whereSeparator: \.isWhitespace).allSatisfy {
            named.contains($0) || ($0.contains(".") ? package.contains($0) : inner.contains($0))
        }
    }
}

/// The answer of `apksim instance apks`, the last used first.
public struct KeptAPKs: Decodable, Sendable {
    public var apks: [KeptAPK]

    public init(_ apks: [KeptAPK]) { self.apks = apks }
}

/// What `add-apk` and `delete-apk` did with one of those they were given.
public struct KeptOutcome: Decodable, Sendable {
    public var apk: String
    public var ok: Bool
    public var error: String?
    public var id: String?
    /// False for one the library had already.
    public var new: Bool?

    public init(apk: String, ok: Bool, error: String? = nil, id: String? = nil, new: Bool? = nil) {
        (self.apk, self.ok, self.error, self.id, self.new) = (apk, ok, error, id, new)
    }
}

extension KeptAPK {
    /// What a form offers to make instances of: every whole build of the library, in its order, then the `apps` that are not
    /// in it. One that is an app of the list has that app's id, and any other its own path. `copies`: the copy of each file
    /// that was chosen.
    public static func choices(_ library: [KeptAPK], _ apps: [AppInfo], _ listed: [Choice], copies: [String: String] = [:],
                               detail: (KeptAPK) -> String) -> [Choice] {
        let ids = Dictionary(apps.map { (copies[$0.apk] ?? $0.apk, $0.id) }) { first, _ in first }
        let whole = library.filter(\.isWhole), titles = titles(whole)
        let builds = zip(whole, titles).map { one, title in
            Choice(id: ids[one.apk!] ?? one.apk!, title: title, detail: detail(one), symbol: one.icon ?? "app",
                   aliases: [one.package, one.version, one.file].compactMap(\.self))
        }
        let there = Set(builds.map(\.id))
        return builds + listed.filter { !there.contains($0.id) }
    }

    /// Two that would be called the same get what tells them apart beside it.
    static func titles(_ all: [KeptAPK]) -> [String] {
        let same = Dictionary(grouping: all, by: \.title.folded)
        return all.map { one in
            guard let others = same[one.title.folded], others.count > 1 else { return one.title }
            let ways: [(KeptAPK) -> String?] = [{ $0.versionCode.map(String.init) }, \.package, \.file]
            let way = ways.first { way in
                let names = others.compactMap(way)
                return names.count == others.count && Set(names).count == names.count
            }
            return "\(one.title) (\(way?(one) ?? String(one.id.prefix(8))))"
        }
    }
}
