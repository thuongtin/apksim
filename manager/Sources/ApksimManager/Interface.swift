import AppKit
import ManagerCore
import Observation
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
    enum Section: String { case smart, saved, categories }

    var viewMode: ViewMode { didSet { defaults.set(viewMode.rawValue, forKey: "viewMode") } }
    var tab: DetailTab { didSet { defaults.set(tab.rawValue, forKey: "detailTab") } }
    var showsDetail: Bool { didSet { defaults.set(showsDetail, forKey: "showsDetail") } }
    var showsSidebar: Bool { didSet { defaults.set(showsSidebar, forKey: "showsSidebar") } }
    var closed: Set<String> { didSet { defaults.set(closed.sorted(), forKey: "closedSections") } }

    var creating = false
    /// The app the form for new instances opens with.
    var dropped: String?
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
    var isAsking: Bool { deleting != nil || backingUp != nil || restoring != nil || forcing != nil || telling != nil }

    @ObservationIgnored private let defaults = Options.defaults

    init() {
        viewMode = ViewMode(rawValue: defaults.string(forKey: "viewMode") ?? "") ?? .table
        tab = DetailTab(rawValue: defaults.string(forKey: "detailTab") ?? "") ?? .overview
        showsDetail = defaults.object(forKey: "showsDetail") as? Bool ?? true
        showsSidebar = defaults.object(forKey: "showsSidebar") as? Bool ?? true
        closed = Set(defaults.stringArray(forKey: "closedSections") ?? [])
    }

    func create(_ app: String) {
        dropped = app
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
        closed.remove(Section.categories.rawValue)
        renamingCategory = store.addCategory("Category mới")
    }

    func chooseLauncher(_ store: Store) {
        let panel = NSOpenPanel()
        panel.message = "Chọn lệnh apksim"
        panel.showsHiddenFiles = true
        guard panel.runModal() == .OK, let path = panel.url?.path else { return }
        guard Launcher.isUsable(path) else {
            store.say("Không chạy được \(path)")
            return
        }
        defaults.set(path, forKey: "launcher")
        // The events of the apksim used so far belong to its process, so a new one starts clean.
        if store.backend == nil { store.connect(ApksimBackend(launcher: path)) } else { store.say("Mở lại app quản lý để dùng \(path)") }
    }

    /// The APK, set of splits or folder of APKs somebody picks, or nil.
    static func chooseAPK() -> String? {
        let panel = NSOpenPanel()
        panel.message = "Chọn file APK, XAPK, APKS, APKM, hoặc thư mục chứa bộ APK chia nhỏ"
        panel.canChooseDirectories = true
        panel.allowedContentTypes = AppFile.extensions.compactMap { UTType(filenameExtension: $0) }
        return panel.runModal() == .OK ? panel.url?.path : nil
    }
}

/// What can be done to the selected instances: one list for the bar, the context menu and the menu bar.
enum BatchAction: String, CaseIterable, Identifiable {
    case start, startHidden, stop, window, serial, category, tag, clone, snapshot, proxy, delete

    var id: String { rawValue }

    /// Shown, so it is clear what is missing, and never on: apksim has nothing behind them yet.
    var isSupported: Bool { ![.clone, .proxy].contains(self) }
    var startsGroup: Bool { [.category, .clone, .delete].contains(self) }

    var title: String {
        switch self {
        case .start: "Mở"
        case .startHidden: "Mở ẩn"
        case .stop: "Dừng"
        case .window: "Hiện cửa sổ"
        case .serial: "Chép serial adb"
        case .category: "Đổi category"
        case .tag: "Thêm tag"
        case .clone: "Nhân bản (chưa hỗ trợ)"
        case .snapshot: "Sao lưu máy ảo Android"
        case .proxy: "Đổi proxy (chưa hỗ trợ)"
        case .delete: "Xóa instance"
        }
    }

    var symbol: String {
        switch self {
        case .start: "play.fill"
        case .startHidden: "eye.slash"
        case .stop: "stop.fill"
        case .window: "macwindow"
        case .serial: "doc.on.doc"
        case .category: "folder"
        case .tag: "tag"
        case .clone: "plus.square.on.square"
        case .snapshot: "externaldrive.badge.plus"
        case .proxy: "network"
        case .delete: "trash"
        }
    }

    /// With Command.
    var shortcut: Character? {
        switch self {
        case .start: "o"
        case .stop: "."
        case .window: "e"
        case .category: "k"
        case .tag: "t"
        case .delete: "\u{8}"
        case .startHidden, .serial, .clone, .snapshot, .proxy: nil
        }
    }

    /// Command-Delete and Command-Period pressed in a text field are the field's: there they delete to the start of the
    /// line and cancel. A click on the menu, or Return in it, is not.
    @MainActor private var belongsToText: Bool {
        let (event, window) = KeyDriver.pressed ?? (NSApp.currentEvent, NSApp.keyWindow)
        guard self == .delete || self == .stop, let event, event.type == .keyDown, event.modifierFlags.contains(.command),
              let text = window?.firstResponder as? NSTextView else { return false }
        text.doCommand(by: self == .delete ? #selector(NSResponder.deleteToBeginningOfLine(_:))
                                           : #selector(NSResponder.cancelOperation(_:)))
        return true
    }

    @MainActor func applies(to list: [Instance]) -> Bool {
        switch self {
        case .start, .startHidden: list.contains(where: \.canOpen)
        case .stop: list.contains(where: \.canStop)
        case .window: list.count == 1 && list[0].state == .running
        case .serial: list.contains { $0.adbSerial != nil }
        case .category, .tag: list.contains { !$0.broken }
        case .delete: list.contains(where: \.canDelete)
        case .snapshot: list.contains(where: \.canBackUp)
        case .clone, .proxy: false
        }
    }

    @MainActor func run(_ ids: Set<String>, _ store: Store, _ interface: Interface) {
        guard !belongsToText else { return }
        guard applies(to: store.library.instances.filter { ids.contains($0.id) }) else { return }
        switch self {
        case .start: store.start(ids)
        case .startHidden: store.start(ids, hidden: true)
        case .stop: store.stop(ids)
        case .window: ids.forEach(store.showWindow)
        case .serial: store.copySerials(ids)
        case .category: interface.assigning = .category
        case .tag: interface.assigning = .tag
        case .delete: interface.deleting = .delete(ids, in: store.library.instances)
        case .snapshot: interface.backUp(ids, store)
        case .clone, .proxy: break
        }
    }
}

/// The context menu of the table and the grid.
@MainActor final class BatchMenu: NSObject, NSMenuDelegate {
    let store: Store, interface: Interface

    init(_ store: Store, _ interface: Interface) {
        self.store = store
        self.interface = interface
    }

    func menuNeedsUpdate(_ menu: NSMenu) {
        menu.removeAllItems()
        menu.autoenablesItems = false
        let list = store.selected()
        for action in BatchAction.allCases {
            if action.startsGroup { menu.addItem(.separator()) }
            let item = NSMenuItem(title: action.title, action: #selector(run(_:)), keyEquivalent: "")
            item.target = self
            item.representedObject = action.rawValue
            item.image = NSImage(systemSymbolName: action.symbol, accessibilityDescription: nil)
            item.isEnabled = action.applies(to: list)
            menu.addItem(item)
        }
    }

    @objc private func run(_ item: NSMenuItem) {
        guard let action = (item.representedObject as? String).flatMap(BatchAction.init) else { return }
        action.run(store.selection, store, interface)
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
