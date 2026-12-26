import AppKit
import Observation
import SwiftUI
import Testing
@testable import ApksimManager

@MainActor @Suite(.serialized) struct TokenFieldTests {
    @Observable final class Search {
        var chips: [TokenField.Chip] = []
        var text = ""
        var focus = 0
        /// Another one is another field, as in the toolbar at another width.
        var place = 0
        var rows: [TokenField.Row] = []
        var isOpen = false
    }

    private struct Line: View {
        @Bindable var search: Search
        let typing: CommandTextField.Typing

        var body: some View {
            TokenField(label: "Tìm instance", chips: search.chips, text: $search.text, rows: search.rows, singleLine: true,
                       focus: search.focus, typing: typing, elsewhere: { search.isOpen = $0.isOpen },
                       accept: { _ in }, remove: { id in search.chips.removeAll { $0.id == id } })
                .id(search.place)
        }
    }

    private let search = Search(), window: NSWindow

    init() {
        window = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 400, height: 40), styleMask: [.titled], backing: .buffered, defer: true)
        window.isReleasedWhenClosed = false
        window.contentView = NSHostingView(rootView: Line(search: search, typing: CommandTextField.Typing()))
    }

    /// Lets SwiftUI bring the views up to date.
    private func settle(_ width: CGFloat? = nil) async throws {
        if let width { window.setContentSize(NSSize(width: width, height: 40)) }
        for _ in 0..<5 {
            window.layoutIfNeeded()
            try await Task.sleep(for: .milliseconds(20))
        }
    }

    private func all<V: NSView>(_ kind: V.Type, in view: NSView? = nil) -> [V] {
        let view = view ?? window.contentView!
        return (view as? V).map { [$0] } ?? view.subviews.flatMap { all(kind, in: $0) }
    }

    private func field() throws -> CommandTextField.Field { try #require(all(CommandTextField.Field.self).first) }

    private var isTyping: Bool { ((window.firstResponder as? NSText)?.delegate as? CommandTextField.Field) != nil }

    /// The Delete key in the field with nothing typed.
    private func delete() { (window.firstResponder as? NSTextView)?.doCommand(by: #selector(NSResponder.deleteBackward(_:))) }

    private func chips(_ n: Int) -> [TokenField.Chip] { (0..<n).map { .init(id: "\($0)", prefix: "device:", title: "Galaxy S25") } }

    @Test(arguments: [300, 400, 700, 1000]) func deletingChipsKeepsTheInsertionPoint(_ width: CGFloat) async throws {
        search.chips = chips(6)
        try await settle(width)
        let field = try field()
        window.makeFirstResponder(field)
        for left in (0..<6).reversed() {
            try #require(isTyping)
            delete()
            try await settle()
            #expect((search.chips.count, isTyping) == (left, true), "\(left) chips left")
        }
        #expect(try self.field() === field)
    }

    @Test func addingChipsAndResizingKeepIt() async throws {
        try await settle()
        window.makeFirstResponder(try field())
        for n in 1...6 {
            search.chips = chips(n)
            try await settle()
            #expect(isTyping, "\(n) chips")
        }
        for width in [1200, 300, 800] as [CGFloat] {
            try await settle(width)
            #expect(isTyping, "\(width) points")
        }
    }

    /// How much of the chips is in sight, how far that reaches, how wide they are together, and the field's width: AppKit
    /// draws a text field 2 points wider on each side than the frame SwiftUI gives it.
    private func measure() throws -> (seen: CGFloat, end: CGFloat, all: CGFloat, field: CGFloat) {
        let scroll = try #require(all(NSScrollView.self).first), clip = scroll.contentView.bounds
        return (clip.width, clip.maxX, try #require(scroll.documentView).frame.width, try field().bounds.width - 4)
    }

    @Test func theFieldKeepsRoomAndTheNewestChipStaysInSight() async throws {
        // Chips that fit are whole, and the field has the rest: the box keeps 3 before the chips and 8 after the field.
        let edges = 11.0, gap = 4.0
        search.chips = chips(1)
        try await settle(1000)
        let one = try measure()
        #expect(one.seen == one.all && one.field == 1000 - edges - one.all - gap)
        search.chips = chips(2)
        try await settle()
        let two = try measure()
        #expect(two.seen == two.all && two.all == 2 * one.all + gap && two.field == 1000 - edges - two.all - gap)
        // The narrowest search that holds a whole chip and the insertion point.
        search.chips = chips(1)
        try await settle(edges + one.all + gap + 12)
        let tight = try measure()
        #expect(tight.seen == tight.all && tight.field == 12)
        // Typing takes 80 points, and the newest chip keeps the button at its end.
        window.makeFirstResponder(try field())
        search.text = "chat"
        try await settle()
        let typed = try measure()
        #expect(typed.seen < typed.all && typed.end == typed.all && typed.field == 80 && isTyping)
        search.text = ""
        // More of them scroll, at the newest one also after the window gets narrower.
        search.chips = chips(6)
        for width in [900, 500, 300] as [CGFloat] {
            try await settle(width)
            let six = try measure()
            #expect(six.seen < six.all && six.end == six.all && six.field == 12, "\(width) points")
        }
    }

    private struct Form: View {
        @Bindable var search: Search

        var body: some View {
            TokenField(label: "Category", chips: [], text: $search.text, rows: search.rows, visibleRows: 4,
                       accept: { search.text = $0 }, remove: { _ in })
                .frame(maxHeight: .infinity, alignment: .top)
        }
    }

    /// Escape keeps the highlighted row, and the list that comes back shows it: Return would else take a row unseen.
    @Test func theListOpensAtTheHighlightedRow() async throws {
        search.rows = (0..<7).map { .init(id: "\($0)", title: "Row \($0)") }
        window.contentView = NSHostingView(rootView: Form(search: search))
        window.setContentSize(NSSize(width: 400, height: 300))
        try await settle()
        window.makeFirstResponder(try field())
        func press(_ key: Selector, _ times: Int = 1) async throws {
            for _ in 0..<times {
                (window.firstResponder as? NSTextView)?.doCommand(by: key)
                try await settle()
            }
        }
        // The first opens the list at its first row.
        try await press(#selector(NSResponder.moveDown(_:)), 6)
        try await press(#selector(NSResponder.cancelOperation(_:)))
        #expect(all(NSScrollView.self).isEmpty)
        try await press(#selector(NSResponder.moveDown(_:)))
        let clip = try #require(all(NSScrollView.self).first).contentView.bounds
        let row = Space.tight + 5 * Size.row
        #expect(clip.minY <= row && clip.maxY >= row + Size.row, "row at \(row), seen \(clip)")
        try await press(#selector(NSResponder.insertNewline(_:)))
        #expect(search.text == "5")
    }

    @Test func anotherFieldDoesNotTakeTheKeyboard() async throws {
        search.focus = 1
        try await settle()
        #expect(isTyping)
        window.makeFirstResponder(nil)
        try await settle()
        search.place = 1
        try await settle()
        #expect(!isTyping)
        // The next request is one to the new field.
        search.focus = 2
        try await settle()
        #expect(isTyping)
    }

    @Test func anotherFieldGoesOnWhereSomebodyWasTyping() async throws {
        search.text = "galaxy"
        try await settle()
        let old = try field()
        window.makeFirstResponder(old)
        old.currentEditor()?.selectedRange = NSRange(location: 3, length: 0)
        search.place = 1
        try await settle()
        let new = try field()
        #expect(new !== old && isTyping)
        #expect(new.currentEditor()?.selectedRange == NSRange(location: 3, length: 0))
    }

    @Test func anotherFieldKeepsTheRowsAsTheyWere() async throws {
        (search.text, search.rows) = ("app:ch", [.init(id: "chat", title: "Chat")])
        try await settle()
        window.makeFirstResponder(try field())
        for (key, isOpen) in [(#selector(NSResponder.moveDown(_:)), true), (#selector(NSResponder.cancelOperation(_:)), false)] {
            (window.firstResponder as? NSTextView)?.doCommand(by: key)
            try await settle()
            search.place += 1
            try await settle()
            #expect(isTyping && search.isOpen == isOpen)
        }
    }
}
