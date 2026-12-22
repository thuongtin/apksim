import Foundation

/// What `apksim instance` answers with and is given (docs/instances.md). Unknown fields are ignored, so a newer apksim
/// can say more.
public struct Row: Codable, Hashable, Identifiable, Sendable {
    public struct App: Codable, Hashable, Sendable { public var package, apk: String }
    public struct Exit: Codable, Hashable, Sendable {
        public var code: Int?
        public var reason: String?
    }

    public struct Details: Codable, Hashable, Sendable {
        public var name: String
        public var app: App
        public var device: String
        public var identity: Identity
        public var slot: String
        public var proxy: Proxy?
        public var category: String?
        public var tags: [String]
        public var note: String
        public var created: Double?
        public var opened: Double?
        public var pid: Int?
        public var port: Int?
        public var firstFrameMs: Int?
        public var exit: Exit?
        public var log: String
        public var data: String
        public var blocked: String?
    }

    public var id: String
    public var state: String
    public var error: String?
    /// nil when its files cannot be read.
    public var details: Details?

    enum Keys: String, CodingKey { case id, state, error }

    public init(id: String, state: String, error: String? = nil, details: Details? = nil) {
        (self.id, self.state, self.error, self.details) = (id, state, error, details)
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: Keys.self)
        id = try c.decode(String.self, forKey: .id)
        state = try c.decode(String.self, forKey: .state)
        error = try c.decodeIfPresent(String.self, forKey: .error)
        details = state == "broken" ? nil : try Details(from: decoder)
    }

    public func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: Keys.self)
        try c.encode(id, forKey: .id)
        try c.encode(state, forKey: .state)
        try c.encodeIfPresent(error, forKey: .error)
        try details?.encode(to: encoder)
    }
}

extension Instance {
    public init(_ row: Row) {
        guard let d = row.details else {
            self.init(id: row.id, name: row.id, appID: "", deviceID: "", state: .failed,
                      fault: .broken(row.error ?? ""), broken: true)
            return
        }
        let state: RunState = switch row.state {
        case "opening": .starting
        case "running": .running
        case "stopping": .stopping
        case "failed": .failed
        default: .stopped
        }
        self.init(id: row.id, name: d.name, appID: d.app.package, apk: d.app.apk, deviceID: d.device, proxy: d.proxy,
                  categoryID: d.category, tags: d.tags, note: d.note, identity: d.identity, slot: d.slot, state: state,
                  fault: state == .failed ? Fault(exitCode: d.exit?.code, reason: d.exit?.reason) : nil,
                  created: d.created.map(Date.init(timeIntervalSince1970:)),
                  lastOpened: d.opened.map(Date.init(timeIntervalSince1970:)), pid: d.pid, controlPort: d.port,
                  firstFrameMs: d.firstFrameMs, log: d.log, data: d.data)
        blocked = blocked || d.blocked != nil
    }
}

/// One line of `apksim instance events`.
public enum Event: Decodable, Sendable {
    public struct Stats: Codable, Hashable, Sendable {
        public var memoryMB: Int?
        public var cpuMs: Int?

        public init(memoryMB: Int?, cpuMs: Int? = nil) { (self.memoryMB, self.cpuMs) = (memoryMB, cpuMs) }
    }

    case snapshot([Row]), changed(Row), deleted(String), stats([String: Stats]), tick
    /// A kind this app does not know.
    case other

    enum Keys: String, CodingKey { case event, instances, instance, id }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: Keys.self)
        self = switch try c.decode(String.self, forKey: .event) {
        case "snapshot": .snapshot(try c.decode([Row].self, forKey: .instances))
        case "changed": .changed(try c.decode(Row.self, forKey: .instance))
        case "deleted": .deleted(try c.decode(String.self, forKey: .id))
        case "stats": .stats(try c.decode([String: Stats].self, forKey: .instances))
        case "tick": .tick
        default: .other
        }
    }
}

/// What `start`, `stop` and `delete` answer for each instance.
public struct Outcome: Codable, Hashable, Sendable {
    public var id: String
    public var ok: Bool
    public var error: String?

    public init(id: String, ok: Bool, error: String? = nil) { (self.id, self.ok, self.error) = (id, ok, error) }
}

/// One object of `create --json`'s input.
public struct NewInstance: Codable, Hashable, Sendable {
    public var apk: String
    public var name: String
    public var device: String
    public var locale: String?
    public var timezone: String?
    public var category: String?
    public var tags: [String]
}

/// What `set` changes: an instance's labels, whole.
public struct Labels: Hashable, Sendable {
    public var name: String
    public var category: String?
    public var tags: [String]
    public var note: String

    public init(name: String, category: String? = nil, tags: [String] = [], note: String = "") {
        (self.name, self.category, self.tags, self.note) = (name, category, tags, note)
    }

    /// The options of `apksim instance set`. The `=` keeps a value that begins with a dash a value.
    public var arguments: [String] {
        ["--name=\(name)", "--category=\(category ?? "")", "--note=\(note)"]
            + (tags.isEmpty ? ["--no-tags"] : tags.map { "--tag=\($0)" })
    }

    // apksim's own limits (scripts/instance.py), said here before it refuses.
    public static let longestName = 120, longestCategory = 60, longestTag = 40, mostTags = 32, longestNote = 4000
}

extension Instance {
    public var labels: Labels {
        get { Labels(name: name, category: categoryID, tags: tags, note: note) }
        set { (name, categoryID, tags, note) = (newValue.name, newValue.category, newValue.tags, newValue.note) }
    }
}

extension String {
    /// One line of at most `length` characters, as apksim takes a name, a category or a tag.
    public func label(_ length: Int) -> String {
        let line = String(String.UnicodeScalarView(unicodeScalars.map { $0.properties.generalCategory == .control ? " " : $0 }))
        var out = line.trimmingCharacters(in: .whitespacesAndNewlines)
        while out.unicodeScalars.count > length { out.removeLast() }  // apksim counts code points
        return out
    }
}
