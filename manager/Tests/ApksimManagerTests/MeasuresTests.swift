import AppKit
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

    @Test func aScrollBarThatAlwaysShowsCoversNoColumn() {
        var room: CGFloat = 0
        let scroll = InstanceTable.FittingScroll(frame: NSRect(x: 0, y: 0, width: 400, height: 300))
        scroll.fit = { room = $0 }
        scroll.scrollerStyle = .legacy
        scroll.hasVerticalScroller = true
        scroll.hasHorizontalScroller = true
        scroll.documentView = NSView(frame: NSRect(x: 0, y: 0, width: 900, height: 900))
        scroll.tile()
        let clip = scroll.contentView.frame
        #expect(clip.maxX <= scroll.verticalScroller!.frame.minX)
        #expect(clip.maxY <= scroll.horizontalScroller!.frame.minY)
        #expect(room == clip.width)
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
