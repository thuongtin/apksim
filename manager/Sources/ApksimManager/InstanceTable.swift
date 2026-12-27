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
    var shortNames: [String: String] = [:]
    let selection: Set<String>
    let sort: ListOrder

    struct Column {
        var field: SortField?
        var id: String
        var title: String
        /// `ideal` is what most of its texts take. How they share the list's width: `ColumnFit`.
        var min: Double
        var ideal: Double
        var max: Double
    }

    /// With the sidebar and the details beside them, a window 1440 wide shows the columns up to the proxy whole, also
    /// with scroll bars that always show. The longest states and proxies are cut off there.
    static let columns = [
        Column(field: .name, id: "name", title: "Tên", min: 128, ideal: 180, max: 520),
        Column(field: .state, id: "state", title: "Trạng thái", min: 160, ideal: 190, max: 320),
        Column(field: .app, id: "app", title: "App", min: 116, ideal: 130, max: 260),
        Column(field: .device, id: "device", title: "Thiết bị", min: 112, ideal: 140, max: 280),
        Column(field: nil, id: "adb", title: "ADB", min: 104, ideal: 112, max: 170),
        Column(field: .proxy, id: "proxy", title: "Proxy", min: 60, ideal: 90, max: 200),
        Column(field: .category, id: "category", title: "Category", min: 96, ideal: 130, max: 280),
        Column(field: nil, id: "tags", title: "Tag", min: 72, ideal: 120, max: 900),
        Column(field: .memory, id: "memory", title: "RAM", min: 64, ideal: 70, max: 110),
        Column(field: .data, id: "data", title: "Dữ liệu", min: 68, ideal: 70, max: 110),
    ]

    func makeCoordinator() -> Coordinator { Coordinator(store, interface) }

    func makeNSView(context: Context) -> NSScrollView { Self.list(context.coordinator, sort, Options.defaults) }

    static func list(_ coordinator: Coordinator, _ sort: ListOrder, _ defaults: UserDefaults) -> FittingScroll {
        let table = NSTableView()
        table.style = .fullWidth
        table.rowHeight = Size.row
        table.intercellSpacing = NSSize(width: Space.item, height: 0)
        table.usesAlternatingRowBackgroundColors = true
        table.allowsMultipleSelection = true
        table.allowsColumnReordering = true
        table.columnAutoresizingStyle = .noColumnAutoresizing
        for c in columns {
            let column = NSTableColumn(identifier: .init(c.id))
            column.title = c.title
            (column.width, column.minWidth, column.maxWidth) = (c.ideal, c.min, c.max)
            if let field = c.field { column.sortDescriptorPrototype = NSSortDescriptor(key: field.rawValue, ascending: true) }
            if c.id == "memory" || c.id == "data" { column.headerCell.alignment = .right }
            table.addTableColumn(column)
        }
        table.sortDescriptors = [NSSortDescriptor(key: sort.field.rawValue, ascending: sort.ascending)]
        table.autosaveName = "instances"
        table.autosaveTableColumns = true
        coordinator.widths = ColumnWidths(table, defaults)
        table.delegate = coordinator
        table.dataSource = coordinator
        table.target = coordinator
        table.doubleAction = #selector(Coordinator.doubleClicked(_:))
        table.setDraggingSourceOperationMask(.copy, forLocal: true)
        table.setAccessibilityLabel("Danh sách instance")
        let menu = NSMenu()
        menu.delegate = coordinator
        table.menu = menu
        coordinator.table = table
        coordinator.interface.list = table

        let scroll = FittingScroll()
        scroll.documentView = table
        scroll.hasVerticalScroller = true
        scroll.hasHorizontalScroller = true
        scroll.autohidesScrollers = true
        scroll.drawsBackground = false
        scroll.fit = { [weak coordinator] in coordinator?.fit($0) }
        return scroll
    }

    func updateNSView(_ view: NSScrollView, context: Context) { context.coordinator.show(rows, apps, selection, shortNames) }

    @MainActor final class Coordinator: NSObject, NSTableViewDataSource, NSTableViewDelegate, NSMenuDelegate {
        let store: Store, interface: Interface, batchMenu: BatchMenu
        weak var table: NSTableView?
        private(set) var rows: [Instance] = []
        private var apps: [String: AppInfo] = [:]
        private var shortNames: [String: String] = [:]
        private var updating = false
        var widths: ColumnWidths?
        private var fitting = false

        init(_ store: Store, _ interface: Interface) {
            self.store = store
            self.interface = interface
            batchMenu = BatchMenu(store, interface)
        }

        func show(_ new: [Instance], _ apps: [String: AppInfo], _ selection: Set<String>, _ shortNames: [String: String] = [:]) {
            guard let table else { return }
            updating = true
            defer { updating = false }
            let old = rows
            rows = new
            let renamed = apps != self.apps || shortNames != self.shortNames
            (self.apps, self.shortNames) = (apps, shortNames)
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

        /// Shares the list's width out among the columns, each time it or their order changes.
        func fit(_ across: CGFloat) {
            guard let table, !fitting, table.numberOfColumns > 0 else { return }
            fitting = true
            defer { fitting = false }
            let edges = 2 * table.rect(ofColumn: 0).minX, columns = table.tableColumns
            let known = Dictionary(uniqueKeysWithValues: InstanceTable.columns.map { ($0.id, $0) })
            let fitted = ColumnFit.widths(columns.map { column in
                let id = column.identifier.rawValue, usual = known[id]!
                return .init(min: usual.min, ideal: widths?.earlier[id] ?? usual.ideal, max: usual.max, own: widths?.own[id])
            }, spacing: table.intercellSpacing.width, room: across - edges)
            for (column, width) in zip(columns, fitted) where column.width != width { column.width = width }
        }

        /// By its edge in the header: no other column moves, and this one keeps that width from now on.
        func tableViewColumnDidResize(_ note: Notification) {
            guard !fitting, let column = note.userInfo?["NSTableColumn"] as? NSTableColumn else { return }
            widths?.own[column.identifier.rawValue] = column.width
            widths?.save()
        }

        /// By its title in the header, once it is let go: other columns are the first ones now.
        func tableView(_ table: NSTableView, didDrag column: NSTableColumn) {
            if let scroll = table.enclosingScrollView { fit(scroll.contentView.bounds.width) }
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
            case "name": cell.set(store.shownName(i))
            case "state":
                let detail = store.stateDetail(i)
                cell.set(detail, symbol: i.mark.symbol, tint: i.mark.color,
                         color: i.mark == .failed ? .systemRed : .secondaryLabelColor, spoken: "\(i.mark.title) \(detail)")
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
            column?.identifier.rawValue == "name" ? rows[safe: row].map(store.shownName) : nil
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

    /// What the user made of the columns' widths. AppKit keeps the widths it had last, whoever gave them.
    struct ColumnWidths {
        /// Given by the user.
        var own: [String: Double] = [:]
        /// What an earlier version left, which did not tell the user's from its own: wanted, and given up for a whole column.
        var earlier: [String: Double] = [:]
        private let defaults: UserDefaults
        private static let key = "columnWidths", earlierKey = "earlierColumnWidths"

        @MainActor init(_ table: NSTableView, _ defaults: UserDefaults) {
            self.defaults = defaults
            func read(_ key: String) -> [String: Double]? { defaults.dictionary(forKey: key) as? [String: Double] }
            own = read(Self.key) ?? [:]
            if let earlier = read(Self.earlierKey) { self.earlier = earlier } else {
                for column in table.tableColumns where defaults.object(forKey: "NSTableView Columns v3 \(table.autosaveName ?? "")") != nil {
                    earlier[column.identifier.rawValue] = column.width
                }
                defaults.set(earlier, forKey: Self.earlierKey)
            }
        }

        func save() { defaults.set(own, forKey: Self.key) }
    }

    /// Tells the width it has for the columns, a scroll bar that is always shown taken off.
    final class FittingScroll: NSScrollView {
        var fit: (CGFloat) -> Void = { _ in }
        private var across: CGFloat = 0

        override func tile() {
            super.tile()
            // In a window whose content reaches under its toolbar, scroll bars that always show lie over the last column and
            // the last row (macOS 27.2).
            if scrollerStyle == .legacy {
                var room = contentView.frame
                if let bar = verticalScroller, !bar.isHidden { room.size.width = min(room.width, bar.frame.minX - room.minX) }
                if let bar = horizontalScroller, !bar.isHidden { room.size.height = min(room.height, bar.frame.minY - room.minY) }
                if room != contentView.frame { contentView.frame = room }
            }
            guard contentView.bounds.width != across else { return }
            across = contentView.bounds.width
            fit(across)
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
            // The header draws its title 2 points inside the column, and so does a label. An icon has about as much
            // room around it in its square, so the square starts at the column's edge.
            let left = symbol == nil ? 0 : Size.icon + Space.near - 2, height: CGFloat = 18
            label.frame = NSRect(x: left, y: (bounds.height - height) / 2, width: max(bounds.width - left, 0), height: height)
            icon.frame = NSRect(x: 0, y: (bounds.height - Size.icon) / 2, width: Size.icon, height: Size.icon)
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
