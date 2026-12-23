/// Decides which instances start now. Ids go in with `enqueue` and out of `next`; the caller does the launching.
/// The default limits come from the measurements in docs/design.md.
public struct LaunchQueue: Sendable {
    public struct Limits: Hashable, Codable, Sendable {
        /// Launches that have not drawn a first frame yet.
        public var startingAtOnce = 4
        public var running = 40
        /// Budgeted per instance: an empty app with a window takes about 113 MB, a real one several times that.
        public var perInstanceMB = 400
        /// An Android emulator: 4 GB for its Android at most, and its own process.
        public var perEmulatorMB = 4500
        /// Never handed out: what the rest of the Mac keeps.
        public var reserveMB = 16_000

        public init() {}
    }

    public var limits = Limits()
    /// The ids that are Android emulators.
    public var emulators: Set<String> = []
    public private(set) var waiting: [String] = []
    public private(set) var starting: Set<String> = []
    public private(set) var running: Set<String> = []

    public init(running: Set<String> = []) { self.running = running }

    public mutating func enqueue(_ ids: some Sequence<String>) {
        for id in ids where !waiting.contains(id) && !starting.contains(id) && !running.contains(id) { waiting.append(id) }
    }

    private func cost(_ id: String) -> Int { emulators.contains(id) ? limits.perEmulatorMB : limits.perInstanceMB }

    /// The ids to launch now, in the order they were asked for; an emulator there is no memory for lets the smaller ones
    /// behind it go first. `freeMB` is what macOS reports as available.
    public mutating func next(freeMB: Int) -> [String] {
        // The starting ones have not taken their memory yet.
        var free = freeMB - limits.reserveMB - starting.reduce(0) { $0 + cost($1) }
        var places = min(limits.startingAtOnce - starting.count, limits.running - starting.count - running.count)
        var go: [String] = []
        for id in waiting {
            guard places > 0, free >= limits.perInstanceMB else { break }
            guard cost(id) <= free else { continue }
            (free, places) = (free - cost(id), places - 1)
            go.append(id)
        }
        waiting.removeAll(where: go.contains)
        starting.formUnion(go)
        return go
    }

    /// What apksim says is open, whoever opened it. Instances a manager before this one started are found here, and ones
    /// that ended while nobody watched are let go. `launching` are the ones being started that apksim may not show yet.
    public mutating func adopt(starting opening: Set<String>, running open: Set<String>, launching: Set<String> = []) {
        running = open
        starting = opening.union(starting.intersection(launching)).subtracting(open)
        waiting.removeAll { running.contains($0) || starting.contains($0) }
    }

    /// The first frame was drawn.
    public mutating func started(_ id: String) {
        if starting.remove(id) != nil { running.insert(id) }
    }

    /// Stopped, failed, or taken out of the queue.
    public mutating func ended(_ id: String) {
        starting.remove(id)
        running.remove(id)
        waiting.removeAll { $0 == id }
    }
}
