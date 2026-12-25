/// Which instances broke since somebody last looked: they would not open, or ended by themselves. It is told once for each
/// time, together, and an instance that is no longer in `.failed` is no longer in it.
public struct Breakdowns: Sendable {
    private var states: [String: RunState] = [:]
    /// With what each was doing before.
    private var broken: [String: RunState] = [:]

    public init() {}

    /// Answers whether there is something else to say than before. One seen for the first time is not news: it broke before
    /// this window was open.
    public mutating func see(_ all: [Instance]) -> Bool {
        let old = broken
        var now: [String: RunState] = [:]
        for i in all where !i.broken {
            now[i.id] = i.state
            if i.state != .failed {
                broken[i.id] = nil
            } else if let before = states[i.id], before != .failed, before != .stopping, before != .queued {
                // One taken out of the queue is as broken as it was before.
                broken[i.id] = before
            }
        }
        broken = broken.filter { now[$0.key] != nil }
        states = now
        return broken != old
    }

    /// Somebody has read it.
    public mutating func clear() { broken = [:] }

    /// What to say; nil when nothing is broken any more.
    public func notice(in all: [Instance]) -> (title: String, detail: String?, action: Notice.Action)? {
        let list = all.filter { broken[$0.id] != nil }
        guard let first = list.first else { return nil }
        if list.count == 1 {
            if first.fault?.needsAPK == true, first.canChangeAPK {
                return ("\(first.name) cần chọn lại APK", first.fault?.title, .apk(first.id))
            }
            let opened = broken[first.id] == .running
            return (opened ? "\(first.name) đã dừng" : "Không mở được \(first.name)", first.fault?.title, .log(first.id))
        }
        let names = Reasons.names(all)
        return (broken.values.contains(.running) ? "\(list.count) instance gặp lỗi" : "Không mở được \(list.count) instance",
                Reasons.some(list.map { names[$0.id] ?? $0.name }), .failed)
    }
}
