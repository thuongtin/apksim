/// What `push` answers for each file.
public struct PushOutcome: Codable, Hashable, Sendable {
    public var file: String
    public var ok: Bool
    /// Where it is in the instance's storage.
    public var to: String?
    public var error: String?

    public init(file: String, ok: Bool, to: String? = nil, error: String? = nil) {
        (self.file, self.ok, self.to, self.error) = (file, ok, to, error)
    }
}

/// How the last pictures and videos given to an instance are doing, said where they were dropped.
public enum PushState: Equatable, Sendable {
    case sending, done(String), failed(String)

    public var text: String {
        switch self {
        case .sending: "Đang chép…"
        case .done(let text), .failed(let text): text
        }
    }

    /// What all of `rows` came to.
    public init(_ rows: [PushOutcome]) {
        let copied = rows.filter(\.ok)
        guard copied.count == rows.count, !rows.isEmpty else {
            self = .failed(copied.isEmpty ? "Không chép được" : "Chỉ chép được \(copied.count)/\(rows.count) tệp")
            return
        }
        // "/sdcard/Movies/a.mp4": the folder is where an app's gallery or file picker shows it.
        let folders = Set(copied.compactMap { $0.to?.split(separator: "/").dropFirst().first.map(String.init) })
        self = .done("Đã chép \(copied.count) tệp" + (folders.count == 1 ? " vào \(folders.first!)" : ""))
    }
}
