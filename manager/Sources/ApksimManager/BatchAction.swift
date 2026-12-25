import AppKit
import ManagerCore
import SwiftUI

/// What can be done to the selected instances: one list for the details, the context menu, the menu bar and the palette.
/// Showing the window comes before stopping, so that Command-K and Return on one open instance does not stop it.
enum BatchAction: String, CaseIterable, Identifiable {
    case start, startHidden, window, stop, log, serial, category, tag, apk, snapshot, restore, delete

    var id: String { rawValue }
    var startsGroup: Bool { [.serial, .category, .snapshot, .delete].contains(self) }

    var title: String {
        switch self {
        case .start: "Mở"
        case .startHidden: "Mở ẩn"
        case .stop: "Dừng"
        case .window: "Hiện cửa sổ"
        case .log: "Xem log"
        case .serial: "Chép serial adb"
        case .category: "Đổi category"
        case .tag: "Thêm tag"
        case .apk: "Đổi file APK"
        case .snapshot: "Sao lưu máy ảo Android"
        case .restore: "Khôi phục máy ảo Android"
        case .delete: "Xóa instance"
        }
    }

    /// What it is called for these: one that did not open is opened again, and one that lost its APK gets it again.
    func title(for list: [Instance]) -> String {
        if self == .apk, list.count == 1, list[0].fault?.needsAPK == true { return "Chọn lại APK" }
        guard self == .start else { return title }
        let opening = list.filter(\.canOpen)
        return !opening.isEmpty && opening.allSatisfy { $0.state == .failed } ? "Mở lại" : title
    }

    var symbol: String {
        switch self {
        case .start: "play.fill"
        case .startHidden: "eye.slash"
        case .stop: "stop.fill"
        case .window: "macwindow"
        case .log: "doc.text"
        case .serial: "doc.on.doc"
        case .category: "folder"
        case .tag: "tag"
        case .apk: "shippingbox"
        case .snapshot: "externaldrive.badge.plus"
        case .restore: "clock.arrow.circlepath"
        case .delete: "trash"
        }
    }

    /// With Command.
    var shortcut: Character? {
        switch self {
        case .start: "o"
        case .stop: "."
        case .window: "e"
        case .category: "l"
        case .tag: "t"
        case .delete: "\u{8}"
        case .startHidden, .log, .serial, .apk, .snapshot, .restore: nil
        }
    }

    /// The shortcut as a menu writes it.
    var keys: String { shortcut.map { "⌘" + ($0 == "\u{8}" ? "⌫" : $0.uppercased()) } ?? "" }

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

    /// Those of them it would do something to.
    func takes(_ list: [Instance]) -> [Instance] {
        switch self {
        case .start, .startHidden: list.filter(\.canOpen)
        case .stop: list.filter(\.canStop)
        case .window: list.count == 1 ? list.filter { $0.state == .running } : []
        case .log: list.count == 1 ? list : []
        case .serial: list.filter { $0.adbSerial != nil }
        case .category, .tag: list.filter { !$0.broken }
        case .apk: list.count == 1 ? list.filter(\.canChangeAPK) : []
        case .snapshot: list.filter(\.canBackUp)
        case .restore: list.count == 1 ? list.filter(\.canRestore) : []
        case .delete: list.filter(\.canDelete)
        }
    }

    func applies(to list: [Instance]) -> Bool { !takes(list).isEmpty }

    /// What the palette says beside it: why it cannot be done, or what is not plain from its name.
    func note(for list: [Instance]) -> String {
        let count = takes(list).count
        if list.isEmpty { return "Chưa chọn instance" }
        if count == 0 { return list.count > 1 && [.window, .log, .apk, .restore].contains(self) ? "Chỉ cho một instance" : "Không áp dụng lúc này" }
        return [count < list.count ? "\(count) trên \(list.count)" : "", self == .startHidden ? "không hiện cửa sổ" : ""]
            .filter { !$0.isEmpty }.joined(separator: ", ")
    }

    /// The two that somebody wants first of one in this state. The others are listed below them.
    static func first(for i: Instance) -> [BatchAction] {
        switch i.state {
        case .running: [.window, .stop]
        case .queued, .starting, .stopping: [.stop, .log]
        case .failed: i.fault?.needsAPK == true && i.canChangeAPK ? [.apk, .log] : [.start, .log]
        case .stopped: [.start, .startHidden]
        }
    }

    @MainActor func run(_ ids: Set<String>, _ store: Store, _ interface: Interface) {
        guard !belongsToText else { return }
        // Some may be gone since what asks for this was opened.
        let list = store.library.instances.filter { ids.contains($0.id) }, ids = Set(list.map(\.id)), taken = Set(takes(list).map(\.id))
        guard !taken.isEmpty else { return }
        switch self {
        case .start: store.start(ids)
        case .startHidden: store.start(ids, hidden: true)
        case .stop: store.stop(ids)
        case .window: ids.forEach(store.showWindow)
        case .log: ids.first.map { interface.showLog($0, store) }
        case .serial: store.copySerials(ids)
        case .category: interface.assigning = .init(key: .category, ids: taken)
        case .tag: interface.assigning = .init(key: .tag, ids: taken)
        case .apk: ids.first.map { interface.chooseAPK($0, store) }
        case .snapshot: interface.backUp(ids, store)
        case .restore: ids.first.map { interface.restore($0, store) }
        case .delete: interface.deleting = .delete(ids, in: store.library.instances)
        }
    }
}

/// The context menu of the table and the grid: what applies to the selection, and nothing else. It is about what was selected
/// when it opened, whatever is by the time of the click.
@MainActor final class BatchMenu: NSObject, NSMenuDelegate {
    let store: Store, interface: Interface
    private var ids: Set<String> = []

    init(_ store: Store, _ interface: Interface) {
        self.store = store
        self.interface = interface
    }

    func menuNeedsUpdate(_ menu: NSMenu) {
        menu.removeAllItems()
        menu.autoenablesItems = false
        let list = store.selected()
        ids = Set(list.map(\.id))
        var startsGroup = false
        for action in BatchAction.allCases {
            startsGroup = startsGroup || action.startsGroup
            guard action.applies(to: list) else { continue }
            if startsGroup, !menu.items.isEmpty { menu.addItem(.separator()) }
            startsGroup = false
            let item = NSMenuItem(title: action.title(for: list), action: #selector(run(_:)), keyEquivalent: "")
            item.target = self
            item.representedObject = action.rawValue
            item.image = NSImage(systemSymbolName: action.symbol, accessibilityDescription: nil)
            menu.addItem(item)
        }
    }

    @objc private func run(_ item: NSMenuItem) {
        guard let action = (item.representedObject as? String).flatMap(BatchAction.init) else { return }
        action.run(ids, store, interface)
    }
}
