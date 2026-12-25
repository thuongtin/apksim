/// Something the window says over its list without waiting for an answer.
public struct Notice: Hashable, Identifiable, Sendable {
    public enum Kind: Sendable { case done, busy, error }
    public enum Action: Hashable, Sendable {
        /// Takes back the change it tells of.
        case undo
        case log(String)
        /// Asks for an instance's APK.
        case apk(String)
        case failed
    }

    public let id: Int
    public var kind: Kind
    public var title: String
    public var detail: String?
    public var action: Action?

    /// For how many seconds it is shown. What goes on stays until it is over, and an error until it is closed.
    public var lasts: Double? { kind != .done ? nil : action == nil ? 5 : 10 }
}

/// The notices that are shown now.
public struct Notices: Hashable, Sendable {
    public static let most = 4

    /// Errors first, then the oldest first.
    public var shown: [Notice] { all.filter { $0.kind == .error } + all.filter { $0.kind != .error } }
    private var all: [Notice] = []
    private var last = 0

    public init() {}

    /// Answers its id. With too many of them the oldest of what is only news goes.
    public mutating func add(_ kind: Notice.Kind, _ title: String, detail: String? = nil, action: Notice.Action? = nil) -> Int {
        last += 1
        // The same error again takes the place of the first.
        if kind == .error { all.removeAll { $0.kind == .error && ($0.title, $0.detail) == (title, detail) && $0.action == action } }
        all.append(Notice(id: last, kind: kind, title: title, detail: detail, action: action))
        while all.count > Self.most, let old = all.firstIndex(where: { $0.kind == .done && $0.id != last }) { all.remove(at: old) }
        return last
    }

    public mutating func close(_ id: Int) { all.removeAll { $0.id == id } }

    /// What still goes on says so until it is over.
    public var canClose: Bool { all.contains { $0.kind != .busy } }

    public subscript(id: Int) -> Notice? { all.first { $0.id == id } }
}
