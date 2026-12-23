import Foundation

/// What a box asks about before something is lost: the instances as they were when it was asked. Others that become
/// ready while it is open (one of the selected stops, say) were not in its words, so its button leaves them alone.
public struct Question: Hashable, Sendable {
    /// Those it would be done to, and named or counted in the box.
    public let going: [Instance]
    /// How many of the chosen ones it cannot be done to.
    public let left: Int
    /// Why they did not stop, in the box about forcing them. One alone is named by the box's title, several by name here.
    public private(set) var why = ""

    public static func delete(_ ids: Set<String>, in all: [Instance]) -> Question { Question(ids, all, \.canDelete) }
    public static func backUp(_ ids: Set<String>, in all: [Instance]) -> Question { Question(ids, all, \.canBackUp) }

    /// About ending by force the ones that would not stop, given with why.
    public static func force(_ stuck: [String: String], in all: [Instance]) -> Question {
        var question = Question(Set(stuck.keys), all) { _ in true }
        let byName = question.going.sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
        question.why = why(byName.map { ($0.name, reason(stuck[$0.id] ?? "", $0)) })
        return question
    }

    /// A line for each reason with the names it is about: the first five of each, and the others as a number.
    private static func why(_ all: [(name: String, reason: String)]) -> String {
        if all.count == 1 { return all[0].reason }
        var reasons: [String] = [], names: [String: [String]] = [:]
        for (name, reason) in all {
            if names[reason] == nil { reasons.append(reason) }
            names[reason, default: []].append(name)
        }
        var lines = reasons.prefix(5).map { reason in
            let list = names[reason]!
            return list.prefix(5).joined(separator: ", ") + (list.count > 5 ? " và \(list.count - 5) instance khác" : "") + ": " + reason
        }
        let rest = reasons.dropFirst(5).reduce(0) { $0 + names[$1]!.count }
        if rest > 0 { lines.append("và \(rest) instance khác, vì lý do khác") }
        return lines.joined(separator: "\n")
    }

    /// What `apksim instance stop` answered, in the box's words. A reason not known here is shown as it came, so that no
    /// error is hidden, only with the instance's name where its id was.
    private static func reason(_ text: String, _ i: Instance) -> String {
        var text = text.trimmingCharacters(in: .whitespacesAndNewlines)
        for lead in ["\(i.id): ", "\(i.id) "] where text.hasPrefix(lead) { text.removeFirst(lead.count) }
        switch text {
        case "": return "Không rõ lý do"
        case "is still open: its app did not quit (--force ends its process)": return "App không tự thoát"
        case "is still open: its process did not end": return "Đã buộc dừng nhưng tiến trình chưa kết thúc"
        case "is being backed up or restored: wait for that": return "Đang sao lưu hoặc khôi phục, hãy chờ xong"
        default: return text.replacingOccurrences(of: i.id, with: i.name)
        }
    }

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

    /// What to end by force once the answer is yes: of those asked about, the ones that still have not stopped.
    public func toForce(_ stuck: [String: String]) -> Set<String> { Set(going.map(\.id)).intersection(stuck.keys) }

    /// Does it to what is left of those asked about. They can all have changed while the box was open, and then it says so.
    public func confirm(_ ids: Set<String>, _ run: (Set<String>) -> Void, say: (String) -> Void) {
        if ids.isEmpty { say("Không làm gì: \(going.count) instance đã thay đổi trong lúc hỏi") } else { run(ids) }
    }
}
