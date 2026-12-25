/// Several apps being added, one after another: what has become of each. Everything it says comes from apksim's answers and
/// the instances' own states.
public struct AddJob: Sendable {
    public enum Phase: Hashable, Sendable {
        case waiting, creating
        /// With its instances' ids.
        case made([String])
        case failed(String)
        /// Never begun, as somebody stopped it before.
        case cancelled
    }

    public struct Entry: Identifiable, Hashable, Sendable {
        public let id: Int
        public let name: String
        /// Whether its instances open as soon as they are made.
        public fileprivate(set) var opens: Bool
        public fileprivate(set) var phase = Phase.waiting
        /// Its instances have opened, or will not.
        fileprivate var settled = false
        /// Some of its instances did not open.
        fileprivate var isBroken = false
        /// The instances that were seen open. Theirs has the time it was asked for, which an app that was refused has too.
        fileprivate var opened: Set<String> = []

        public var ids: [String] { if case .made(let ids) = phase { ids } else { [] } }
        public var why: String? { if case .failed(let why) = phase { why } else { nil } }

        /// Not there yet, and still to come.
        public var isLeft: Bool { phase == .waiting || phase == .creating }

        var isDone: Bool {
            switch phase {
            case .made: settled
            case .failed: true
            default: false
            }
        }
    }

    public private(set) var entries: [Entry] = []
    public private(set) var isCancelled = false

    public init() {}

    /// More of them, after those it has.
    public mutating func add(_ apps: [String], opens: Bool) {
        isCancelled = false
        for app in apps { entries.append(Entry(id: entries.count, name: app, opens: opens)) }
    }

    public var done: Int { entries.count(where: \.isDone) }
    public var left: Int { entries.count(where: \.isLeft) }
    public var isOver: Bool { entries.allSatisfy { $0.isDone || $0.phase == .cancelled } }
    /// Every app is there, and opened if it was to.
    public var isWhole: Bool { entries.allSatisfy { $0.isDone && $0.why == nil && !$0.isBroken } }
    /// Instances it made that have still to open.
    public var opening: [String] { entries.filter { !$0.settled }.flatMap(\.ids) }

    /// The next one to create, which it then is.
    public mutating func next() -> Int? {
        guard let n = entries.firstIndex(where: { $0.phase == .waiting }) else { return nil }
        entries[n].phase = .creating
        return n
    }

    /// Made, and in the launch queue already when they are to open.
    public mutating func made(_ n: Int, _ ids: [String]) {
        entries[n].phase = .made(ids)
        entries[n].settled = !entries[n].opens
    }

    public mutating func failed(_ n: Int, _ why: String) { entries[n].phase = .failed(why) }

    /// What has not begun does not begin. The one being created is finished, as apksim is at it, but does not open, and
    /// what is made stays.
    public mutating func cancel() {
        isCancelled = true
        for n in entries.indices {
            if entries[n].phase == .waiting { entries[n].phase = .cancelled }
            if entries[n].phase == .creating { entries[n].opens = false }
        }
    }

    /// Looks at how far the instances are. An app that has opened stays so, whatever happens to it later.
    public mutating func see(_ instance: (String) -> Instance?) {
        for n in entries.indices {
            guard case .made(let ids) = entries[n].phase else { continue }
            let instances = ids.compactMap(instance)
            entries[n].opened.formUnion(instances.filter { $0.state == .running && !$0.didNotOpen }.map(\.id))
            if entries[n].settled { continue }
            entries[n].settled = !instances.contains { $0.state == .queued || $0.state == .starting }
            entries[n].isBroken = instances.contains(where: \.didNotOpen)
        }
    }

    public var title: String {
        if !isOver { return isCancelled ? "Đang dừng thêm app" : "Đang thêm \(entries.count) app" }
        let made = entries.count { !$0.ids.isEmpty }
        return made == entries.count ? "Đã thêm \(made) app" : made == 0 ? "Chưa thêm được app nào" : "Đã thêm \(made) trên \(entries.count) app"
    }

    /// Why some of those from `first` on could not be added, for the box that says so.
    public func failure(from first: Int) -> Failure? {
        let failed = entries[first...].compactMap { one in one.why.map { (one.name, $0) } }
        guard !failed.isEmpty else { return nil }
        if failed.count == 1 { return Failure(title: "Không thêm được \(failed[0].0)", why: failed[0].1) }
        return Failure(title: "Không thêm được \(failed.count) trên \(entries.count - first) app",
                       why: failed.map { "\($0): \($1)" }.joined(separator: "\n"))
    }

    /// How far one is. `instances` are its own that still exist, and `detail` says more of one, as the list does.
    public func word(_ entry: Entry, _ instances: [Instance], _ detail: (Instance) -> String) -> String {
        switch entry.phase {
        case .waiting: return "Đang chờ"
        case .creating: return "Đang tạo"
        case .failed: return "Không thêm được"
        case .cancelled: return "Chưa thêm"
        case .made(let ids):
            if !entry.opens { return ids.count == 1 ? "Đã tạo" : "Đã tạo \(ids.count) instance" }
            if ids.count > 1 {
                let broken = instances.count(where: \.didNotOpen)
                // One that somebody has closed since has opened too.
                return "Đã mở \(instances.count { !$0.didNotOpen && ($0.state == .running || $0.state == .stopped && entry.opened.contains($0.id)) }) trên \(ids.count)" + (broken > 0 ? ", \(broken) lỗi" : "")
            }
            guard let one = instances.first else { return "Đã tạo" }
            if one.state == .running { return one.stage?.title ?? "Đã mở" }
            guard one.state == .stopped, one.stage == nil, !one.blocked else { return detail(one) }
            return entry.opened.contains(one.id) ? "Đã dừng" : "Đã tạo, chưa mở"
        }
    }
}
