import ManagerCore
import SwiftUI

/// What can be done without a selection: one list for the menu bar and the palette, so that neither has one the other lacks.
enum AppCommand: String, CaseIterable, Identifiable {
    case create, apks, category, find, saveFilter, clearFilter, desk, table, grid, details, closeNotices, stopAdding, launcher

    var id: String { rawValue }

    var title: String {
        switch self {
        case .create: "Tạo instance"
        case .apks: "Kho APK"
        case .category: "Category mới"
        case .find: "Tìm instance"
        case .saveFilter: "Lưu bộ lọc"
        case .clearFilter: "Xóa bộ lọc"
        case .desk: "Bàn màn hình"
        case .table: "Xem dạng bảng"
        case .grid: "Xem dạng lưới"
        case .details: "Ẩn hoặc hiện chi tiết"
        case .closeNotices: "Đóng mọi thông báo"
        case .stopAdding: "Dừng thêm app"
        case .launcher: "Chọn lệnh apksim..."
        }
    }

    var symbol: String {
        switch self {
        case .create: "plus"
        case .apks: "archivebox"
        case .category: "folder.badge.plus"
        case .find: "magnifyingglass"
        case .saveFilter: "bookmark"
        case .clearFilter: "xmark.circle"
        case .desk: "iphone"
        case .table: "list.bullet"
        case .grid: "square.grid.2x2"
        case .details: "sidebar.trailing"
        case .closeNotices: "bell.slash"
        case .stopAdding: "stop.circle"
        case .launcher: "terminal"
        }
    }

    var shortcut: KeyboardShortcut? {
        switch self {
        case .create: .init("n")
        case .apks: .init("k", modifiers: [.command, .shift])
        case .category: .init("n", modifiers: [.command, .shift])
        case .find: .init("f")
        case .saveFilter: .init("s", modifiers: [.command, .shift])
        case .clearFilter: .init("f", modifiers: [.command, .shift])
        case .desk: .init("0")
        case .table: .init("1")
        case .grid: .init("2")
        case .details: .init("i", modifiers: [.command, .option])
        case .closeNotices, .stopAdding, .launcher: nil
        }
    }

    /// The shortcut as a menu writes it.
    var keys: String {
        guard let shortcut else { return "" }
        return (shortcut.modifiers.contains(.option) ? "⌥" : "") + (shortcut.modifiers.contains(.shift) ? "⇧" : "") + "⌘"
            + String(shortcut.key.character).uppercased()
    }

    @MainActor func applies(_ store: Store, _ interface: Interface) -> Bool {
        switch self {
        case .saveFilter: store.canSaveFilter
        case .clearFilter: !store.effectiveQuery.isEmpty
        case .desk: interface.mode != .desk
        case .table: interface.mode != .manage || interface.viewMode != .table
        case .grid: interface.mode != .manage || interface.viewMode != .grid
        case .closeNotices: store.notices.all.canClose || store.adder.job?.isOver == true
        case .stopAdding: store.adder.job?.isOver == false && store.adder.job?.isCancelled == false
        default: true
        }
    }

    @MainActor func run(_ store: Store, _ interface: Interface) {
        guard applies(store, interface) else { return }
        switch self {
        case .create: interface.openForm()
        case .apks: interface.openLibrary()
        case .category: interface.newCategory(store)
        // The desk has no search field: the palette finds there.
        case .find: if interface.mode == .desk { interface.openPalette() } else { store.focusSearch += 1 }
        case .saveFilter: interface.naming = store.effectiveQuery
        case .clearFilter: store.clearFilters()
        case .desk: interface.showDesk(store)
        case .table: interface.manage(.table)
        case .grid: interface.manage(.grid)
        case .details: interface.showsDetail.toggle()
        case .closeNotices:
            store.notices.closeAll()
            store.adder.close()
        case .stopAdding: store.adder.cancel()
        case .launcher: interface.chooseLauncher(store)
        }
    }
}

/// Its line in a menu. It is never disabled: SwiftUI brings a menu up to date when it opens, so right after something
/// changed its shortcut would still be off. `run` does nothing when it does not apply.
struct CommandItem: View {
    let command: AppCommand
    let store: Store
    let interface: Interface

    init(_ command: AppCommand, _ store: Store, _ interface: Interface) {
        self.command = command
        self.store = store
        self.interface = interface
    }

    var body: some View {
        Button(command.title) { command.run(store, interface) }.keyboardShortcut(command.shortcut)
    }
}
