import AppKit
import ManagerCore
import Observation
import SwiftUI
import UniformTypeIdentifiers

/// How the window is arranged, kept between launches.
@MainActor @Observable
final class Interface {
    /// What the window's screen shows. A window may be wider than a screen on its side, and a sheet may not.
    var screenWidth: CGFloat?
    /// The desk with the apps' screens, or the sidebar with the table or grid for looking after many.
    enum Mode: String { case desk, manage }
    enum ViewMode: String { case table, grid }
    /// Giving instances a category or tags. They are those it was opened for: the selection may move under the sheet, as it
    /// does when apps that were being added are there.
    struct Assign: Identifiable {
        let key: Key
        let ids: Set<String>

        var id: Key { key }

        /// Those of them that are still there.
        @MainActor func left(_ store: Store) -> Set<String> { ids.filter { store.byID[$0]?.broken == false } }

        @MainActor func apply(_ values: [String], _ store: Store) {
            let ids = left(store)
            guard !ids.isEmpty, let first = values.first else { return }
            if key == .category { store.setCategory(ids, first == Catalog.none ? nil : first) } else { store.addTags(ids, values) }
        }
    }
    enum DetailTab: String, CaseIterable {
        case overview, device, proxy, snapshots, log

        var title: String {
            switch self {
            case .overview: "Tổng quan"
            case .device: "Thiết bị"
            case .proxy: "Proxy"
            case .snapshots: "Sao lưu"
            case .log: "Log"
            }
        }
    }
    /// What can be folded away, in the sidebar and in the details.
    enum Section: String { case saved, categories, attention, open, machine, actions, facts, chosen }

    private(set) var mode: Mode { didSet { defaults.set(mode.rawValue, forKey: "mode") } }
    var viewMode: ViewMode { didSet { defaults.set(viewMode.rawValue, forKey: "viewMode") } }
    var tab: DetailTab { didSet { defaults.set(tab.rawValue, forKey: "detailTab") } }
    var showsDetail: Bool { didSet { defaults.set(showsDetail, forKey: "showsDetail") } }
    var showsSidebar: Bool { didSet { defaults.set(showsSidebar, forKey: "showsSidebar") } }
    var closed: Set<String> { didSet { defaults.set(closed.sorted(), forKey: "closedSections") } }
    var dismissed: Dismissals { didSet { defaults.set(dismissed.marks, forKey: "dismissedFailures") } }

    var showsPalette = false
    var creating = false
    /// The files the form for new instances opens with.
    var dropped: [URL] = []
    /// The builds of the library it opens with, by path.
    var picked: [String] = []
    var showsLibrary = false
    /// The filter that is being given a name to save it under, as it was when that was asked for.
    var naming: Query?
    var assigning: Assign?
    /// The instance that another device is being chosen for.
    var changingDevice: Instance?
    var renamingCategory: String?
    /// Asked about before they are deleted.
    var deleting: Question?
    /// Asked about before a new backup takes the place of one they have.
    var backingUp: Question?
    /// Asked about before its backup takes its place.
    var restoring: Question?
    /// Asked about before they are ended by force.
    var forcing: Question?
    /// What did not work, until it has been read.
    var telling: Failure?
    /// Where "Sao chép" in a box puts its text. A test has its own, not the user's clipboard.
    @ObservationIgnored var pasteboard = NSPasteboard.general
    /// Asked whether to quit while apps are still being added (`Leaving`).
    var isLeaving = false
    /// A box of these is open, so another one waits.
    var isAsking: Bool {
        naming != nil || deleting != nil || backingUp != nil || restoring != nil || forcing != nil || telling != nil || isLeaving
    }

    /// The table or the grid that is shown.
    @ObservationIgnored weak var list: NSView?

    @ObservationIgnored private let defaults = Options.defaults

    init() {
        mode = Mode(rawValue: defaults.string(forKey: "mode") ?? "") ?? .desk
        viewMode = ViewMode(rawValue: defaults.string(forKey: "viewMode") ?? "") ?? .table
        tab = DetailTab(rawValue: defaults.string(forKey: "detailTab") ?? "") ?? .overview
        showsDetail = defaults.object(forKey: "showsDetail") as? Bool ?? true
        showsSidebar = defaults.object(forKey: "showsSidebar") as? Bool ?? true
        closed = Set(defaults.stringArray(forKey: "closedSections") ?? [])
        dismissed = Dismissals(defaults.dictionary(forKey: "dismissedFailures") as? [String: String] ?? [:])
    }

    /// The desk shows every instance, so nothing stays filtered out, which would also drop it from the selection.
    func showDesk(_ store: Store) {
        store.show(.all)
        mode = .desk
    }

    func manage(_ view: ViewMode? = nil) {
        if let view { viewMode = view }
        mode = .manage
    }

    /// One of the sidebar's lists, where there is a sidebar.
    func show(_ scope: Scope, _ store: Store) {
        manage()
        store.show(scope)
    }

    func isOpen(_ section: Section) -> Binding<Bool> {
        Binding {
            !self.closed.contains(section.rawValue)
        } set: { open in
            if open { self.closed.remove(section.rawValue) } else { self.closed.insert(section.rawValue) }
        }
    }

    /// A form or a question is open.
    var hasForm: Bool { creating || showsLibrary || assigning != nil || changingDevice != nil || isAsking }

    /// Not over a form or a question: what it would do then belongs to what is under them.
    func openPalette() {
        if !hasForm { showsPalette = true }
    }

    /// Nor these two: a window has one sheet at a time, and a second would come up when the first is closed.
    func openForm() {
        if !hasForm { creating = true }
    }

    func openLibrary() {
        if !hasForm { showsLibrary = true }
    }

    func showLog(_ id: String, _ store: Store) {
        store.reveal(id)
        tab = .log
        showsDetail = true
    }

    /// Selects it, and the arrow keys go on from there.
    func reveal(_ id: String, _ store: Store) {
        store.reveal(id)
        list?.window?.makeFirstResponder(list)
    }

    func create(picked builds: [String]) {
        picked = builds
        creating = true
    }

    func create(from files: [URL]) {
        dropped = files
        creating = true
    }

    /// Asks first when that loses a backup.
    func backUp(_ ids: Set<String>, _ store: Store) {
        let question = Question.backUp(ids, in: store.library.instances)
        if question.backups.isEmpty { store.backUp(Set(question.going.map(\.id))) } else { backingUp = question }
    }

    func restore(_ id: String, _ store: Store) {
        let question = Question.restore(id, in: store.library.instances)
        if !question.going.isEmpty { restoring = question }
    }

    /// Another APK for one instance. All that is picked is one app: a file, or its parts.
    func chooseAPK(_ id: String, _ store: Store) {
        guard let name = store.byID[id]?.name else { return }
        let files = AppFiles(Self.chooseApps("Chọn file APK cho \(name). Dữ liệu app được giữ nguyên."))
        if files.count > 0 { store.changeAPK(id, files) }
    }

    func newCategory(_ store: Store) {
        manage()
        showsSidebar = true
        closed.remove(Section.categories.rawValue)
        renamingCategory = store.addCategory("Category mới")
    }

    func chooseLauncher(_ store: Store) {
        let panel = NSOpenPanel()
        panel.message = "Chọn lệnh apksim"
        panel.showsHiddenFiles = true
        guard panel.runModal() == .OK, let path = panel.url?.path else { return }
        guard Launcher.isUsable(path) else {
            store.tell(Failure(title: "Không dùng được lệnh này", why: "Không chạy được \(path)."))
            return
        }
        defaults.set(path, forKey: "launcher")
        // The events of the apksim used so far belong to its process, so a new one starts clean.
        if store.backend == nil { store.connect(ApksimBackend(launcher: path)) } else { store.say("Mở lại app quản lý để dùng \(path)") }
    }

    /// The APKs, sets of splits and folders of APKs somebody picks.
    static func chooseApps(_ message: String = "Chọn file APK, XAPK, APKS, APKM, hoặc thư mục chứa bộ APK chia nhỏ") -> [URL] {
        let panel = NSOpenPanel()
        panel.message = message
        panel.canChooseDirectories = true
        panel.allowsMultipleSelection = true
        panel.allowedContentTypes = AppFiles.extensions.compactMap { UTType(filenameExtension: $0) }
        return panel.runModal() == .OK ? panel.urls : []
    }
}

/// What a dragged row puts on the pasteboard; a sidebar category takes it.
enum DragItem {
    private static let prefix = "apksim-instance:"

    static func text(_ id: String) -> String { prefix + id }

    static func ids(_ items: [String]) -> Set<String> {
        Set(items.flatMap { $0.split(separator: "\n") }.filter { $0.hasPrefix(prefix) }.map { String($0.dropFirst(prefix.count)) })
    }
}
