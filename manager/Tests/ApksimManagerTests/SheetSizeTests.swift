import AppKit
import SwiftUI
import Testing
@testable import ApksimManager
@testable import ManagerCore

/// The sheet that creates instances in the app's smallest window.
@MainActor @Suite(.serialized) struct SheetSizeTests {
    private let store: Store

    init() throws {
        store = Store(try Refusing(["i00000011aa"]), NoSettings())
    }

    @Test(arguments: [(CGSize(width: 1100, height: 640), false), (CGSize(width: 1600, height: 960), true)])
    func theSheetFitsTheWindow(_ size: CGSize, _ isWide: Bool) async throws {
        let interface = Interface()
        interface.showDesk(store)
        let window = NSWindow(contentRect: NSRect(origin: .zero, size: size), styleMask: [.titled, .resizable], backing: .buffered, defer: true)
        window.isReleasedWhenClosed = false
        window.contentViewController = NSHostingController(rootView: MainView(store: store, interface: interface))
        window.setContentSize(size)
        // A sheet is only attached to a window that is in the window list: unseen, behind the rest, and not active.
        window.alphaValue = 0
        window.orderBack(nil)
        defer { window.close() }
        try await settle(window)
        interface.creating = true
        try await settle(window)
        let sheet = try #require(window.attachedSheet)
        // What the window has, which may be a little more than what was asked of it, or less on a small screen.
        let room = window.contentLayoutRect.size
        if isWide {
            if room.width >= 1320 && room.height >= 780 {
                #expect(sheet.frame.size == CGSize(width: 1320, height: 780))
            } else {
                // A CI runner's screen holds no window this large.
                #expect(sheet.frame.width == min(room.width, 1320) && sheet.frame.height <= min(room.height, 780), "\(sheet.frame.size) in \(room)")
            }
        } else {
            #expect(sheet.frame.width == room.width && sheet.frame.height <= room.height, "\(sheet.frame.size) in \(room)")
            #expect(sheet.frame.height >= size.height - 60, "\(sheet.frame.size) in \(room)")
            #expect(room.width <= size.width && room.height < 780)
        }
        window.endSheet(sheet)
    }

    /// What hangs out of the form's scroll view is cut off: the list of a field low in the form stays inside it, over the
    /// field when there is no room under it, so that its last row ("Tạo ...") can be seen and clicked.
    @Test func theListsStayInTheForm() async throws {
        // Names for each list to have rows of, more than the two it shows of tags.
        let ids = ["i00000011aa", "i00000022bb", "i00000033cc"], backend = try Refusing(ids)
        for (id, name) in zip(ids, ["Hai", "Hiệu năng", "Họ"]) {
            (backend.rows[id]!.details!.category, backend.rows[id]!.details!.tags) = (name, [name])
        }
        let store = Store(backend, NoSettings())
        let interface = Interface()
        interface.showDesk(store)
        let size = CGSize(width: 1100, height: 640)
        let window = NSWindow(contentRect: NSRect(origin: .zero, size: size), styleMask: [.titled, .resizable], backing: .buffered, defer: true)
        window.isReleasedWhenClosed = false
        window.contentViewController = NSHostingController(rootView: MainView(store: store, interface: interface))
        window.setContentSize(size)
        window.alphaValue = 0
        window.orderBack(nil)
        defer { window.close() }
        try await settle(window)
        interface.creating = true
        try await settle(window)
        let sheet = try #require(window.attachedSheet)
        defer { window.endSheet(sheet) }
        for label in ["Category", "Tag"] {
            let field = try #require(all(CommandTextField.Field.self, in: sheet.contentView!).first { $0.accessibilityLabel() == label })
            let form = try #require(field.enclosingScrollView)
            // The form at its top: what is low in it is at the bottom edge or past it.
            field.scrollToVisible(field.bounds)
            sheet.makeFirstResponder(field)
            try await settle(window)
            try #require(sheet.firstResponder as? NSTextView).insertText("h", replacementRange: NSRange(location: NSNotFound, length: 0))
            try await settle(window)
            let list = try #require(all(NSScrollView.self, in: form.documentView!).first, "\(label): no list")
            let seen = form.contentView.convert(form.contentView.bounds, to: nil), shown = list.convert(list.bounds, to: nil)
            #expect(seen.insetBy(dx: -1, dy: -1).contains(shown), "\(label): \(shown) in \(seen)")
            #expect(shown.height >= 2 * Size.row, "\(label): \(shown)")
            sheet.makeFirstResponder(nil)
            try await settle(window)
        }
    }

    /// The details scroll too, and the Category field is low in them at the smallest window.
    @Test func theListsStayInTheDetails() async throws {
        // As many rows as a list shows: fewer fit under the Category field as it is.
        let ids = (1...7).map { "i000000\($0)\($0)aa" }, backend = try Refusing(ids)
        for (id, name) in zip(ids, ["Hai", "Hiệu năng", "Họ", "Hằng ngày", "Hồi quy", "Hộp cát", "Hỗ trợ"]) {
            (backend.rows[id]!.details!.category, backend.rows[id]!.details!.tags) = (name, [name])
        }
        let store = Store(backend, NoSettings())
        let size = CGSize(width: 1100, height: 640)
        let interface = Interface()
        interface.manage()
        let window = NSWindow(contentRect: NSRect(origin: .zero, size: size), styleMask: [.titled, .resizable], backing: .buffered, defer: true)
        window.isReleasedWhenClosed = false
        window.contentViewController = NSHostingController(rootView: MainView(store: store, interface: interface))
        window.setContentSize(size)
        window.alphaValue = 0
        window.orderBack(nil)
        defer { window.close() }
        try await settle(window)
        store.selection = [ids[0]]
        try await settle(window)
        for label in ["Category", "Tag"] {
            let field = try #require(all(CommandTextField.Field.self, in: window.contentView!).first { $0.accessibilityLabel() == label })
            let panel = try #require(field.enclosingScrollView)
            field.scrollToVisible(field.bounds)
            window.makeFirstResponder(field)
            try await settle(window)
            try #require(window.firstResponder as? NSTextView).doCommand(by: #selector(NSResponder.moveDown(_:)))
            try await settle(window)
            let list = try #require(all(NSScrollView.self, in: panel.documentView!).first, "\(label): no list")
            let seen = panel.contentView.convert(panel.contentView.bounds, to: nil), shown = list.convert(list.bounds, to: nil)
            #expect(seen.insetBy(dx: -1, dy: -1).contains(shown), "\(label): \(shown) in \(seen)")
            #expect(shown.height >= 2 * Size.row, "\(label): \(shown)")
            window.makeFirstResponder(nil)
            try await settle(window)
        }
    }

    private func all<V: NSView>(_ type: V.Type, in view: NSView) -> [V] {
        ((view as? V).map { [$0] } ?? []) + view.subviews.flatMap { all(type, in: $0) }
    }

    /// The list of devices has this much at the smallest window: its filters go to a second line, not past the edge.
    @Test func theFiltersFitBesideTheForm() throws {
        let width: CGFloat = 1100 - 430 - 1 - 2 * Space.margin
        let host = NSHostingController(rootView: DevicePicker(store: store, browser: store.browser, chosen: .constant([]), highlighted: nil))
        #expect(host.sizeThatFits(in: CGSize(width: width, height: 500)).width <= width)
    }

    /// A screen on its side is narrower than the form and the filters side by side: nothing may hang out of either side.
    @Test func theSheetIsWholeOnANarrowScreen() async throws {
        let size = CGSize(width: 945, height: 780)
        var sheet = BatchSheet(store: store, dropped: [], picked: [])
        sheet.room = size
        let window = NSWindow(contentRect: NSRect(origin: .zero, size: size), styleMask: [.titled], backing: .buffered, defer: true)
        window.isReleasedWhenClosed = false
        window.contentViewController = NSHostingController(rootView: sheet)
        window.setContentSize(size)
        window.alphaValue = 0
        window.orderBack(nil)
        defer { window.close() }
        try await settle(window)
        let content = window.contentView!
        let views: [NSView] = all(NSScrollView.self, in: content) + all(NSControl.self, in: content)
        #expect(!views.isEmpty)
        for view in views where !view.isHiddenOrHasHiddenAncestor {
            // What a scroll view holds past its edges is scrolled to.
            if view.enclosingScrollView != nil { continue }
            let frame = view.convert(view.bounds, to: content)
            #expect(frame.minX >= -1 && frame.maxX <= content.bounds.width + 1, "\(type(of: view)): \(frame) in \(content.bounds.width)")
        }
    }

    /// The window's smallest width is more than a screen on its side has.
    @Test func theSheetIsNoWiderThanTheScreen() async throws {
        let interface = Interface()
        interface.showDesk(store)
        let size = CGSize(width: 1100, height: 640)
        let window = NSWindow(contentRect: NSRect(origin: .zero, size: size), styleMask: [.titled, .resizable], backing: .buffered, defer: true)
        window.isReleasedWhenClosed = false
        window.contentViewController = NSHostingController(rootView: MainView(store: store, interface: interface))
        window.setContentSize(size)
        window.alphaValue = 0
        window.orderBack(nil)
        defer { window.close() }
        try await settle(window)
        // The window was told of its own screen; this one stands in for a narrower one.
        interface.screenWidth = 800
        interface.creating = true
        try await settle(window)
        let sheet = try #require(window.attachedSheet)
        defer { window.endSheet(sheet) }
        #expect(sheet.frame.width <= 800, "\(sheet.frame.size)")
    }

    private func settle(_ window: NSWindow) async throws {
        for _ in 0..<10 {
            window.layoutIfNeeded()
            try await Task.sleep(for: .milliseconds(30))
        }
    }
}
