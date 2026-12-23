import Foundation

/// What a box asks about before something is lost: the instances as they were when it was asked. Others that become
/// ready while it is open (one of the selected stops, say) were not in its words, so its button leaves them alone.
public struct Question: Hashable, Sendable {
    /// Those it would be done to, and named or counted in the box.
    public let going: [Instance]
    /// How many of the chosen ones it cannot be done to.
    public let left: Int
    /// The title of the box about forcing them, and why they did not stop. One alone is named by the title, several below it.
    public private(set) var title = ""
    public private(set) var why = ""

    public static func delete(_ ids: Set<String>, in all: [Instance]) -> Question { Question(ids, all, \.canDelete) }
    public static func backUp(_ ids: Set<String>, in all: [Instance]) -> Question { Question(ids, all, \.canBackUp) }

    /// About ending by force the ones that would not stop, given with why.
    public static func force(_ stuck: [String: String], in all: [Instance]) -> Question {
        var question = Question(Set(stuck.keys), all) { _ in true }
        let told = question.going.map { Told(id: $0.id, name: name($0, among: all), reason: reason(stuck[$0.id] ?? "", $0.id)) }
            .sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
        question.title = (told.count == 1 ? told[0].name : "\(told.count) instance") + " chưa dừng"
        question.why = why(told)
        return question
    }

    private struct Told {
        let id, name, reason: String
    }

    /// Two instances can have one name, and then each has the end of its id after it, as much of it as tells them apart.
    private static func name(_ i: Instance, among all: [Instance]) -> String {
        let others = all.filter { $0.name == i.name && $0.id != i.id }.map(\.id)
        guard !others.isEmpty else { return i.name }
        let end = (4...max(4, i.id.count)).lazy.map { i.id.suffix($0) }.first { end in !others.contains { $0.hasSuffix(end) } }
        return "\(i.name) (id ...\(end ?? i.id[...]))"
    }

    /// A line for each reason with the names it is about: the first five of each, and the others as a number. Reasons that
    /// differ only by the instance's own id, in a path say, are one. It is shown with the first one's, and says whose it is.
    private static func why(_ all: [Told]) -> String {
        if all.count == 1 { return all[0].reason }
        var kinds: [String] = [], alike: [String: [Told]] = [:]
        for one in all {
            let kind = one.reason.replacingOccurrences(of: one.id, with: "<id>")
            if alike[kind] == nil { kinds.append(kind) }
            alike[kind, default: []].append(one)
        }
        var lines = kinds.prefix(5).map { kind in
            let list = alike[kind]!, first = list[0]
            return list.prefix(5).map(\.name).joined(separator: ", ") + (list.count > 5 ? " và \(list.count - 5) instance khác" : "")
                + ": " + first.reason
                + (list.contains { $0.reason != first.reason } ? " (lỗi của \(first.name), các instance kia tương tự)" : "")
        }
        let rest = kinds.dropFirst(5).reduce(0) { $0 + alike[$1]!.count }
        if rest > 0 { lines.append("và \(rest) instance khác, vì lý do khác") }
        return lines.joined(separator: "\n")
    }

    /// What `apksim instance stop` answered, in the box's words. A reason not known here is shown as it came, so that no
    /// error is hidden: only the id it starts with goes, and one inside a path stays, as the path is wrong without it.
    private static func reason(_ text: String, _ id: String) -> String {
        var text = text.trimmingCharacters(in: .whitespacesAndNewlines)
        for lead in ["\(id): ", "\(id) "] where text.hasPrefix(lead) { text.removeFirst(lead.count) }
        switch text {
        case "": return "Không rõ lý do"
        case "is still open: its app did not quit (--force ends its process)": return "App không tự thoát"
        case "is still open: its process did not end": return "Đã buộc dừng nhưng tiến trình chưa kết thúc"
        case "is being backed up or restored: wait for that": return "Đang sao lưu hoặc khôi phục, hãy chờ xong"
        default: return text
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
