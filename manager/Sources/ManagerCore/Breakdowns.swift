/// Which instances broke since somebody last looked: they would not open, ended by themselves, or have their Android on without
/// the app. It is told once for each time, together, and an instance of which that is no longer so is no longer in it.
public struct Breakdowns: Sendable {
    private var last: [String: Instance] = [:]
    /// With what each was doing before.
    private var broken: [String: RunState] = [:]

    public init() {}

    /// Answers whether there is something else to say than before. One seen for the first time is not news: it broke before
    /// this window was open.
    public mutating func see(_ all: [Instance]) -> Bool {
        let old = broken
        var now: [String: Instance] = [:]
        for i in all where !i.broken {
            now[i.id] = i
            if !i.didNotOpen {
                broken[i.id] = nil
            } else if let before = last[i.id], !before.didNotOpen || i.state == .failed && before.state != .failed,
                      before.state != .stopping, before.state != .queued {
                // An Android without its app that ends by itself is news again. One taken out of the queue is as broken as before.
                broken[i.id] = before.state
            }
        }
        broken = broken.filter { now[$0.key] != nil }
        last = now
        return broken != old
    }

    /// Somebody has read it.
    public mutating func clear() { broken = [:] }

    /// What to say; nil when nothing is broken any more. One alone is called what the desk calls it (`Desk.shortNames`).
    public func notice(in all: [Instance], shortNames: [String: String] = [:]) -> (title: String, detail: String?, action: Notice.Action)? {
        let list = all.filter { broken[$0.id] != nil }
        guard let first = list.first else { return nil }
        if list.count == 1 {
            let name = shortNames[first.id] ?? first.name
            if first.fault?.needsAPK == true, first.canChangeAPK {
                return ("\(name) cần chọn lại APK", first.fault?.title, .apk(first.id))
            }
            let opened = broken[first.id] == .running
            return (opened ? "\(name) đã dừng" : "Không mở được \(name)", first.fault?.title ?? first.stage?.title, .log(first.id))
        }
        let names = Reasons.names(all)
        return (broken.values.contains(.running) ? "\(list.count) instance gặp lỗi" : "Không mở được \(list.count) instance",
                Reasons.some(list.map { names[$0.id] ?? $0.name }), .failed)
    }
}
