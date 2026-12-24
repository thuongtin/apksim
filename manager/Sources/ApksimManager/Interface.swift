import AppKit
import ManagerCore
import Observation
import SwiftUI
import UniformTypeIdentifiers

/// How the window is arranged, kept between launches.
@MainActor @Observable
final class Interface {
    enum ViewMode: String { case table, grid }
    enum Assign: String, Identifiable {
        case category, tag

        var id: String { rawValue }
        var key: Key { Key(rawValue: rawValue)! }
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

    var viewMode: ViewMode { didSet { defaults.set(viewMode.rawValue, forKey: "viewMode") } }
    var tab: DetailTab { didSet { defaults.set(tab.rawValue, forKey: "detailTab") } }
    var showsDetail: Bool { didSet { defaults.set(showsDetail, forKey: "showsDetail") } }
    var showsSidebar: Bool { didSet { defaults.set(showsSidebar, forKey: "showsSidebar") } }
    var closed: Set<String> { didSet { defaults.set(closed.sorted(), forKey: "closedSections") } }

    var showsPalette = false
    var creating = false
    /// The files the form for new instances opens with.
    var dropped: [URL] = []
    var namingFilter = false
    var assigning: Assign?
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
    /// A box of these is open, so another one waits.
    var isAsking: Bool { namingFilter || deleting != nil || backingUp != nil || restoring != nil || forcing != nil || telling != nil }

    /// The table or the grid that is shown.
    @ObservationIgnored weak var list: NSView?

    @ObservationIgnored private let defaults = Options.defaults

    init() {
        viewMode = ViewMode(rawValue: defaults.string(forKey: "viewMode") ?? "") ?? .table
        tab = DetailTab(rawValue: defaults.string(forKey: "detailTab") ?? "") ?? .overview
        showsDetail = defaults.object(forKey: "showsDetail") as? Bool ?? true
        showsSidebar = defaults.object(forKey: "showsSidebar") as? Bool ?? true
        closed = Set(defaults.stringArray(forKey: "closedSections") ?? [])
    }

    func isOpen(_ section: Section) -> Binding<Bool> {
        Binding {
            !self.closed.contains(section.rawValue)
        } set: { open in
            if open { self.closed.remove(section.rawValue) } else { self.closed.insert(section.rawValue) }
        }
    }

    /// A form or a question is open.
    var hasForm: Bool { creating || assigning != nil || isAsking }

    /// Not over a form or a question: what it would do then belongs to what is under them.
    func openPalette() {
        if !hasForm { showsPalette = true }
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

    func newCategory(_ store: Store) {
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
    static func chooseApps() -> [URL] {
        let panel = NSOpenPanel()
        panel.message = "Chọn file APK, XAPK, APKS, APKM, hoặc thư mục chứa bộ APK chia nhỏ"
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
