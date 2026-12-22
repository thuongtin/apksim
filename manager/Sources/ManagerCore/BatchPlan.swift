import Foundation

public struct Issue: Hashable, Identifiable, Sendable {
    public enum Severity: Int, Sendable { case warning, blocking }

    public var code: String
    public var severity: Severity
    public var message: String
    public var id: String { code + message }

    public init(_ code: String, _ severity: Severity, _ message: String) {
        self.code = code
        self.severity = severity
        self.message = message
    }
}

/// The form for creating many instances of one app.
public struct BatchSpec: Hashable, Sendable {
    public var appID: String?
    public var deviceIDs: [String] = []
    public var count = 1
    public var region = Region.home
    public var pattern = "{app} {n:03}"
    public var category: String?
    public var tags: [String] = []

    public init() {}
}

public struct PlannedInstance: Identifiable, Hashable, Sendable {
    public var id: Int
    public var name: String
    public var deviceID: String
    public var issues: [Issue]
}

/// What a `BatchSpec` would create, with everything wrong with it. Nothing is created here.
public struct BatchPlan: Sendable {
    /// What `apksim instance create` takes at once.
    public static let most = 200

    public var rows: [PlannedInstance] = []
    /// Problems with the form as a whole.
    public var issues: [Issue] = []

    public var blockingRows: Int { rows.filter { !$0.issues.isEmpty }.count }
    public var canCreate: Bool {
        !rows.isEmpty && blockingRows == 0 && !issues.contains { $0.severity == .blocking }
    }

    public init(_ spec: BatchSpec, _ library: Library) {
        guard let app = library.apps.first(where: { $0.id == spec.appID }) else { return }
        let devices = spec.deviceIDs.compactMap { id in library.devices.first { $0.id == id } }
        guard !devices.isEmpty else { return }
        let count = min(max(spec.count, 1), Self.most)

        var names = Set(library.instances.map(\.name.folded))
        let numbered = NamePattern.isNumbered(spec.pattern)
        var number = 1
        for row in 0..<count {
            let device = devices[row % devices.count]
            var problems: [Issue] = []

            func name(_ n: Int) -> String { NamePattern.fill(spec.pattern, app: app.name, device: device.name, number: n) }
            var made = name(number)
            // Numbers already taken are skipped, so a second batch continues where the first one ended.
            while numbered && names.contains(made.folded) {
                number += 1
                made = name(number)
            }
            number += 1
            if made.isEmpty {
                problems.append(Issue("name-empty", .blocking, "Tên trống"))
            } else if made.unicodeScalars.count > Labels.longestName {
                problems.append(Issue("name-long", .blocking, "Tên dài quá \(Labels.longestName) ký tự"))
            } else if !names.insert(made.folded).inserted {
                problems.append(Issue("name-taken", .blocking, "Trùng tên"))
            }
            rows.append(PlannedInstance(id: row, name: made, deviceID: device.id, issues: problems))
        }

        if spec.count > Self.most {
            issues.append(Issue("count", .blocking, "Mỗi lần tạo tối đa \(Self.most) instance"))
        }
        if spec.tags.count > Labels.mostTags {
            issues.append(Issue("tags", .blocking, "Mỗi instance có tối đa \(Labels.mostTags) tag"))
        }
        if count > 1 && !numbered && rows.contains(where: { $0.issues.contains { $0.code == "name-taken" } }) {
            issues.append(Issue("pattern", .blocking, "Thêm {n} vào mẫu tên để các tên khác nhau"))
        }
    }

    /// The planned rows as `apksim instance create --json` takes them. Their identities are apksim's to make.
    public func requests(_ spec: BatchSpec, _ library: Library) -> [NewInstance] {
        guard let app = library.apps.first(where: { $0.id == spec.appID }) else { return [] }
        return rows.map {
            NewInstance(apk: app.apk, name: $0.name, device: $0.deviceID, locale: spec.region.locale,
                        timezone: spec.region.timezone, category: spec.category, tags: spec.tags)
        }
    }
}

/// `{app} {device} {n:03}`: braces hold a field, and `:03` pads the number.
public enum NamePattern {
    public static let fields = ["{app}", "{device}", "{n}", "{n:03}"]

    public static func isNumbered(_ pattern: String) -> Bool { pattern.contains(/\{n(:0\d)?\}/) }

    public static func fill(_ pattern: String, app: String, device: String, number: Int) -> String {
        pattern.replacing(/\{(app|device|n)(?::0(\d))?\}/) { match in
            switch match.1 {
            case "app": return app
            case "device": return device
            default:
                let digits = String(number), width = match.2.flatMap { Int($0) } ?? 0
                return String(repeating: "0", count: max(0, width - digits.count)) + digits
            }
        }.split(separator: " ").joined(separator: " ")
    }
}
