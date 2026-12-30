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
    /// `why` with each one's own words, to copy.
    public private(set) var whole = ""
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

    /// What putting the backup back takes away.
    public var restoreLoses: String {
        let what = going.first?.isEmulator == true ? "Mọi thứ trong máy ảo này" : "Dữ liệu app trong instance này"
        return what + " sau lần sao lưu"
    }

    /// About ending by force the ones that would not stop, given with why.
    public static func force(_ stuck: [String: String], in all: [Instance]) -> Question {
        var question = Question(Set(stuck.keys), all) { _ in true }
        question.title = "\(question.counted(question.going)) chưa dừng"
        let told = question.going.map { ($0.id, question.name($0), stuck[$0.id] ?? "") }
        question.why = Reasons.text(told)
        question.whole = Reasons.whole(told)
        return question
    }

    /// Its name, and more when another instance has the same.
    public func name(_ i: Instance) -> String { called[i.id] ?? i.name }

    /// The names of those it would be done to: the first five, and the others as a number.
    public var names: String { names(of: going) }

    private func names(of list: [Instance]) -> String {
        Reasons.some(list.map(name).sorted { $0.localizedStandardCompare($1) == .orderedAscending })
    }

    private func counted(_ list: [Instance]) -> String { list.count == 1 ? name(list[0]) : "\(list.count) instance" }

    private init(_ ids: Set<String>, _ all: [Instance], _ can: (Instance) -> Bool) {
        let chosen = all.filter { ids.contains($0.id) }
        going = chosen.filter(can)
        left = chosen.count - going.count
        called = Reasons.names(all)
    }

    /// Whose backup goes, whether with its instance or for a new one.
    public var backups: [Instance] { going.filter { $0.backup != nil } }

    /// What to delete once the answer is yes. Its backup goes with it.
    public func toDelete(in now: [Instance]) -> Set<String> { unchanged(now, \.canDelete) }

    /// What to back up once the answer is yes.
    public func toBackUp(in now: [Instance]) -> Set<String> { unchanged(now, \.canBackUp) }

    /// What to put its backup in place of once the answer is yes.
    public func toRestore(in now: [Instance]) -> Set<String> { unchanged(now, \.canRestore) }

    /// Of those asked about, the ones it can still be done to. One that has another backup by now than the box said is
    /// left out, as nobody was asked about that one. One whose backup is gone loses nothing that the box did not say.
    private func unchanged(_ now: [Instance], _ can: (Instance) -> Bool) -> Set<String> {
        let asked = Dictionary(uniqueKeysWithValues: going.map { ($0.id, $0.backup) })
        return Set(now.filter { i in
            guard can(i), let then = asked[i.id] else { return false }
            return i.backup == nil || i.backup == then
        }.map(\.id))
    }

    /// Why `unchanged` left one out.
    private static func change(_ now: Instance?) -> String {
        guard let now else { return "Không còn trong danh sách" }
        if now.broken { return "Giờ không đọc được instance này" }
        if now.state.isOpen { return "Vừa được mở, hãy dừng trước" }
        if !now.canDelete { return "Đang sao lưu hoặc khôi phục, hãy chờ xong" }
        return now.backup == nil ? "Không còn bản sao lưu" : "Vừa có bản sao lưu mới, hãy thử lại nếu vẫn muốn"
    }

    /// What to end by force once the answer is yes: of those asked about, the ones that still have not stopped.
    public func toForce(_ stuck: [String: String]) -> Set<String> { Set(going.map(\.id)).intersection(stuck.keys) }

    /// Does it to `ids`, what is left of those asked about. The others changed while the box was open: `tell` gets which, and
    /// how. `failed`: "Không xóa được", say.
    public func confirm(_ ids: Set<String>, in now: [Instance], _ failed: String, _ run: (Set<String>) -> Void,
                        tell: (Failure) -> Void) {
        let now = Dictionary(uniqueKeysWithValues: now.map { ($0.id, $0) })
        let left = going.map(\.id).filter { !ids.contains($0) }
        if !ids.isEmpty { run(ids) }
        if !left.isEmpty {
            tell(Failure(failed, Dictionary(uniqueKeysWithValues: left.map { ($0, Self.change(now[$0])) }), of: going.count, called: called))
        }
    }

    /// Which of those asked about are not ended by force, as only `ids` still are stuck: a line, as nothing went wrong.
    public func notForced(_ ids: Set<String>, in now: [Instance]) -> String {
        let open = Set(now.filter(\.state.isOpen).map(\.id)), left = going.filter { !ids.contains($0.id) }
        return [("Đã tự dừng", left.filter { !open.contains($0.id) }), ("Đang dừng", left.filter { open.contains($0.id) })]
            .filter { !$0.1.isEmpty }.map { "\($0.0): \(names(of: $0.1))" }.joined(separator: ". ")
    }
}

/// What a command could not do, for the box that says so: which instances, and why.
public struct Failure: Hashable, Sendable {
    public let title: String
    public let why: String
    /// What is copied: `why`, or where that has one line for several instances, each one's name and own words.
    public let whole: String

    public init(title: String, why: String) {
        self.title = title
        self.why = why
        whole = why
    }

    /// `verb`: "Không xóa được", say. `reasons` are what apksim said of each that failed, of the `count` it was asked to do.
    public init(_ verb: String, _ reasons: [String: String], of count: Int, in all: [Instance]) {
        self.init(verb, reasons, of: count, called: Reasons.names(all))
    }

    fileprivate init(_ verb: String, _ reasons: [String: String], of count: Int, called: [String: String]) {
        let told = reasons.map { ($0.key, called[$0.key] ?? $0.key, $0.value) }
        title = "\(verb) " + (told.count == 1 ? told[0].1 : told.count == count ? "\(count) instance" : "\(told.count) trong \(count) instance")
        why = Reasons.text(told)
        whole = Reasons.whole(told)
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

    /// Each one's name and why, nothing left out. One alone is only why, as in `text`.
    static func whole(_ all: [(id: String, name: String, why: String)]) -> String {
        if all.count == 1 { return CoreWords.said(all[0].why, of: all[0].id) }
        return all.sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
            .map { "\($0.name): \(CoreWords.said($0.why, of: $0.id))" }.joined(separator: "\n")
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
