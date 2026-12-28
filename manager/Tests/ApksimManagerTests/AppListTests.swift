import AppKit
import Observation
import SwiftUI
import Testing
@testable import ApksimManager
@testable import ManagerCore

/// The list of APKs under the App field of the sheet that creates instances: it closes once an app is chosen, and does
/// not stay over the fields under it. The window is never seen, and the events go to it alone.
@MainActor @Suite(.serialized) struct AppListTests {
    private let store: Store, interface = Interface()
    private let window: NSWindow

    init() throws {
        let ids = ["i00000011aa", "i00000022bb", "i00000033cc"], backend = try Refusing(ids)
        for (id, name) in zip(ids, ["alpha", "beta", "gamma"]) {
            (backend.rows[id]!.details!.app.apk, backend.rows[id]!.details!.app.package) = ("/\(name).apk", "dev.example.\(name)")
            backend.rows[id]!.details!.tags = ["blue", "green"]
        }
        store = Store(backend, NoSettings())
        for name in ["blue", "green"] { _ = store.addCategory(name) }
        window = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 1320, height: 800), styleMask: [.titled, .resizable],
                          backing: .buffered, defer: true)
        window.isReleasedWhenClosed = false
    }

    private func settle(_ window: NSWindow) async throws {
        for _ in 0..<10 {
            window.layoutIfNeeded()
            try await Task.sleep(for: .milliseconds(30))
        }
    }

    private func all<V: NSView>(_ type: V.Type, in view: NSView) -> [V] {
        ((view as? V).map { [$0] } ?? []) + view.subviews.flatMap { all(type, in: $0) }
    }

    /// The sheet with the insertion point in its App field.
    private func open() async throws -> (sheet: NSWindow, field: CommandTextField.Field) {
        interface.showDesk(store)
        window.contentViewController = NSHostingController(rootView: MainView(store: store, interface: interface))
        window.setContentSize(NSSize(width: 1320, height: 800))
        window.alphaValue = 0
        window.orderBack(nil)
        try await settle(window)
        interface.creating = true
        try await settle(window)
        let sheet = try #require(window.attachedSheet)
        let field = try #require(all(CommandTextField.Field.self, in: sheet.contentView!).first { $0.accessibilityLabel() == "App" })
        sheet.makeFirstResponder(field)
        try await settle(sheet)
        return (sheet, field)
    }

    private func close() {
        if let sheet = window.attachedSheet { window.endSheet(sheet) }
        window.close()
    }

    /// The App field's list: the only other scroll view in the form's document is the form's own.
    private func list(_ field: CommandTextField.Field) -> NSScrollView? {
        field.enclosingScrollView.flatMap { all(NSScrollView.self, in: $0.documentView!).first }
    }

    private func press(_ key: Selector, in sheet: NSWindow) async throws {
        try #require(sheet.firstResponder as? NSTextView).doCommand(by: key)
        try await settle(sheet)
    }

    private func type(_ text: String, in sheet: NSWindow) async throws {
        try #require(sheet.firstResponder as? NSTextView).insertText(text, replacementRange: NSRange(location: NSNotFound, length: 0))
        try await settle(sheet)
    }

    /// A click in the field's text, given to the view under it as a key window would: this one never is, and keeps a first
    /// click to itself. The text view follows the mouse until it is let go, and takes that from the queue, so it is put
    /// there first. Putting it there stops the run loop that runs, so this has one of its own: else it is the one the tests
    /// run in, and the process ends there.
    private func click(_ field: CommandTextField.Field, in sheet: NSWindow) {
        let box = field.convert(field.bounds, to: nil), number = sheet.windowNumber
        RunLoop.main.perform {
            MainActor.assumeIsolated {
                func event(_ kind: NSEvent.EventType) -> NSEvent {
                    NSEvent.mouseEvent(with: kind, location: NSPoint(x: box.midX, y: box.midY), modifierFlags: [],
                                       timestamp: ProcessInfo.processInfo.systemUptime, windowNumber: number, context: nil,
                                       eventNumber: 0, clickCount: 1, pressure: 1)!
                }
                NSApp.postEvent(event(.leftMouseUp), atStart: false)
                let down = event(.leftMouseDown)
                NSApp.window(withWindowNumber: number)?.contentView?.superview?.hitTest(down.locationInWindow)?.mouseDown(with: down)
            }
        }
        RunLoop.main.run(until: Date(timeIntervalSinceNow: 0.3))
    }

    /// The field has its placeholder only while nothing is chosen.
    private func chosen(_ field: CommandTextField.Field) -> Bool { field.placeholderString == "" }

    @Test(arguments: [#selector(NSResponder.insertNewline(_:)), #selector(NSResponder.insertTab(_:))])
    func takingARowByKeyClosesTheList(_ key: Selector) async throws {
        let (sheet, field) = try await open()
        defer { close() }
        try await type("alp", in: sheet)
        try #require(list(field) != nil)
        try await press(key, in: sheet)
        #expect(chosen(field))
        #expect(list(field) == nil)
        // More can be added: typing and the arrows bring the list back.
        try await type("b", in: sheet)
        #expect(list(field) != nil)
        try await press(#selector(NSResponder.insertNewline(_:)), in: sheet)
        #expect(list(field) == nil)
        try await press(#selector(NSResponder.moveDown(_:)), in: sheet)
        #expect(list(field) != nil)
        try await press(#selector(NSResponder.cancelOperation(_:)), in: sheet)
        #expect(list(field) == nil)
    }

    @Test func clickingTheFieldOpensTheListAgain() async throws {
        let (sheet, field) = try await open()
        defer { close() }
        try await press(#selector(NSResponder.moveDown(_:)), in: sheet)
        try await press(#selector(NSResponder.insertNewline(_:)), in: sheet)
        try #require(chosen(field) && list(field) == nil)
        #expect(sheet.firstResponder is NSTextView, "the insertion point stays")
        click(field, in: sheet)
        try await settle(sheet)
        #expect(list(field) != nil)
    }

    @Observable final class Handed {
        var times = 0
    }

    private struct Line: View {
        let store: Store
        let handed: Handed
        @State private var chosen: [String] = []

        var body: some View {
            ChoiceField(store: store, key: .app, selection: $chosen, close: handed.times)
                .frame(maxHeight: .infinity, alignment: .top)
        }
    }

    /// What the file panel and a drop hand over is chosen outside the field: the sheet tells it to close.
    @Test func filesHandedOverCloseTheList() async throws {
        let handed = Handed()
        window.contentView = NSHostingView(rootView: Line(store: store, handed: handed))
        window.setContentSize(NSSize(width: 500, height: 400))
        try await settle(window)
        let field = try #require(all(CommandTextField.Field.self, in: window.contentView!).first)
        window.makeFirstResponder(field)
        try await press(#selector(NSResponder.moveDown(_:)), in: window)
        try #require(!all(NSScrollView.self, in: window.contentView!).isEmpty)
        handed.times += 1
        try await settle(window)
        #expect(all(NSScrollView.self, in: window.contentView!).isEmpty)
        try await type("alp", in: window)
        #expect(!all(NSScrollView.self, in: window.contentView!).isEmpty)
    }

    /// A drop on the sheet itself: what takes the files tells the list of apps to close.
    @Test func aDropOnTheSheetClosesTheList() async throws {
        let (sheet, field) = try await open()
        defer { close() }
        // Words that filter the list, left in the field when the files come.
        try await type("alp", in: sheet)
        try #require(list(field) != nil)
        let content = try #require(sheet.contentView)
        let file = URL(filePath: "/nowhere/dropped.apk")
        let drag = Drag([file], sheet, NSPoint(x: content.bounds.midX, y: content.bounds.midY))
        let taker = try #require(all(NSView.self, in: content).reversed().first {
            !$0.registeredDraggedTypes.isEmpty && $0.bounds.contains($0.convert(drag.draggingLocation, from: nil))
                && !$0.draggingEntered(drag).isEmpty
        })
        _ = taker.draggingUpdated(drag)
        #expect(taker.prepareForDragOperation(drag) && taker.performDragOperation(drag))
        taker.concludeDragOperation(drag)
        // Optional: AppKit asks first, and the view SwiftUI takes drops with on macOS 15 has none.
        if taker.responds(to: #selector(NSView.draggingEnded(_:))) { taker.draggingEnded(drag) }
        try await settle(sheet)
        #expect(list(field) == nil)
        // Return must not take them for the path of a file.
        #expect(field.stringValue == "")
        try await press(#selector(NSResponder.insertNewline(_:)), in: sheet)
        #expect(!chosen(field))
    }

    /// Category takes one value, so its list closes as the App field's does. Tag takes more, and its list stays.
    @Test(arguments: [("Category", true), ("Tag", false)])
    func takingARowOfAnotherField(_ label: String, closes: Bool) async throws {
        let (sheet, _) = try await open()
        defer { close() }
        let field = try #require(all(CommandTextField.Field.self, in: sheet.contentView!).first { $0.accessibilityLabel() == label })
        sheet.makeFirstResponder(field)
        try await settle(sheet)
        try await press(#selector(NSResponder.moveDown(_:)), in: sheet)
        try #require(list(field) != nil)
        try await press(#selector(NSResponder.insertNewline(_:)), in: sheet)
        #expect((list(field) == nil) == closes)
        // Typing brings a closed one back.
        try await type("gr", in: sheet)
        #expect(list(field) != nil)
    }
}
