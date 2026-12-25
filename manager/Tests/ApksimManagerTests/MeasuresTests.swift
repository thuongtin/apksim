import AppKit
import ManagerCore
import SwiftUI
import Testing
@testable import ApksimManager

@MainActor @Suite(.serialized) struct MeasuresTests {
    private func height(_ view: some View) -> CGFloat {
        let host = NSHostingView(rootView: view.frame(width: 300))
        host.layoutSubtreeIfNeeded()
        return host.fittingSize.height
    }

    @Test func fieldsOfEveryKindAreOneHeight() {
        #expect(height(TextField("Tên", text: .constant("Lotus")).textFieldStyle(BoxFieldStyle(isFocused: false))) == Size.control)
        #expect(height(TextField("Tên", text: .constant("")).textFieldStyle(BoxFieldStyle(isFocused: true))) == Size.control)
        for chips in [[], [TokenField.Chip(id: "a", title: "Bản thử")]] {
            #expect(height(TokenField(label: "Category", chips: chips, text: .constant(""), rows: [], accept: { _ in }, remove: { _ in })) == Size.control)
        }
    }

    @Test func buttonsMenusAndTabsAreAsHighAsFields() {
        #expect(height(Tabs(label: "Mục", selection: .constant(1), values: [(1, "Một"), (2, "Hai")])) == Size.control)
        #expect(height(IconButton(title: "Chép", symbol: "doc.on.doc") {}) == Size.control)
        let store = Store(nil, NoSettings()), interface = Interface()
        for isMain in [true, false] {
            #expect(height(ActionButton(action: .start, list: [], isMain: isMain, store: store, interface: interface)) == Size.control)
        }
        #expect(height(Menu("Hãng") {}.controlSize(.large)) == Size.control)
        #expect(height(SearchField(store: store, interface: interface, place: SearchPlace())) == Size.control)
    }

    /// The table in a window like the app's, whose content reaches under its toolbar. It is never shown.
    private func withList(_ bars: NSScroller.Style = .overlay, _ check: (NSScrollView, NSTableView, UserDefaults) throws -> Void) throws {
        let suite = "apksim-measures-\(UUID().uuidString)", defaults = try #require(UserDefaults(suiteName: suite))
        // AppKit keeps the order of the columns among the test process's own settings.
        let kept = UserDefaults.standard.dictionaryRepresentation().keys.filter { $0.hasPrefix("NSTableView") }
        kept.forEach(UserDefaults.standard.removeObject)
        defer { defaults.removePersistentDomain(forName: suite) }
        let coordinator = InstanceTable.Coordinator(Store(nil, NoSettings()), Interface())
        let scroll = InstanceTable.list(coordinator, ListOrder(.name, ascending: true), defaults)
        scroll.scrollerStyle = bars
        let window = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 860, height: 500), styleMask: [.titled, .fullSizeContentView],
                              backing: .buffered, defer: false)
        window.isReleasedWhenClosed = false
        window.contentView = scroll
        coordinator.show(SampleData.library(count: 60).instances, [:], [])
        window.layoutIfNeeded()
        try withExtendedLifetime((coordinator, window)) {
            let table = try #require(coordinator.table)
            try check(scroll, table, defaults)
        }
    }

    private func widths(_ table: NSTableView) -> [String: CGFloat] {
        Dictionary(uniqueKeysWithValues: table.tableColumns.map { ($0.identifier.rawValue, $0.width) })
    }

    /// Where the last column that is whole ends, in a list this wide.
    private func isFilled(_ table: NSTableView, _ width: CGFloat) -> Bool {
        table.tableColumns.indices.contains { abs(table.rect(ofColumn: $0).maxX + table.rect(ofColumn: 0).minX - width) < 1 }
    }

    @Test func aScrollBarThatAlwaysShowsCoversNoColumnAndNoRow() throws {
        try withList(.legacy) { scroll, table, _ in
            let clip = scroll.contentView.frame
            let vertical = try #require(scroll.verticalScroller), horizontal = try #require(scroll.horizontalScroller)
            #expect(!vertical.isHidden && !horizontal.isHidden)
            #expect(clip.maxX <= vertical.frame.minX)
            #expect(clip.maxY <= horizontal.frame.minY)
            #expect(isFilled(table, clip.width))
        }
    }

    @Test func aColumnTheUserMadeWiderStaysSoAndIsKeptInTheSettingsGiven() throws {
        let standard = UserDefaults.standard.dictionary(forKey: "columnWidths") as? [String: Double]
        try withList { scroll, table, defaults in
            let before = widths(table)
            #expect(isFilled(table, scroll.contentView.bounds.width))
            // Shared out by the table itself: nothing of the user's.
            #expect(defaults.object(forKey: "columnWidths") == nil)

            table.tableColumn(withIdentifier: .init("app"))?.width = 201
            #expect(widths(table) == before.merging(["app": 201]) { $1 })
            #expect(defaults.dictionary(forKey: "columnWidths") as? [String: Double] == ["app": 201])
            #expect(UserDefaults.standard.dictionary(forKey: "columnWidths") as? [String: Double] == standard)

            scroll.window?.setContentSize(NSSize(width: 1100, height: 500))
            scroll.window?.layoutIfNeeded()
            #expect(widths(table)["app"] == 201)
            #expect(isFilled(table, scroll.contentView.bounds.width))
        }
    }

    @Test func aColumnDraggedToAnotherPlaceHasTheWidthSharedOutAgain() throws {
        try withList { scroll, table, defaults in
            // One the list has no room for becomes the first. A real drag cannot be tried here: AppKit's loop that follows
            // the mouse ends the test process, with status 0.
            table.moveColumn(table.column(withIdentifier: .init("tags")), toColumn: 0)
            #expect(!isFilled(table, scroll.contentView.bounds.width))
            table.delegate?.tableView?(table, didDrag: table.tableColumns[0])
            #expect(isFilled(table, scroll.contentView.bounds.width))
            #expect(defaults.object(forKey: "columnWidths") == nil)
        }
    }

    @Test func widthsOfAnEarlierVersionAreWantedAndTheUsersAreKept() throws {
        let suite = "apksim-measures-\(UUID().uuidString)", defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let table = NSTableView(), column = NSTableColumn(identifier: .init("name"))
        column.width = 333
        table.addTableColumn(column)
        table.autosaveName = "instances"
        // Nothing saved: the widths are the table's own and say nothing of the user.
        #expect(InstanceTable.ColumnWidths(table, defaults).earlier.isEmpty)

        defaults.removeObject(forKey: "earlierColumnWidths")
        defaults.set([String](), forKey: "NSTableView Columns v3 instances")
        #expect(InstanceTable.ColumnWidths(table, defaults).earlier == ["name": 333])
        // Read once: what AppKit saves from now on is this version's.
        column.width = 200
        defaults.set(["name": 222.0], forKey: "columnWidths")
        let widths = InstanceTable.ColumnWidths(table, defaults)
        #expect(widths.earlier == ["name": 333])
        #expect(widths.own == ["name": 222])
    }
}
