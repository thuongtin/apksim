import ManagerCore
import Observation

/// What the list of devices shows: one search at a time, a page at a time. The catalogue itself stays in apksim.
@MainActor @Observable
final class DeviceBrowser {
    var search = DeviceSearch() { didSet { if search != oldValue { look(after: .milliseconds(250)) } } }
    /// Those of the search before stay until the new ones are here.
    private(set) var results = DeviceResults()
    /// Whether they answer `search`: a key pressed before that must not choose among those of the search before.
    var isCurrent: Bool { answered == search }
    private(set) var brands: [Choice] = []
    private(set) var isLooking = false
    private(set) var isUpdating = false
    private(set) var failure: String?
    /// This apksim has no catalogue: the list is the one from before it, and only the text filters.
    private(set) var isOld = false

    private var answered: DeviceSearch?
    @ObservationIgnored private weak var store: Store?
    @ObservationIgnored private var looking: Task<Void, Never>?

    init(_ store: Store) { self.store = store }

    /// A form opens on the whole list, and asks again what an updated apksim may have by now.
    func open() {
        isOld = false
        search = DeviceSearch()
        look()
        if brands.isEmpty { readBrands() }
    }

    func look(after pause: Duration = .zero) {
        looking?.cancel()
        // From now on, so that a page of the search before is not asked for during the pause.
        isLooking = true
        looking = Task {
            try? await Task.sleep(for: pause)
            guard !Task.isCancelled else { return }
            if isOld {
                (results, answered, isLooking) = (DeviceResults(own: search.own(DeviceProfile.all)), search, false)
            } else {
                await read(DeviceResults(own: search.own(DeviceProfile.own)))
            }
        }
    }

    /// The next page, when the end of the list comes into view.
    func more() {
        guard !isLooking, failure == nil, results.next != nil else { return }
        // Before the task runs: several lines come into view at once, and each asks.
        isLooking = true
        looking = Task { await read(results) }
    }

    private func read(_ before: DeviceResults) async {
        guard let backend = store?.backend, let offset = before.next else { return isLooking = false }
        let search = search
        (isLooking, failure) = (true, nil)
        var next = before
        do {
            next.add(try DeviceAnswer.page(await backend.devices(search.arguments(offset: offset))))
            guard !Task.isCancelled else { return }
            (results, answered) = (next, search)
        } catch DeviceSearchError.unsupported {
            guard !Task.isCancelled else { return }
            isOld = true
            // The filters are the catalogue's: with one on, the old list would be empty.
            var plain = DeviceSearch()
            plain.text = search.text
            (results, answered) = (DeviceResults(own: plain.own(DeviceProfile.all)), plain)
            self.search = plain
        } catch {
            // A newer search stopped this one, and is what is being waited for now.
            guard !Task.isCancelled else { return }
            failure = error.localizedDescription
        }
        isLooking = false
    }

    private func readBrands() {
        guard let backend = store?.backend else { return }
        Task {
            guard let all = try? DeviceAnswer.brands(await backend.devices(["stats", "--json"])) else { return }
            brands = all.map { Choice(id: $0.brand, title: $0.brand, detail: "\($0.devices) máy") }
        }
    }

    /// Fetches Google's list of model codes: only when somebody asks for it. It goes on when the form is closed.
    func update() {
        guard let backend = store?.backend, !isUpdating else { return }
        (isUpdating, failure) = (true, nil)
        Task {
            defer { isUpdating = false }
            do {
                try DeviceAnswer.done(await backend.devices(["update"]))
                look()
            } catch {
                failure = "Không tải được danh sách mã model: \(error.localizedDescription)"
            }
        }
    }
}
