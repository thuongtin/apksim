import Foundation
import ManagerCore
import Observation

/// Adds several apps one after another, so that one apksim refuses leaves the others alone. The window goes on being used
/// meanwhile, and `job` says how far it is.
@MainActor @Observable
final class Adder {
    private(set) var job: AddJob? {
        // Its card may go from under the pointer, which then does not leave it.
        didSet { if job == nil { store?.notices.isHeld = false } }
    }

    @ObservationIgnored private weak var store: Store?
    /// What to create for each entry of the job.
    @ObservationIgnored private var batches: [AppBatch] = []
    @ObservationIgnored private var isRunning = false
    /// It has been said that the job is over.
    @ObservationIgnored private var isTold = false

    /// What the window showed when the apps were added.
    private struct Place: Equatable {
        let scope: Scope, query: Query, selection: Set<String>

        @MainActor init(_ store: Store) { (scope, query, selection) = (store.scope, store.effectiveQuery, store.selection) }
    }

    init(_ store: Store) { self.store = store }

    /// Names that instances still to be made have.
    var reserved: [String] {
        guard let job else { return [] }
        return zip(job.entries, batches).filter(\.0.isLeft).flatMap { $0.1.instances.map(\.name) }
    }

    /// How many apps are still to be added.
    var left: Int { job?.left ?? 0 }

    func add(_ new: [AppBatch], opens: Bool) {
        if job?.isOver != false { (job, batches) = (AddJob(), []) }
        isTold = false
        job!.add(new.map(\.app.name), opens: opens)
        batches += new
        store?.notices.announce(job!.title)
        guard !isRunning else { return }
        isRunning = true
        Task { await run() }
    }

    private func run() async {
        defer { isRunning = false }
        guard let store else { return }
        let place = Place(store), first = job?.entries.first { $0.phase == .waiting }?.id ?? 0
        var made: Set<String> = []
        while let n = job?.next() {
            do {
                let ids = try await store.createInstances(batches[n].instances)
                made.formUnion(ids)
                // Before the entry says it is made, so that those that wait to open are in the queue by then.
                if job!.entries[n].opens { store.start(Set(ids)) }
                job!.made(n, ids)
            } catch {
                job!.failed(n, error.localizedDescription)
            }
            look()
        }
        // Somebody who went on to something else meanwhile is not taken away from it.
        if !made.isEmpty, Place(store) == place { store.showNew(made) }
        if let failure = job?.failure(from: first) { store.tell(failure) }
    }

    /// What has not begun does not begin. Nothing that was made is deleted.
    func cancel() {
        guard let store, job?.isOver == false else { return }
        job!.cancel()
        store.stop(Set(job!.opening).filter { store.byID[$0]?.state == .queued })
        look()
    }

    func close() {
        if job?.isOver == true { (job, batches) = (nil, []) }
    }

    /// Follows the instances. When all is well the card makes way for a line that goes by itself, and else it stays until it
    /// is closed, and says how they are.
    func look() {
        guard let store, var now = job else { return }
        now.see { store.byID[$0] }
        if now.entries != job!.entries { job = now }
        guard now.isOver, !isTold else { return }
        isTold = true
        if now.isWhole {
            close()
            store.notices.say(now.title)
        } else {
            store.notices.announce(now.title)
        }
    }
}
