import Foundation

/// What a box asks about before something is lost: the instances as they were when it was asked. Others that become
/// ready while it is open (one of the selected stops, say) were not in its words, so its button leaves them alone.
public struct Question: Hashable, Sendable {
    /// Those it would be done to, and named or counted in the box.
    public let going: [Instance]
    /// How many of the chosen ones it cannot be done to.
    public let left: Int

    public static func delete(_ ids: Set<String>, in all: [Instance]) -> Question { Question(ids, all, \.canDelete) }
    public static func backUp(_ ids: Set<String>, in all: [Instance]) -> Question { Question(ids, all, \.canBackUp) }

    private init(_ ids: Set<String>, _ all: [Instance], _ can: (Instance) -> Bool) {
        let chosen = all.filter { ids.contains($0.id) }
        going = chosen.filter(can)
        left = chosen.count - going.count
    }

    /// Whose backup goes, whether with its instance or for a new one.
    public var backups: [Instance] { going.filter { $0.backup != nil } }

    /// What to delete once the answer is yes: of those asked about, the ones that are still closed.
    public func toDelete(in now: [Instance]) -> Set<String> {
        let asked = Set(going.map(\.id))
        return Set(now.filter { asked.contains($0.id) && $0.canDelete }.map(\.id))
    }

    /// What to back up once the answer is yes. One that has another backup by now than the box said is left out.
    public func toBackUp(in now: [Instance]) -> Set<String> {
        let asked = Dictionary(uniqueKeysWithValues: going.map { ($0.id, $0.backup) })
        return Set(now.filter { i in
            guard i.canBackUp, let then = asked[i.id] else { return false }
            return i.backup == nil || i.backup == then
        }.map(\.id))
    }
}
