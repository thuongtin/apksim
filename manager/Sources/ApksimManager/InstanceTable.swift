import AppKit
import ManagerCore
import SwiftUI

/// The list as an NSTableView: reused cells keep thousands of rows smooth, and selection by keyboard, Shift, Command
/// and drag come with it.
struct InstanceTable: NSViewRepresentable {
    let store: Store
    let interface: Interface
    // Read here so SwiftUI calls updateNSView when they change.
    let rows: [Instance]
    let apps: [String: AppInfo]
    let selection: Set<String>
    let sort: ListOrder

    struct Column {
        var field: SortField?
        var id: String
        var title: String
        var width: CGFloat
        var min: CGFloat
        var max: CGFloat
    }

    static let columns = [
        Column(field: .name, id: "name", title: "Tên", width: 160, min: 150, max: 520),
        Column(field: .state, id: "state", title: "Trạng thái", width: 215, min: 215, max: 320),
        Column(field: .app, id: "app", title: "App", width: 115, min: 90, max: 260),
        Column(field: .device, id: "device", title: "Thiết bị", width: 130, min: 90, max: 280),
        Column(field: nil, id: "adb", title: "ADB", width: 125, min: 115, max: 170),
        Column(field: .proxy, id: "proxy", title: "Proxy", width: 80, min: 70, max: 200),
        Column(field: .category, id: "category", title: "Category", width: 130, min: 90, max: 280),
        Column(field: nil, id: "tags", title: "Tag", width: 90, min: 80, max: 900),
        Column(field: .memory, id: "memory", title: "RAM", width: 70, min: 70, max: 110),
        Column(field: .data, id: "data", title: "Dữ liệu", width: 70, min: 70, max: 110),
    ]

    func makeCoordinator() -> Coordinator { Coordinator(store, interface) }

    func makeNSView(context: Context) -> NSScrollView {
        let table = NSTableView()
        table.style = .inset
        table.rowHeight = Style.rowHeight
        table.usesAlternatingRowBackgroundColors = true
        table.allowsMultipleSelection = true
        table.allowsColumnReordering = true
        table.columnAutoresizingStyle = .uniformColumnAutoresizingStyle
        for c in Self.columns {
            let column = NSTableColumn(identifier: .init(c.id))
            column.title = c.title
            (column.width, column.minWidth, column.maxWidth) = (c.width, c.min, c.max)
            if let field = c.field { column.sortDescriptorPrototype = NSSortDescriptor(key: field.rawValue, ascending: true) }
            if c.id == "memory" || c.id == "data" { column.headerCell.alignment = .right }
            table.addTableColumn(column)
        }
        table.sortDescriptors = [NSSortDescriptor(key: sort.field.rawValue, ascending: sort.ascending)]
        table.autosaveName = "instances"
        table.autosaveTableColumns = true
        table.delegate = context.coordinator
        table.dataSource = context.coordinator
        table.target = context.coordinator
        table.doubleAction = #selector(Coordinator.doubleClicked(_:))
        table.setDraggingSourceOperationMask(.copy, forLocal: true)
        table.setAccessibilityLabel("Danh sách instance")
        let menu = NSMenu()
        menu.delegate = context.coordinator
        table.menu = menu
        context.coordinator.table = table
        interface.list = table

        let scroll = NSScrollView()
        scroll.documentView = table
        scroll.hasVerticalScroller = true
        scroll.hasHorizontalScroller = true
        scroll.autohidesScrollers = true
        scroll.drawsBackground = false
        return scroll
    }

    func updateNSView(_ view: NSScrollView, context: Context) { context.coordinator.show(rows, apps, selection) }

    @MainActor final class Coordinator: NSObject, NSTableViewDataSource, NSTableViewDelegate, NSMenuDelegate {
        let store: Store, interface: Interface, batchMenu: BatchMenu
        weak var table: NSTableView?
        private(set) var rows: [Instance] = []
        private var apps: [String: AppInfo] = [:]
        private var updating = false

        init(_ store: Store, _ interface: Interface) {
            self.store = store
            self.interface = interface
            batchMenu = BatchMenu(store, interface)
        }

        func show(_ new: [Instance], _ apps: [String: AppInfo], _ selection: Set<String>) {
            guard let table else { return }
            updating = true
            defer { updating = false }
            let old = rows
            rows = new
            let renamed = apps != self.apps
            self.apps = apps
            if old.count == new.count && zip(old, new).allSatisfy({ $0.id == $1.id }) {
                // The same rows in the same places: redraw only those that changed, and waiting ones, whose place moves.
                let changed = IndexSet(new.indices.filter { renamed || old[$0] != new[$0] || new[$0].state == .queued })
                if !changed.isEmpty {
                    table.reloadData(forRowIndexes: changed, columnIndexes: IndexSet(0..<table.numberOfColumns))
                }
            } else {
                // reloadData would throw the row views away and lay every one of them out again on each keystroke.
                if old.count != new.count {
                    table.noteNumberOfRowsChanged()
                    table.tile()  // or the vertical scroller stays for rows that are gone
                }
                table.enumerateAvailableRowViews { view, row in
                    guard row < new.count else { return }
                    for (at, column) in table.tableColumns.enumerated() {
                        if let cell = view.view(atColumn: at) as? Cell { self.fill(cell, column, new[row]) }
                    }
                }
            }
            let wanted = IndexSet(new.indices.filter { selection.contains(new[$0].id) })
            if wanted != table.selectedRowIndexes {
                table.selectRowIndexes(wanted, byExtendingSelection: false)
                if let first = wanted.first, let last = wanted.last, !table.rows(in: table.visibleRect).contains(first) {
                    // As much of the block as fits, from its first row: new instances, or what an undo brought back.
                    // Later, because a table that was just made has no size yet.
                    DispatchQueue.main.async {
                        table.scrollRowToVisible(last)
                        table.scrollRowToVisible(first)
                    }
                }
            }
        }

        func numberOfRows(in table: NSTableView) -> Int { rows.count }

        func tableView(_ table: NSTableView, viewFor column: NSTableColumn?, row: Int) -> NSView? {
            guard let column, let i = rows[safe: row] else { return nil }
            let cell = table.makeView(withIdentifier: column.identifier, owner: nil) as? Cell ?? Cell(column.identifier)
            fill(cell, column, i)
            return cell
        }

        private func fill(_ cell: Cell, _ column: NSTableColumn, _ i: Instance) {
            switch column.identifier.rawValue {
            case "name": cell.set(i.name)
            case "state":
                let detail = store.stateDetail(i)
                cell.set(detail, symbol: i.state.symbol, tint: i.state.color,
                         color: i.state == .failed ? .systemRed : .secondaryLabelColor, spoken: "\(i.state.title) \(detail)")
            case "app":
                let app = apps[i.appID]
                cell.set(app?.name ?? "", symbol: app?.symbol)
            case "device": cell.set(store.deviceName(i.deviceID))
            case "adb": cell.set(i.adbSerial ?? (i.adb == false ? "Tắt" : ""), color: .secondaryLabelColor)
            case "proxy":
                cell.set(store.proxyName(i))
            case "category": cell.set(store.categoryName(i))
            case "tags": cell.set(i.tags.joined(separator: ", "), color: .secondaryLabelColor)
            case "memory": cell.set(i.memoryMB == 0 ? "" : Format.megabytes(Double(i.memoryMB)), font: Style.number, right: true)
            default: cell.set(i.dataMB == 0 ? "" : Format.megabytes(i.dataMB), color: .secondaryLabelColor, font: Style.number, right: true)
            }
        }

        func tableViewSelectionDidChange(_ note: Notification) {
            guard !updating, let table else { return }
            store.selection = Set(table.selectedRowIndexes.compactMap { rows[safe: $0]?.id })
        }

        func tableView(_ table: NSTableView, sortDescriptorsDidChange old: [NSSortDescriptor]) {
            guard let first = table.sortDescriptors.first, let field = first.key.flatMap(SortField.init) else { return }
            store.sort = ListOrder(field, ascending: first.ascending)
        }

        /// Typing letters jumps to a name, as in Finder.
        func tableView(_ table: NSTableView, typeSelectStringFor column: NSTableColumn?, row: Int) -> String? {
            column?.identifier.rawValue == "name" ? rows[safe: row]?.name : nil
        }

        func tableView(_ table: NSTableView, pasteboardWriterForRow row: Int) -> NSPasteboardWriting? {
            rows[safe: row].map { DragItem.text($0.id) as NSString }
        }

        @objc func doubleClicked(_ table: NSTableView) {
            guard let i = rows[safe: table.clickedRow] else { return }
            store.open(i.id)
        }

        func menuNeedsUpdate(_ menu: NSMenu) {
            // A click outside the selection is about that row alone.
            if let table, table.clickedRow >= 0, !table.selectedRowIndexes.contains(table.clickedRow) {
                table.selectRowIndexes([table.clickedRow], byExtendingSelection: false)
            }
            batchMenu.menuNeedsUpdate(menu)
        }
    }

    /// Places its two views itself: Auto Layout for 400 cells was most of the cost of a keystroke.
    final class Cell: NSTableCellView {
        private let label = NSTextField(labelWithString: ""), icon = NSImageView()
        private var symbol: String?

        init(_ id: NSUserInterfaceItemIdentifier) {
            super.init(frame: .zero)
            identifier = id
            // What tells two names apart is the number at the end.
            label.lineBreakMode = id.rawValue == "name" ? .byTruncatingMiddle : .byTruncatingTail
            addSubview(label)
            addSubview(icon)
            textField = label
        }

        required init?(coder: NSCoder) { fatalError("not used") }

        override func layout() {
            super.layout()
            let left: CGFloat = symbol == nil ? 2 : 26
            label.frame = NSRect(x: left, y: (bounds.height - 18) / 2, width: max(bounds.width - left - 2, 0), height: 18)
            icon.frame = NSRect(x: 2, y: (bounds.height - 18) / 2, width: 18, height: 18)
        }

        func set(_ text: String, symbol: String? = nil, tint: NSColor = .secondaryLabelColor, color: NSColor = .labelColor,
                 font: NSFont = Style.body, right: Bool = false, spoken: String? = nil) {
            if label.stringValue != text { label.stringValue = text }
            if label.textColor != color { label.textColor = color }
            if label.font != font { label.font = font }
            label.alignment = right ? .right : .natural
            label.setAccessibilityLabel(spoken ?? text)
            toolTip = spoken ?? text
            if symbol != self.symbol {
                self.symbol = symbol
                icon.image = symbol.flatMap(Style.symbol)
                needsLayout = true
            }
            icon.contentTintColor = tint
        }
    }
}
