import Foundation

/// What a box asks about before something is lost: the instances as they were when it was asked. Others that become
/// ready while it is open (one of the selected stops, say) were not in its words, so its button leaves them alone.
public struct Question: Hashable, Sendable {
    /// Those it would be done to, and named or counted in the box.
    public let going: [Instance]
    /// How many of the chosen ones it cannot be done to.
    public let left: Int
    /// One alone is named by the title, several are counted there.
    public private(set) var title = ""
    /// Why the ones it would force did not stop.
    public private(set) var why = ""
    private let called: [String: String]

    public static func delete(_ ids: Set<String>, in all: [Instance]) -> Question {
        var question = Question(ids, all, \.canDelete)
        question.title = "Xóa \(question.counted(question.going))?"
        return question
    }

    public static func backUp(_ ids: Set<String>, in all: [Instance]) -> Question {
        var question = Question(ids, all, \.canBackUp)
        let lost = question.backups
        question.title = lost.count == 1 ? "Thay bản sao lưu của \(question.name(lost[0]))?" : "Thay \(lost.count) bản sao lưu?"
        return question
    }

    public static func restore(_ id: String, in all: [Instance]) -> Question {
        var question = Question([id], all, \.canRestore)
        question.title = "Khôi phục \(question.counted(question.going)) từ bản sao lưu?"
        return question
    }

    /// About ending by force the ones that would not stop, given with why.
    public static func force(_ stuck: [String: String], in all: [Instance]) -> Question {
        var question = Question(Set(stuck.keys), all) { _ in true }
        question.title = "\(question.counted(question.going)) chưa dừng"
        question.why = Reasons.text(question.going.map { ($0.id, question.name($0), stuck[$0.id] ?? "") })
        return question
    }

    /// Its name, and more when another instance has the same.
    public func name(_ i: Instance) -> String { called[i.id] ?? i.name }

    /// The names of those it would be done to: the first five, and the others as a number.
    public var names: String { Reasons.some(going.map(name).sorted { $0.localizedStandardCompare($1) == .orderedAscending }) }

    private func counted(_ list: [Instance]) -> String { list.count == 1 ? name(list[0]) : "\(list.count) instance" }

    private init(_ ids: Set<String>, _ all: [Instance], _ can: (Instance) -> Bool) {
        let chosen = all.filter { ids.contains($0.id) }
        going = chosen.filter(can)
        left = chosen.count - going.count
        called = Reasons.names(all)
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

    /// What to put its backup in place of once the answer is yes, as long as it is the backup the box spoke of.
    public func toRestore(in now: [Instance]) -> Set<String> {
        let asked = Dictionary(uniqueKeysWithValues: going.map { ($0.id, $0.backup) })
        return Set(now.filter { i in i.canRestore && asked[i.id] == .some(i.backup) }.map(\.id))
    }

    /// What to end by force once the answer is yes: of those asked about, the ones that still have not stopped.
    public func toForce(_ stuck: [String: String]) -> Set<String> { Set(going.map(\.id)).intersection(stuck.keys) }

    /// Does it to what is left of those asked about. They can all have changed while the box was open, and then it says so.
    public func confirm(_ ids: Set<String>, _ run: (Set<String>) -> Void, say: (String) -> Void) {
        if ids.isEmpty { say("Không làm gì: \(going.count) instance đã thay đổi trong lúc hỏi") } else { run(ids) }
    }
}

/// What a command could not do, for the box that says so: which instances, and why.
public struct Failure: Hashable, Sendable {
    public let title: String
    public let why: String

    /// `verb`: "Không xóa được", say. `reasons` are what apksim said of each that failed, of the `count` it was asked to do.
    public init(_ verb: String, _ reasons: [String: String], of count: Int, in all: [Instance]) {
        let called = Reasons.names(all)
        let told = reasons.map { ($0.key, called[$0.key] ?? $0.key, $0.value) }
        title = "\(verb) " + (told.count == 1 ? told[0].1 : told.count == count ? "\(count) instance" : "\(told.count) trong \(count) instance")
        why = Reasons.text(told)
    }
}

/// Instances and why something did not work for each, as text.
enum Reasons {
    /// What to call each. Two instances can have one name, and then each has the end of its id after it, as much of it as
    /// tells them apart.
    static func names(_ all: [Instance]) -> [String: String] {
        var names: [String: String] = [:]
        for (name, alike) in Dictionary(grouping: all, by: \.name) {
            guard alike.count > 1 else { names[alike[0].id] = name; continue }
            var length = 4
            while alike.contains(where: { names[$0.id] == nil }) {
                for (end, ids) in Dictionary(grouping: alike.map(\.id), by: { $0.suffix(length) }) {
                    for id in ids where names[id] == nil && (ids.count == 1 || id.count <= length) { names[id] = "\(name) (id ...\(end))" }
                }
                length += 1
            }
        }
        return names
    }

    static func some(_ names: [String]) -> String {
        names.prefix(5).joined(separator: ", ") + (names.count > 5 ? " và \(names.count - 5) instance khác" : "")
    }

    /// A line for each reason with the names it is about. Reasons that differ only by the instance's own id, in a path
    /// say, are one. It is shown with the first one's, and says whose it is.
    static func text(_ all: [(id: String, name: String, why: String)]) -> String {
        let all = all.map { (id: $0.id, name: $0.name, why: CoreWords.said($0.why, of: $0.id)) }
            .sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
        if all.count == 1 { return all[0].why }
        var kinds: [String] = [], alike: [String: [(id: String, name: String, why: String)]] = [:]
        for one in all {
            let kind = one.why.replacingOccurrences(of: one.id, with: "<id>")
            if alike[kind] == nil { kinds.append(kind) }
            alike[kind, default: []].append(one)
        }
        var lines = kinds.prefix(5).map { kind in
            let list = alike[kind]!, first = list[0]
            return some(list.map(\.name)) + ": " + first.why
                + (list.contains { $0.why != first.why } ? " (lỗi của \(first.name), các instance kia tương tự)" : "")
        }
        let rest = kinds.dropFirst(5).reduce(0) { $0 + alike[$1]!.count }
        if rest > 0 { lines.append("và \(rest) instance khác, vì lý do khác") }
        return lines.joined(separator: "\n")
    }
}
