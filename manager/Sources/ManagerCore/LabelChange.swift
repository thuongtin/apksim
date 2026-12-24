/// One edit of instances' labels, which can be taken back: what each had before it, field by field. Taking it back leaves
/// alone what else was changed in them since.
public struct LabelChange: Hashable, Sendable {
    private enum Field: CaseIterable { case name, category, tags, note, adb }

    private let before: [String: Labels], after: [String: Labels]

    /// Only the instances that are different after it are in it.
    public init(from before: [String: Labels], to after: [String: Labels]) {
        self.before = before.filter { id, labels in after[id].map { $0 != labels } ?? false }
        self.after = after.filter { id, labels in before[id].map { $0 != labels } ?? false }
    }

    public var ids: Set<String> { Set(before.keys) }
    public var isEmpty: Bool { before.isEmpty }

    public var reversed: LabelChange { LabelChange(from: after, to: before) }

    /// The labels with this change made in them. An instance that is gone stays gone.
    public func made(in now: [String: Labels]) -> [String: Labels] {
        var all: [String: Labels] = [:]
        for (id, wanted) in after {
            guard var labels = now[id] else { continue }
            for field in fields(id) { Self.copy(field, from: wanted, to: &labels) }
            all[id] = labels
        }
        return all
    }

    /// Both changed the same thing of the same instance, so the older one can no longer be taken back by itself.
    public func meets(_ other: LabelChange) -> Bool {
        ids.contains { id in other.before[id] != nil && fields(id).contains { other.fields(id).contains($0) } }
    }

    private func fields(_ id: String) -> [Field] {
        guard let old = before[id], let new = after[id] else { return [] }
        return Field.allCases.filter { field in
            var copy = old
            Self.copy(field, from: new, to: &copy)
            return copy != old
        }
    }

    private static func copy(_ field: Field, from: Labels, to: inout Labels) {
        switch field {
        case .name: to.name = from.name
        case .category: to.category = from.category
        case .tags: to.tags = from.tags
        case .note: to.note = from.note
        case .adb: to.adb = from.adb
        }
    }
}
