import AppKit
import ManagerCore
import Observation
import SwiftUI

struct SavedFilter: Identifiable, Codable, Hashable {
    var id = UUID().uuidString
    var name: String
    var query: Query
}

/// One edit of labels, as the undo manager and its notice know it.
@MainActor private final class Edit {
    let change: LabelChange, name: String

    init(_ change: LabelChange, _ name: String) { (self.change, self.name) = (change, name) }
}

/// The window's state. What an instance is comes from the backend's rows; what is laid over them here is only what the
/// rows cannot say yet: a place in the launch queue, a command on its way, a label being saved.
@MainActor @Observable
final class Store {
    private(set) var library = Library()
    private(set) var catalog = Catalog(Library())
    private(set) var visible: [Instance] = []
    private(set) var byID: [String: Instance] = [:]
    private(set) var facets = Facets()
    private(set) var scopeCounts: [Scope: Int] = [:]
    private(set) var savedCounts: [String: Int] = [:]
    private(set) var proxyUse: [String: Int] = [:]
    /// The names shown without their number, by instance (`Desk.shortNames`).
    private(set) var shortNames: [String: String] = [:]

    var query = Query() { didSet { if query != oldValue { refresh(keepingSelection: false) } } }
    /// What is in the search field after the tokens; it filters as it is typed.
    var typed = "" { didSet { if typed != oldValue { refresh(keepingSelection: false) } } }
    var scope = Scope.all { didSet { if scope != oldValue { refresh(keepingSelection: false) } } }
    var sort: ListOrder { didSet { save(sort, "sort"); refresh() } }
    var selection: Set<String> = []
    var savedFilters: [SavedFilter] {
        didSet {
            save(savedFilters, "savedFilters")
            countSaved()
        }
    }

    private(set) var queue = LaunchQueue()
    /// The queue waits for memory, not for a place.
    private(set) var isShortOfMemory = false
    let notices = NoticeCenter()
    /// Why apksim cannot be heard; nil while it can.
    private(set) var problem: String?
    /// The first list has come.
    private(set) var isReady = false
    /// Instances that would not stop, with why. The window offers to end them by force, and each stays here until it has
    /// been asked about or stops.
    private(set) var stuck: [String: String] = [:]
    /// What did not work and is still to be told, oldest first. A notice goes away by itself and is too short for the reason.
    private(set) var failures: [Failure] = []
    /// Bumped to put the insertion point in the search field.
    var focusSearch = 0
    @ObservationIgnored weak var undo: UndoManager?

    /// nil: no apksim was found.
    private(set) var backend: Backend?
    /// By instance.
    private(set) var pushes: [String: PushState] = [:]
    @ObservationIgnored private var pushTurns: [String: Int] = [:]

    @ObservationIgnored private var index = SearchIndex()
    /// The rows, as instances.
    @ObservationIgnored private var truth: [String: Instance] = [:]
    /// Commands on their way: the state to show until the row says it.
    @ObservationIgnored private var busy: [String: RunState] = [:]
    @ObservationIgnored private var refusals: [String: Refusal] = [:]
    @ObservationIgnored private var pending: [String: Labels] = [:]
    /// What the notices that offer to take something back would take back, by the notice's id.
    @ObservationIgnored private var offers: [Int: Edit] = [:]
    @ObservationIgnored private var saving: Set<String> = []
    /// Of the edits being saved now: every instance in them, and why some were refused. They are told about together.
    @ObservationIgnored private var edited: Set<String> = []
    @ObservationIgnored private var unsaved: [String: String] = [:]
    @ObservationIgnored private var stopAfterStart: Set<String> = []
    /// Waiting in the queue to be opened without a window.
    @ObservationIgnored private var startHidden: Set<String> = []
    /// What the proxy of a start does not cover was said since somebody last opened something: the queue starts in parts.
    @ObservationIgnored private var saidProxy = false
    @ObservationIgnored private var memory: [String: Int] = [:]
    @ObservationIgnored private var dataSize: [String: Double] = [:]
    @ObservationIgnored private var measuring: Set<String> = []
    /// New sizes are about to be shown.
    @ObservationIgnored private var sizesWait = false
    /// In the order they are shown, with the empty ones.
    @ObservationIgnored private var categories: [String] { didSet { save(categories, "categories") } }
    /// APKs somebody chose, newest first. The last ones are remembered.
    @ObservationIgnored private var apks: [String] { didSet { save(Array(apks.prefix(20)), "apks") } }
    /// The copy apksim made of a chosen APK, by the path that was chosen. Instances say only the copy, so this is what tells
    /// that the chosen file is an app they have.
    @ObservationIgnored private var copies: [String: String] { didSet { if copies != oldValue { save(copies, "copies") } } }
    /// The last change of each instance's APK, which nothing else that needs the instance closed may run beside.
    @ObservationIgnored private var apkWork: [String: Task<Void, Never>] = [:]
    /// Those that a backup or a restore is waiting for or copying now.
    @ObservationIgnored private var copying: Set<String> = []
    /// A copy is being made for an instance from before apksim kept any. Each is tried once, whatever its row says
    /// meanwhile, and again only when apksim refused it as open and it has closed since.
    @ObservationIgnored private var isKeeping = false
    @ObservationIgnored private var keptOnce: Set<String> = []
    @ObservationIgnored private var foundOpen: Set<String> = []
    @ObservationIgnored private(set) lazy var adder = Adder(self)

    /// What the APKs say, by path, with the name each icon is kept under.
    @ObservationIgnored private var files: [String: (AppFile, icon: String?)] = [:]
    /// What apksim's library has, the last used first.
    private(set) var kept: [KeptAPK] = []
    /// What a form offers to make instances of: the library, and the apps that are not in it.
    private(set) var picks: [Choice] = []
    /// Why there is no library to show.
    private(set) var libraryProblem: String?
    /// The library has answered, or refused: until then nothing asks for what it may say.
    private(set) var knowsLibrary = false
    /// The apps `picks` was made for.
    @ObservationIgnored private var pickedFrom: [AppInfo]?
    /// Builds of the library that the open form has, by the path of the copy. The list of apps has no others that the newest
    /// instance of their app does not have.
    @ObservationIgnored private var picked: [String] = []
    @ObservationIgnored private var readingLibrary: Task<Void, Never>?
    @ObservationIgnored private var readsLibraryAgain = false
    /// Each is asked about once, and again when somebody chooses it again.
    @ObservationIgnored private var asked: Set<String> = []
    /// What has been learnt of real devices, by the id an instance keeps.
    @ObservationIgnored private var devices: [String: DeviceProfile] { didSet { save(devices, "devices") } }
    /// Chosen in this window's forms: they have a name there before any instance has them.
    @ObservationIgnored private var chosen: Set<String> = []
    @ObservationIgnored private var askedDevices: Set<String> = []
    /// The list of devices to choose from.
    @ObservationIgnored private(set) lazy var browser = DeviceBrowser(self)
    /// Requests in a row for names and icons that failed as a whole.
    @ObservationIgnored private var unanswered = 0
    @ObservationIgnored private let settings: UserDefaults
    /// The memory the Mac has left for the next launch.
    @ObservationIgnored private let freeMB: () -> Int

    init(_ backend: Backend?, _ settings: UserDefaults = Options.defaults,
         freeMB: @escaping () -> Int = { Options.demo ? 90_000 : Memory.availableMB }) {
        func load<T: Decodable>(_ key: String) -> T? { settings.data(forKey: key).flatMap { try? JSONDecoder().decode(T.self, from: $0) } }
        self.settings = settings
        self.freeMB = freeMB
        sort = load("sort") ?? ListOrder()
        savedFilters = load("savedFilters") ?? (Options.demo ? [
            SavedFilter(name: "Galaxy đang lỗi", query: Query("device:Galaxy state:Lỗi")),
        ] : [])
        categories = load("categories") ?? (Options.demo ? SampleData.categories : [])
        apks = load("apks") ?? []
        copies = load("copies") ?? [:]
        devices = load("devices") ?? [:]
        queue.limits.reserveMB = min(queue.limits.reserveMB, Memory.totalMB / 6)
        rebuild(Set())
        connect(backend)
    }

    func connect(_ backend: Backend?) {
        self.backend = backend
        guard let backend else {
            problem = "Không tìm thấy lệnh apksim"
            return
        }
        problem = nil
        backend.watch { [weak self] heard in self?.hear(heard) }
        Task {
            // macOS holds the command back, without a word to us, while it asks whether this app may use another disk.
            try? await Task.sleep(for: .seconds(6))
            if !isReady, problem == nil {
                problem = "apksim chưa trả lời. Nếu macOS đang hỏi quyền dùng ổ đĩa hoặc thư mục, hãy cho phép rồi chờ một chút."
            }
        }
    }

    // MARK: Rows

    private func hear(_ heard: Heard) {
        switch heard {
        case .lost(let why):
            problem = "Mất kết nối với apksim, đang thử lại: \(CoreWords.said(why))"
        case .unreadable(let why):
            problem = "Có tin từ apksim không đọc được, trạng thái có thể đã cũ: \(why)"
        case .event(.snapshot(let rows)):
            problem = nil
            isReady = true
            let gone = Set(truth.keys).subtracting(rows.map(\.id))
            for id in gone { forget(id) }
            take(rows, gone)
            readLibrary()
        case .event(.changed(let row)):
            take([row])
        case .event(.deleted(let id)):
            forget(id)
            rebuild([id])
        case .event(.stats(let stats)):
            memory = stats.compactMapValues(\.memoryMB)
            rebuild(Set())
        case .event(.tick):
            // Memory another app gave back is news nobody sends.
            if !queue.waiting.isEmpty { rebuild(Set()) } else { passTime() }
        case .event(.other):
            break
        }
    }

    private func take(_ rows: [Row], _ changed: Set<String> = []) {
        var brings = false
        for row in rows {
            let old = truth[row.id], new = Instance(row)
            truth[row.id] = new
            let isOther = old.map { ($0.apk, $0.kept) != (new.apk, new.kept) } ?? false
            if new.state.isOpen || isOther && refusals[row.id]?.fault.needsAPK == true { refusals[row.id] = nil }
            if let old, !old.canDelete, new.canDelete, foundOpen.remove(row.id) != nil { keptOnce.remove(row.id) }
            if let old, old.kept == false, new.kept == true { know(new.apk, copyOf: old.apk) }
            if new.kept == true, old?.apk != new.apk, !kept.contains(where: { $0.apk == new.apk }) { brings = true }
            if !new.state.isOpen {
                memory[row.id] = nil
                stuck[row.id] = nil
                // A restore, from here or from the command line, leaves the row closed all along.
                let copied = old?.stage?.isCopying == true && new.stage?.isCopying != true
                if old == nil || old?.state.isOpen == true || copied { measure(new) }
            }
        }
        rebuild(changed.union(rows.map(\.id)))
        // The first reading may have begun before the copy was there: one more follows it then.
        if brings, knowsLibrary || readingLibrary != nil, libraryProblem == nil { readLibrary() }
    }

    private func forget(_ id: String) {
        truth[id] = nil
        (busy[id], refusals[id], pending[id], memory[id], dataSize[id], stuck[id]) = (nil, nil, nil, nil, nil, nil)
        apkWork[id] = nil
        queue.ended(id)
    }

    /// The row with what is known here laid over it.
    private func shown(_ row: Instance) -> Instance {
        var i = row
        if let labels = pending[i.id] { i.labels = labels }
        if let state = busy[i.id] {
            (i.state, i.fault) = (state, nil)
        } else if !i.state.isOpen, queue.waiting.contains(i.id) {
            (i.state, i.fault) = (.queued, nil)
        } else if let refusal = refusals[i.id], refusal.covers(i) {
            (i.state, i.fault) = (.failed, refusal.fault)
        }
        i.memoryMB = i.state.isOpen ? memory[i.id] ?? 0 : 0
        i.dataMB = dataSize[i.id] ?? 0
        return i
    }

    /// Everything the window shows, from the rows. `changed` are the instances whose words may be different.
    private func rebuild(_ changed: Set<String>) {
        launchWaiting()
        index.forget(changed)
        library.instances = truth.values.sorted { $0.id < $1.id }.map(shown)
        library.apps = apps()
        library.devices = profiles()
        let used = Set(library.instances.compactMap(\.categoryID)).subtracting(categories)
        library.categories = (categories + used.sorted()).map(ManagerCore.Category.init)
        catalog = Catalog(library)
        if pickedFrom != library.apps { listPicks() }
        libraryChanged()
        readAPKs()
        readDevices()
        keepAPKs()
    }

    /// Asks for the names and icons of the apps that are new here. They have their packages' names until the answer.
    private func readAPKs() {
        let new = library.apps.map(\.apk).filter { !asked.contains($0) }
        guard let backend, knowsLibrary, !new.isEmpty else { return }
        asked.formUnion(new)
        Task {
            guard let answers = try? await backend.inspect(new) else {
                // Asked again with the next change, a few times: an apksim from before `inspect` always refuses, and
                // the packages' names stay.
                unanswered += 1
                if unanswered < 3 { asked.subtract(new) }
                return
            }
            unanswered = 0
            guard !answers.isEmpty else { return }
            for file in answers { files[file.apk] = (file, file.icon.flatMap(Style.keep)) }
            index.forgetAll()
            rebuild(Set())
        }
    }

    /// Files that could not be read may be whole by now, and the form makes nothing of those that cannot.
    func readBrokenAppsAgain() {
        asked.subtract(library.apps.filter { $0.problem != nil }.map(\.apk))
        readAPKs()
    }

    private func apps() -> [AppInfo] {
        var found: [String: Instance] = [:]
        for i in library.instances where !i.broken {
            // The newest instance has the APK somebody used last.
            if let known = found[i.appID], (known.created ?? .distantPast) >= (i.created ?? .distantPast) { continue }
            found[i.appID] = i
        }
        let named = backend?.apps ?? [], names = Set(named.map(\.id))
        func described(_ app: AppInfo) -> AppInfo { files[app.apk].map { app.described(by: $0.0, icon: $0.icon) } ?? app }
        let used = Set(found.values.map(\.apk) + named.map(\.apk)), whole = Set(kept.filter(\.isWhole).compactMap(\.apk))
        // A chosen file is its copy once the library has that, wherever the file goes.
        var seen = used
        let chosen = (picked.filter(whole.contains) + apks.map { file in copies[file].flatMap { whole.contains($0) ? $0 : nil } ?? file })
            .filter { seen.insert(copies[$0] ?? $0).inserted }
        return chosen.map { described(AppInfo(file: $0)) } + named
            + found.values.filter { !names.contains($0.appID) }.map { described(AppInfo(package: $0.appID, apk: $0.apk)) }
            .sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
    }

    /// The form with the APKs it was given, by the ids they have now: a file is listed as its app while the app's newest
    /// instance has it, and else by its path. `files` are chosen too.
    func listed(_ spec: BatchSpec, adding files: [String] = []) -> BatchSpec {
        func build(_ apk: String) -> String { copies[apk] ?? apk }
        var now = spec
        (now.appIDs, now.apks, now.replaced) = ([], [:], [])
        for (id, chosen) in spec.appIDs.map({ ($0, spec.apks[$0]) }) + files.map({ ($0, $0) }) {
            let apk = chosen ?? catalog.apps[id]?.apk ?? id
            let app = library.apps.first { $0.apk == apk } ?? library.apps.first { build($0.apk) == build(apk) }
            let listed = app?.id ?? id
            if !now.appIDs.contains(listed) {
                now.appIDs.append(listed)
                now.apks[listed] = apk
            }
            // One from the list, whose app has another APK by now.
            if app == nil, catalog.apps[id] != nil { now.replaced.insert(id) }
        }
        return now
    }

    /// `copy` is the same app as `apk`, which somebody chose or an instance ran from.
    private func know(_ copy: String, copyOf apk: String) {
        guard copy != apk else { return }
        if let file = files[apk] { files[copy] = file }
        copies[apk] = copy
    }

    /// Adds APKs to the apps instances can be made of.
    private func addAPKs(_ paths: [String]) {
        let known = Set(library.apps.map(\.apk)), new = paths.filter { !apks.contains($0) || !known.contains(copies[$0] ?? $0) }
        asked.subtract(paths)
        apks = new + apks.filter { !new.contains($0) }
        let used = Set(library.instances.map(\.apk))
        copies = copies.filter { apks.contains($0.key) || used.contains($0.value) }
        rebuild(Set())
    }

    /// Adds the apps in what was dropped or picked; answers their files, for `listed`.
    func addApps(in files: AppFiles) async throws -> [String] {
        guard let backend else { return [] }
        let paths = try await files.targets(in: Self.sets) { try await backend.inspect($0) }
        // The file may be another build by now than the one that was copied.
        let old = await Task.detached { [copies] in
            paths.filter { path in copies[path].map { !AppFiles.same(path, $0) } ?? false }
        }.value
        for path in old { copies[path] = nil }
        addAPKs(paths)
        return paths
    }

    /// Where the parts of apps are brought together, one folder of links for each. An app that was chosen and has no instance
    /// is there only, and so are the instances of an apksim that keeps no copies, so nothing here is ever deleted.
    private static let sets = Options.demo
        ? FileManager.default.temporaryDirectory.appending(path: "apksim-manager-demo")
        : URL.applicationSupportDirectory.appending(path: "com.thuongtin.apksim.manager/sets")

    /// apksim's own list, with what is known of the real ones in it, and the catalogue's that are in use here.
    private func profiles() -> [DeviceProfile] {
        let listed = Set(DeviceProfile.all.map(\.id)), used = Set(library.instances.map(\.deviceID)).union(chosen)
        return DeviceProfile.all.map { profile in
            var profile = profile
            profile.real = devices[profile.id]?.real
            return profile
        } + (used.contains(DeviceProfile.emulator.id) ? [.emulator] : []) + devices.values.filter { used.contains($0.id) && !listed.contains($0.id) }
            .sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
    }

    func know(_ profiles: [DeviceProfile]) {
        devices.merge(profiles.map { ($0.id, $0) }) { _, new in new }
        chosen.formUnion(profiles.map(\.id))
        rebuild(Set())
    }

    /// Asks for the real devices instances have that this window has never seen, one after another and once each.
    private func readDevices() {
        let own = Set(DeviceProfile.own.map(\.id) + [DeviceProfile.emulator.id])
        let new = Set(library.instances.filter { !$0.broken }.map(\.deviceID)).subtracting(devices.keys).subtracting(askedDevices)
            .filter { !own.contains($0) && !$0.isEmpty && !$0.hasPrefix("-") }.sorted()
        guard let backend, !new.isEmpty else { return }
        askedDevices.formUnion(new)
        Task {
            var found: [DeviceProfile] = []
            for id in new {
                do {
                    found.append(try DeviceAnswer.profile(await backend.devices(["show", id, "--json"]), id: id))
                } catch DeviceSearchError.unsupported {
                    break
                } catch {
                    // A size such as 1080x2400 is nobody's device. It is shown as it is written.
                }
            }
            guard !found.isEmpty else { return }
            devices.merge(found.map { ($0.id, $0) }) { _, new in new }
            index.forgetAll()
            rebuild(Set())
        }
    }

    func shownName(_ i: Instance) -> String { shortNames[i.id] ?? i.name }

    /// The pixels of a device, to draw it in its shape; nil while nothing says.
    func screenSize(_ id: String) -> (width: Int, height: Int)? {
        catalog.devices[id].map { ($0.width, $0.height) } ?? Desk.size(of: id)
    }

    func deviceName(_ id: String) -> String {
        catalog.devices[id]?.name ?? (id == DeviceProfile.emulator.id ? DeviceProfile.emulator.name : id)
    }

    /// How much its data takes, read off the main thread. `data` is the row's own path.
    func measure(_ i: Instance) {
        guard !i.data.isEmpty, measuring.insert(i.id).inserted else { return }
        Task {
            let size = await Task.detached(priority: .utility) { Files.size(i.data) }.value
            measuring.remove(i.id)
            guard truth[i.id] != nil, dataSize[i.id] ?? 0 != size else { return }
            dataSize[i.id] = size
            // The first snapshot measures every closed one: the sizes that come together are shown together.
            guard !sizesWait else { return }
            sizesWait = true
            try? await Task.sleep(for: .milliseconds(200))
            sizesWait = false
            rebuild(Set())
        }
    }

    // MARK: Filtering

    var effectiveQuery: Query { query.adding(typed) }

    private func refresh(keepingSelection: Bool = true) {
        let context = ScopeContext(library.instances), filter = Filter(effectiveQuery, catalog)
        let inScope = library.instances.filter { scope.contains($0, context) }
        visible = sort.sorted(inScope.filter { filter.matches($0, catalog, &index) }, catalog)
        let facets = Facets(inScope, query, catalog, &index)
        if facets != self.facets { self.facets = facets }
        // A row that is filtered out must not stay selected: the next batch action would change it unseen.
        let kept = selection.intersection(visible.lazy.map(\.id))
        if kept != selection { selection = kept }
    }

    /// "Opened in the last 24 hours" loses instances with nothing happening to them.
    private func passTime() {
        let context = ScopeContext(library.instances)
        if library.instances.count(where: { Scope.recent.contains($0, context) }) != scopeCounts[.recent] { libraryChanged() }
    }

    private func libraryChanged() {
        byID = Dictionary(uniqueKeysWithValues: library.instances.map { ($0.id, $0) })
        let context = ScopeContext(library.instances)
        proxyUse = context.proxyUse
        // Set only when it differs, so a keystroke does not redraw what shows a name.
        let names = Desk.shortNames(library.instances, catalog.apps)
        if names != shortNames { shortNames = names }
        var counts: [Scope: Int] = [:]
        for scope in Scope.smartLists + [.category(nil)] + library.categories.map({ .category($0.id) }) {
            counts[scope] = library.instances.count { scope.contains($0, context) }
        }
        scopeCounts = counts
        notices.look(at: library.instances, shortNames: shortNames)
        adder.look()
        countSaved()
        refresh()
    }

    private func countSaved() {
        savedCounts = Dictionary(savedFilters.map { saved in
            let filter = Filter(saved.query, catalog)
            return (saved.id, library.instances.count { filter.matches($0, catalog, &index) })
        }) { $1 }
    }

    func commitTyped() {
        let parsed = Query(typed)
        guard !parsed.tokens.isEmpty else { return }
        query.tokens += parsed.tokens
        typed = parsed.text
    }

    func clearFilters() {
        query = Query()
        typed = ""
    }

    func saveFilter(_ query: Query, named name: String) {
        savedFilters.append(SavedFilter(name: name, query: query))
    }

    func apply(_ filter: SavedFilter) {
        scope = .all
        typed = filter.query.text
        query = Query(tokens: filter.query.tokens)
    }

    /// Selects it alone, and first lets go of what hides it.
    func reveal(_ id: String) {
        guard byID[id] != nil else { return }
        if !visible.contains(where: { $0.id == id }) {
            clearFilters()
            scope = .all
        }
        selection = [id]
    }

    /// Shows one of the sidebar's lists, whole.
    func show(_ wanted: Scope) {
        clearFilters()
        scope = wanted
    }

    /// The saved filter that is showing now.
    var activeFilter: SavedFilter? {
        let now = effectiveQuery
        return scope == .all && !now.isEmpty ? savedFilters.first { $0.query == now } : nil
    }

    // MARK: Editing

    func selected() -> [Instance] { visible.filter { selection.contains($0.id) } }

    /// Changes instances' labels in one undoable step. They show at once and are saved behind. Answers what it changed.
    @discardableResult
    private func edit(_ ids: Set<String>, _ name: String, _ change: (inout Labels) -> Void) -> Edit? {
        var after: [String: Labels] = [:]
        for i in library.instances where ids.contains(i.id) && !i.broken {
            var labels = i.labels
            change(&labels)
            after[i.id] = labels
        }
        return make(LabelChange(from: byID.mapValues(\.labels), to: after), name)
    }

    /// Makes a change in the labels as they are now, and says how to take it back.
    private func make(_ change: LabelChange, _ name: String, undoable: Bool = true) -> Edit? {
        let now = byID.filter { change.ids.contains($0.key) && !$0.value.broken }.mapValues(\.labels), after = change.made(in: now)
        let made = Edit(LabelChange(from: now, to: after), name)
        guard !made.change.isEmpty else { return nil }
        for id in made.change.ids { pending[id] = after[id] }
        withdraw { $0.change.meets(made.change) }
        if undoable {
            // The undo manager does not hold on to its target, so the closure does.
            undo?.registerUndo(withTarget: made) { [weak self, made] _ in
                MainActor.assumeIsolated { self?.reverse(made) }
            }
            undo?.setActionName(name)
        }
        rebuild(made.change.ids)
        for id in made.change.ids { savePending(id) }
        return made
    }

    /// Edit > Undo and Redo. What they do shows in the list, so they only say what they left alone.
    private func reverse(_ edit: Edit) {
        let change = edit.change.reversed, redoes = undo?.isRedoing == true
        let made = make(change, edit.name)
        if made?.change.ids != change.ids { tell(of: made, change, redoes ? "làm lại" : "hoàn tác", edit.name) }
    }

    /// Says how many instances a change was taken back in, or made in again, and why not in the others.
    private func tell(of made: Edit?, _ wanted: LabelChange, _ what: String, _ name: String) {
        let done = made?.change.ids ?? [], left = wanted.ids.subtracting(done)
        let gone = left.count { byID[$0] == nil }, unread = left.count { byID[$0]?.broken == true }
        // One whose change was never saved has nothing to take back, and is not one that was changed since.
        let newer = left.count { id in byID[id].map { !$0.broken && !wanted.isMade(id, in: $0.labels) } ?? false }
        let why = [(newer, "có thay đổi mới hơn nên giữ nguyên"), (gone, "đã bị xóa"), (unread, "không đọc được")]
            .filter { $0.0 > 0 }.map { "\($0.0) instance \($0.1)" }.joined(separator: ", ")
        notices.say(done.isEmpty ? "Không còn gì để \(what)" : "Đã \(what) \(name.lowercased()) cho \(called(done))",
                    detail: why.isEmpty ? nil : why)
    }

    /// Says what was changed, and offers to take it back.
    private func offer(_ edit: Edit, _ title: String) { offers[notices.say(title, action: .undo)] = edit }

    /// Notices that offer to take back what can no longer be go away.
    private func withdraw(_ stale: (Edit) -> Bool) {
        for (id, edit) in offers where notices.all[id] == nil || stale(edit) {
            offers[id] = nil
            notices.close(id)
        }
    }

    /// Takes back what a notice tells of. Edit > Undo then goes on with what was changed before it.
    func takeBack(_ notice: Int) {
        guard let edit = offers[notice] else { return }
        undo?.removeAllActions(withTarget: edit)
        let made = make(edit.change.reversed, edit.name, undoable: false)
        withdraw { $0 === edit }
        tell(of: made, edit.change.reversed, "hoàn tác", edit.name)
    }

    /// What a notice calls the instances of a change: the name of one, the number of several.
    private func called(_ ids: Set<String>) -> String {
        ids.count == 1 ? ids.first.flatMap { byID[$0].map(shownName) } ?? "" : "\(ids.count) instance"
    }

    /// One `set` at a time for an instance, and another when it was edited again meanwhile.
    private func savePending(_ id: String) {
        edited.insert(id)
        guard let backend, saving.insert(id).inserted else { return }
        Task {
            while let labels = pending[id] {
                do {
                    let row = try await backend.set(id, labels)
                    if pending[id] == labels { pending[id] = nil }
                    if truth[id] != nil { take([row]) }
                } catch {
                    pending[id] = nil
                    unsaved[id] = error.localizedDescription
                    withdraw { $0.change.ids.contains(id) }
                    rebuild([id])
                }
            }
            saving.remove(id)
            guard saving.isEmpty else { return }
            tell("Không lưu được thay đổi của", unsaved, of: edited.count, library.instances)
            (unsaved, edited) = ([:], [])
        }
    }

    var isSaving: Bool { !saving.isEmpty }

    func setCategory(_ ids: Set<String>, _ wanted: String?) {
        let category = wanted.map { $0.label(Labels.longestCategory) }.flatMap { $0.isEmpty ? nil : $0.name(in: library.categories.map(\.name)) ?? $0 }
        let place = category ?? "Chưa xếp"
        guard let edit = edit(ids, "Đổi category", { labels in labels.category = category }) else {
            return say("\(called(ids)) đã ở \(place) từ trước")
        }
        offer(edit, "Đã chuyển \(called(edit.change.ids)) vào \(place)")
    }

    func setTags(_ id: String, _ tags: [String]) {
        let clean = clean(tags, had: byID[id]?.tags ?? [])
        edit([id], "Đổi tag") { labels in labels.tags = Array(clean.prefix(Labels.mostTags)) }
    }

    /// As apksim keeps them, each once, also when two long ones are the same after the cut. Undo compares with what is kept.
    private func clean(_ tags: [String], had: [String] = []) -> [String] {
        library.tags(tags.map { $0.label(Labels.longestTag) }, had: had)
    }

    func rename(_ id: String, _ name: String) { edit([id], "Đổi tên") { labels in labels.name = name } }

    func setNote(_ id: String, _ note: String) {
        let clean = note.printable(lines: true).unicodeScalars
        edit([id], "Đổi ghi chú") { labels in labels.note = String(String.UnicodeScalarView(clean.prefix(Labels.longestNote))) }
    }

    func setAdb(_ ids: Set<String>, _ on: Bool) {
        edit(ids, on ? "Bật adb" : "Tắt adb") { labels in labels.adb = on }
    }

    /// Puts the adb serials of the open ones on the clipboard, one a line.
    func copySerials(_ ids: Set<String>) {
        let serials = visible.filter { ids.contains($0.id) }.compactMap(\.adbSerial)
        guard !serials.isEmpty else { return }
        NSPasteboard.general.clearContents()
        NSPasteboard.general.setString(serials.joined(separator: "\n"), forType: .string)
        say(serials.count == 1 ? "Đã chép \(serials[0])" : "Đã chép \(serials.count) serial adb")
    }

    func addTags(_ ids: Set<String>, _ tags: [String]) {
        let new = clean(tags)
        let edit = edit(ids, "Thêm tag") { labels in
            labels.tags = Array((labels.tags + new.filter { $0.name(in: labels.tags) == nil }).prefix(Labels.mostTags))
        }
        let what = new.count == 1 ? "tag \(new[0])" : "\(new.count) tag"
        guard let edit else { return say("\(called(ids)) không có gì đổi: đã có \(what) hoặc đủ \(Labels.mostTags) tag") }
        offer(edit, "Đã thêm \(what) cho \(called(edit.change.ids))")
    }

    func addCategory(_ wanted: String) -> String? {
        let base = wanted.label(Labels.longestCategory), names = library.categories.map(\.name)
        if base.namesNoCategory {
            tell(Failure(title: "Không tạo được category \(base)", why: Self.noneIsNoName))
            return nil
        }
        var name = base, n = 2
        while name.name(in: names) != nil { (name, n) = ("\(base) \(n)", n + 1) }
        categories.append(name)
        rebuild(Set())
        return name
    }

    private static let noneIsNoName = "\"Chưa xếp\" là chỗ của instance chưa có category, không đặt làm tên được."

    func renameCategory(_ old: String, _ wanted: String) {
        let name = wanted.label(Labels.longestCategory)
        guard !name.isEmpty, name != old else { return }
        if name.namesNoCategory {
            tell(Failure(title: "Không đổi được tên category \(old)", why: Self.noneIsNoName))
            return
        }
        if let other = name.name(in: library.categories.map(\.name).filter { $0 != old }) {
            tell(Failure(title: "Không đổi được tên category \(old)", why: "Đã có category \(other)."))
            return
        }
        categories = library.categories.map { $0.name == old ? name : $0.name }
        if scope == .category(old) { scope = .category(name) }
        let inside = Set(library.instances.filter { $0.categoryID == old }.map(\.id))
        edit(inside, "Đổi tên category") { labels in labels.category = name }
        rebuild(inside)
    }

    func moveCategories(from: IndexSet, to: Int) {
        var names = library.categories.map(\.name)
        names.move(fromOffsets: from, toOffset: to)
        categories = names
        rebuild(Set())
    }

    /// Its instances go back to "Chưa xếp".
    func deleteCategory(_ name: String) {
        categories.removeAll { $0 == name }
        if scope == .category(name) { scope = .all }
        let inside = Set(library.instances.filter { $0.categoryID == name }.map(\.id))
        edit(inside, "Xóa category") { labels in labels.category = nil }
        rebuild(inside)
    }

    // MARK: The library of APKs

    /// Asks apksim for it. Once more after that when it is asked for meanwhile: what the first answer has may be older.
    func readLibrary() {
        guard let backend else { return }
        guard readingLibrary == nil else {
            readsLibraryAgain = true
            return
        }
        readingLibrary = Task {
            do {
                let answer = try await backend.apks().apks
                (libraryProblem, unanswered) = (nil, 0)
                for one in answer { if let file = one.described { files[file.apk] = (file, one.icon) } }
                asked.formUnion(answer.compactMap(\.described?.apk))
                if kept != answer { kept = answer }
            } catch {
                // An apksim from before it does not know the word, and works as it did.
                let isOld = (error as? Refused)?.why.contains("invalid choice: 'apks'") == true
                libraryProblem = isOld ? "Bản apksim này chưa có kho APK, hãy cập nhật apksim" : error.localizedDescription
                if isOld { kept = [] }
            }
            (knowsLibrary, readingLibrary) = (true, nil)
            index.forgetAll()
            rebuild(Set())
            listPicks()
            if readsLibraryAgain {
                readsLibraryAgain = false
                readLibrary()
            }
        }
    }

    private func listPicks() {
        pickedFrom = library.apps
        let now = KeptAPK.choices(kept, library.apps, catalog.choices[.app] ?? [], copies: copies) {
            "\(Format.megabytes($0.megabytes)), \(Format.ago($0.lastUsed))"
        }
        if picks != now { picks = now }
    }

    /// The builds of the library among these.
    func builds(in ids: [String]) -> [String] {
        let whole = Set(kept.filter(\.isWhole).compactMap(\.apk))
        return ids.filter(whole.contains)
    }

    /// The path of what `picks` has under this id.
    func file(ofPick id: String) -> String { catalog.apps[id]?.apk ?? id }

    /// Lists these builds among the apps, for the form that has them.
    func pick(_ builds: [String]) {
        picked += builds.filter { !picked.contains($0) }
        rebuild(Set())
    }

    /// The form is closed.
    func forgetPicks() {
        guard !picked.isEmpty else { return }
        picked = []
        rebuild(Set())
    }

    /// The instances that run from each copy, by its path.
    var usersOfAPKs: [String: [Instance]] { Dictionary(grouping: library.instances.filter { !$0.broken }, by: \.apk) }

    /// Puts the apps in these files into the library. Answers their ids there, and what became of them.
    func addToLibrary(_ files: AppFiles) async -> (ids: Set<String>, said: String, isWrong: Bool) {
        guard let backend else { return ([], problem ?? "", true) }
        do {
            let paths = try await files.targets(in: Self.sets) { try await backend.inspect($0) }
            let outcomes = try await backend.addAPKs(paths)
            let made = outcomes.filter(\.ok), refused = outcomes.filter { !$0.ok }
            readLibrary()
            await libraryRead()
            let new = made.count { $0.new != false }, old = made.count - new
            let said = [new > 0 ? "Đã thêm \(new) APK" : nil, old > 0 ? "\(old) APK đã có sẵn" : nil].compactMap(\.self).joined(separator: ", ")
            let why = refused.map { "\(URL(filePath: $0.apk).lastPathComponent): \(CoreWords.said($0.error ?? "").replacing(" \($0.apk)", with: ""))" }
            return (Set(made.compactMap(\.id)), (said.isEmpty ? why : [said] + why).joined(separator: ". "), !refused.isEmpty)
        } catch {
            return ([], error.localizedDescription, true)
        }
    }

    /// Deletes these from the library, for somebody who has been asked. apksim leaves those that instances have.
    func deleteFromLibrary(_ ids: Set<String>) async -> (said: String, isWrong: Bool) {
        guard let backend else { return (problem ?? "", true) }
        let names = Dictionary(kept.map { ($0.id, $0.title) }) { first, _ in first }
        do {
            let outcomes = try await backend.deleteAPKs(ids.sorted()), refused = outcomes.filter { !$0.ok }
            // Nor does a form offer the files they came from any more.
            let gone = Set(outcomes.filter(\.ok).map(\.apk)), paths = Set(kept.filter { gone.contains($0.id) }.compactMap(\.apk))
            apks.removeAll { paths.contains(copies[$0] ?? $0) }
            readLibrary()
            await libraryRead()
            guard !refused.isEmpty else { return ("Đã xóa \(outcomes.count) APK", false) }
            return (refused.map { "\(names[$0.apk] ?? $0.apk): \(CoreWords.said($0.error ?? ""))" }.joined(separator: ". "), true)
        } catch {
            return (error.localizedDescription, true)
        }
    }

    /// Waits until what was asked for last is here.
    private func libraryRead() async { while let reading = readingLibrary { await reading.value } }

    // MARK: Creating and deleting

    var canSaveFilter: Bool { !effectiveQuery.isEmpty && activeFilter == nil }

    /// Creates what the form says; answers why not. One app's instances are made while the form waits, all of them or none.
    /// Several apps are added one after another, and `adder` says how far it is.
    func create(_ spec: BatchSpec, start: Bool) async -> String? {
        let spec = listed(spec)
        let plan = BatchPlan(spec, library, reserved: adder.reserved)
        guard backend != nil else { return problem }
        guard plan.canCreate else { return "Còn dòng chưa tạo được" }
        let batches = plan.batches(spec, library)
        guard batches.count == 1 else {
            adder.add(batches, opens: start)
            return nil
        }
        do {
            let ids = Set(try await createInstances(batches[0].instances))
            showNew(ids)
            say("Đã tạo \(called(ids))")
            if start { self.start(ids) }
            return nil
        } catch {
            return error.localizedDescription
        }
    }

    /// Answers their ids.
    func createInstances(_ new: [NewInstance]) async throws -> [String] {
        guard let backend else { throw Refused(why: problem ?? "") }
        let rows = try await backend.create(new)
        for (one, row) in zip(new, rows) { if let copy = row.details?.app.apk { know(copy, copyOf: one.apk) } }
        take(rows)
        return rows.map(\.id)
    }

    /// Selects those just made, with nothing that hides them.
    func showNew(_ ids: Set<String>) {
        show(.all)
        selection = ids
    }

    // MARK: The APK

    /// Runs what changes an instance's APK, after what is doing so already. What would open, delete or copy the instance
    /// waits for it (`apksReady`): apksim refuses one that is busy.
    private func onAPK(of id: String, _ run: @escaping @MainActor () async -> Void) {
        let before = apkWork[id]
        apkWork[id] = Task {
            await before?.value
            await run()
        }
    }

    private func apksReady(_ ids: [String]) async {
        for id in ids { await apkWork[id]?.value }
    }

    /// Has the closed instances from before apksim kept APKs run from copies, one after another, while their files are
    /// still there. One whose file is gone already says so.
    private func keepAPKs() {
        guard let backend, !isKeeping, let i = library.instances.first(where: {
            $0.kept == false && $0.canChangeAPK && $0.state != .queued && !keptOnce.contains($0.id) && !copying.contains($0.id)
        }) else { return }
        isKeeping = true
        keptOnce.insert(i.id)
        onAPK(of: i.id) { [self] in
            defer {
                isKeeping = false
                rebuild([i.id])
            }
            // Somebody may have given it another APK while this waited.
            guard let now = truth[i.id], now.kept == false else { return }
            do {
                let row = try await backend.setAPK(i.id, now.apk)
                if truth[i.id] != nil { take([row]) }
            } catch let refused as Refused {
                if refused.code == "open" { foundOpen.insert(i.id) }
                // No room for it, say: it runs from its file as before, and apksim tries again whenever it opens.
                let refusal = Refusal(refused.why, code: refused.code, opened: truth[i.id]?.lastOpened)
                if truth[i.id] != nil, refusal.fault.needsAPK { refusals[i.id] = refusal }
            } catch {}
        }
    }

    /// Has a closed instance run from another APK of its app, one it lost or a newer one. Its data stays.
    func changeAPK(_ id: String, _ files: AppFiles) {
        guard let backend, let i = byID[id], i.canChangeAPK else { return }
        let notice = notices.say("Đang đổi APK của \(shownName(i))", .busy)
        onAPK(of: id) { [self] in
            do {
                let found = try await files.targets(in: Self.sets) { try await backend.inspect($0) }
                guard found.count == 1 else { throw Refused(why: "Chọn một file APK, hoặc các phần của cùng một app.") }
                let row = try await backend.setAPK(id, found[0])
                if let copy = row.details?.app.apk { know(copy, copyOf: found[0]) }
                // The same APK again has the same place, so nothing else says that it is back.
                if refusals[id]?.fault.needsAPK == true { refusals[id] = nil }
                if truth[id] != nil { take([row]) }
                notices.close(notice)
                say("Đã đổi APK của \(shownName(i))")
            } catch {
                notices.close(notice)
                let why = (error as? Refused).map { CoreWords.said($0.why, of: id) } ?? error.localizedDescription
                tell(Failure(title: "Không đổi được APK của \(shownName(i))", why: why))
            }
        }
    }

    /// Has a closed instance be another device. Its data and identity stay, which whoever chose was told.
    func changeDevice(_ id: String, _ device: String) {
        guard let backend, let i = byID[id], i.canChangeDevice, i.deviceID != device else { return }
        // After its APK work, and a launch waits for this as it does for that.
        onAPK(of: id) { [self] in
            do {
                let row = try await backend.setDevice(id, device)
                if truth[id] != nil { take([row]) }
                say("Đã đổi kiểu máy của \(shownName(i))")
            } catch {
                let why = (error as? Refused).map { CoreWords.said($0.why, of: id) } ?? error.localizedDescription
                tell(Failure(title: "Không đổi được kiểu máy của \(shownName(i))", why: why))
            }
        }
    }

    /// Copies the data of each closed one (an Android emulator's whole device), in place of the backup it had.
    func backUp(_ ids: Set<String>) {
        copy(ids.filter { byID[$0]?.canBackUp == true }.sorted(), "Đang sao lưu", "Đã sao lưu", "Không sao lưu được") {
            try await $0.backup($1)
        }
    }

    /// Puts its backup in its place. The caller has asked first.
    func restore(_ id: String) {
        guard byID[id]?.canRestore == true else { return }
        copy([id], "Đang khôi phục", "Đã khôi phục", "Không khôi phục được") { try await $0.restore($1) }
    }

    private func copy(_ ids: [String], _ now: String, _ done: String, _ failed: String,
                      _ run: @escaping @MainActor (Backend, [String]) async throws -> [Outcome]) {
        guard let backend, !ids.isEmpty else { return }
        let all = library.instances
        let noun = Instance.noun(ids.compactMap { byID[$0] })
        let notice = notices.say("\(now) \(ids.count) \(noun)", .busy)
        copying.formUnion(ids)
        Task {
            await apksReady(ids)
            let refused = await whyRefused(ids) { try await run(backend, ids) }
            copying.subtract(ids)
            await reload(ids)
            for id in ids { truth[id].map(measure) }  // one that was over between two readings showed no stage
            notices.close(notice)
            if refused.count < ids.count { say("\(done) \(ids.count - refused.count) \(noun)") }
            tell(failed, refused, of: ids.count, all)
        }
    }

    /// Why a command for all of these did not do it for some, by id. One it says nothing of was not done.
    private func whyRefused(_ ids: [String], _ run: () async throws -> [Outcome]) async -> [String: String] {
        do {
            var refused = Dictionary(uniqueKeysWithValues: ids.map { ($0, "") })
            for outcome in try await run() where refused[outcome.id] != nil { refused[outcome.id] = outcome.ok ? nil : outcome.error ?? "" }
            return refused
        } catch {
            return Dictionary(uniqueKeysWithValues: ids.map { ($0, error.localizedDescription) })
        }
    }

    /// `all`: the instances as they were called when it was asked for.
    private func tell(_ verb: String, _ refused: [String: String], of count: Int, _ all: [Instance]) {
        if !refused.isEmpty { tell(Failure(verb, refused, of: count, in: all)) }
    }

    func tell(_ failure: Failure) { failures.append(failure) }

    /// Once more, before the ones that wait.
    func tellAgain(_ failure: Failure) { failures.insert(failure, at: 0) }

    /// The oldest that is still to be told, for the box that tells it.
    func nextFailure() -> Failure? { failures.isEmpty ? nil : failures.removeFirst() }

    /// The caller has asked first. Open ones are left alone, here and by apksim.
    func delete(_ ids: Set<String>) {
        let ids = library.instances.filter { ids.contains($0.id) && $0.canDelete }.map(\.id)
        guard let backend, !ids.isEmpty else { return }
        let all = library.instances
        for id in ids { busy[id] = .stopping }
        let notice = notices.say("Đang xóa \(ids.count) instance", .busy)
        rebuild(Set())
        Task {
            await apksReady(ids)
            let refused = await whyRefused(ids) { try await backend.delete(ids) }
            for id in ids where refused[id] == nil { forget(id) }
            await reload(ids.filter { refused[$0] != nil })
            notices.close(notice)
            if refused.count < ids.count { say("Đã xóa \(ids.count - refused.count) instance") }
            tell("Không xóa được", refused, of: ids.count, all)
        }
    }

    // MARK: Running

    /// Puts them in the queue. One with a proxy never gets in: apksim cannot use a proxy yet, and opening it would use
    /// this Mac's own connection. apksim refuses it too.
    func start(_ ids: Set<String>, hidden: Bool = false) {
        let order = visible.map(\.id).filter(ids.contains), rest = ids.subtracting(order).sorted()
        let wanted = (order + rest).compactMap { byID[$0] }
        for i in wanted where i.canOpen {
            refusals[i.id] = nil
            if hidden { startHidden.insert(i.id) } else { startHidden.remove(i.id) }
        }
        saidProxy = false
        queue.enqueue(wanted.filter(\.canOpen).map(\.id))
        let blocked = Set(wanted.filter { $0.blocked && !$0.state.isOpen }.map(\.id))
        if !blocked.isEmpty {
            notices.say("Không mở được \(called(blocked))", .error, detail: "Có proxy, mà apksim chưa hỗ trợ proxy")
        }
        rebuild(Set())
    }

    /// Hands what the queue lets go to apksim, in one command (one more for those without a window), which opens them one
    /// after another.
    private func launchWaiting() {
        queue.adopt(starting: Set(truth.values.filter { $0.state == .starting }.map(\.id)),
                    running: Set(truth.values.filter { $0.state == .running || $0.state == .stopping }.map(\.id)),
                    launching: Set(busy.filter { $0.value == .starting }.keys))
        queue.emulators = Set(truth.values.filter(\.isEmulator).map(\.id))
        guard let backend, !queue.waiting.isEmpty else {
            isShortOfMemory = false
            return
        }
        let ids = queue.next(freeMB: freeMB())
        isShortOfMemory = !queue.waiting.isEmpty && queue.starting.count < queue.limits.startingAtOnce
            && queue.starting.count + queue.running.count < queue.limits.running
        guard !ids.isEmpty else { return }
        for id in ids { busy[id] = .starting }
        let opened = truth.compactMapValues(\.lastOpened)
        Task {
            @MainActor func refuse(_ id: String, _ why: String, _ code: String? = nil) {
                refusals[id] = Refusal(why, code: code, opened: opened[id])
            }
            await apksReady(ids)
            let quiet = ids.filter(startHidden.contains)
            startHidden.subtract(ids)
            for (group, hidden) in [(ids.filter { !quiet.contains($0) }, false), (quiet, true)] where !group.isEmpty {
                do {
                    let outcomes = try await backend.start(group, hidden: hidden)
                    for outcome in outcomes where !outcome.ok { refuse(outcome.id, outcome.error ?? "", outcome.code) }
                    if !saidProxy, outcomes.contains(where: { $0.ok && $0.browserProxy == true }) {
                        saidProxy = true
                        notices.say("Đã mở với proxy cho trình duyệt và WebView", detail: "Kết nối riêng của app không qua proxy này")
                    }
                } catch {
                    for id in group { refuse(id, error.localizedDescription) }
                }
            }
            await reload(ids)
            let unwanted = stopAfterStart.intersection(ids)
            stopAfterStart.subtract(unwanted)
            if !unwanted.isEmpty { stop(unwanted) }
        }
    }

    func stop(_ ids: Set<String>, force: Bool = false) {
        guard let backend else { return }
        var now: [String] = []
        for id in ids {
            guard let i = byID[id] else { continue }
            if i.state == .queued {
                queue.ended(id)
            } else if busy[id] == .starting {
                stopAfterStart.insert(id)
            } else if i.canStop || force {
                now.append(id)
                busy[id] = .stopping
            }
            stuck[id] = nil
        }
        rebuild(Set())
        guard !now.isEmpty else { return }
        Task { [now] in
            let refused = await whyRefused(now) { try await backend.stop(now, force: force) }
            await reload(now)
            for (id, why) in refused where truth[id]?.state.isOpen == true { stuck[id] = why }
        }
    }

    /// Puts pictures and videos in an instance's storage. What goes wrong is also said in a notice, which stays and has
    /// room for why.
    func push(_ files: [URL], to id: String) {
        guard let backend, let i = byID[id], !files.isEmpty else { return }
        let turn = (pushTurns[id] ?? 0) + 1, name = shownName(i)
        pushTurns[id] = turn
        pushes[id] = .sending
        Task {
            var state: PushState
            do {
                let rows = try await backend.push(id, files.map(\.path))
                state = PushState(rows)
                for row in rows where !row.ok {
                    notices.say("\(name): \(URL(filePath: row.file).lastPathComponent): \(CoreWords.said(row.error ?? "", of: id))", .error)
                }
            } catch {
                let why = CoreWords.said((error as? Refused)?.why ?? error.localizedDescription, of: id)
                state = .failed(why)
                notices.say("\(name): \(why)", .error)
            }
            AccessibilityNotification.Announcement("\(name): \(state.text)").post()
            guard pushTurns[id] == turn else { return }
            pushes[id] = state
            try? await Task.sleep(for: .seconds(8))
            if pushTurns[id] == turn { pushes[id] = nil }
        }
    }

    /// The box about forcing these was answered, whatever the answer. Ones that got stuck since are still to be asked about.
    func answered(_ question: Question) {
        for i in question.going { stuck[i.id] = nil }
    }

    /// Asks for the rows a command has just changed, so its answer shows without waiting for the next event.
    private func reload(_ ids: [String]) async {
        var rows: [Row] = []
        if !ids.isEmpty { rows = (try? await backend?.list(ids)) ?? [] }
        for id in ids { busy[id] = nil }
        take(rows, Set(ids))
    }

    func showWindow(_ id: String) {
        if let i = byID[id], i.isEmulator { return showEmulator(i) }
        guard let backend, let port = byID[id]?.controlPort else { return }
        Task {
            do { try await backend.showWindow(port: port) } catch { noWindow(id, error.localizedDescription) }
        }
    }

    /// An emulator has no control port: its window is brought forward as any other app's.
    private func showEmulator(_ i: Instance) {
        guard i.windowed else { return noWindow(i.id, "Nó đang chạy ẩn. Dừng rồi bấm Mở để có cửa sổ.") }
        guard let app = i.pid.flatMap({ NSRunningApplication(processIdentifier: pid_t($0)) }) else {
            return noWindow(i.id, "Không thấy tiến trình của nó.")
        }
        app.unhide()
        NSApp.yieldActivation(to: app)
        app.activate()
    }

    private func noWindow(_ id: String, _ why: String) {
        tell(Failure(title: "Không hiện được cửa sổ của \(byID[id].map(shownName) ?? id)", why: why))
    }

    /// What a double-click does: the window of an open one, and a closed one opens.
    func open(_ id: String) {
        guard let i = byID[id] else { return }
        if i.state == .running { showWindow(id) } else { start([id]) }
    }

    func queuePosition(_ id: String) -> Int? { queue.waiting.firstIndex(of: id).map { $0 + 1 } }

    func say(_ message: String) { notices.say(message) }

    // MARK: Remembered between launches

    private func save(_ value: some Encodable, _ key: String) {
        settings.set(try? JSONEncoder().encode(value), forKey: key)
    }
}
