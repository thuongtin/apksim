import AppKit
import SwiftUI
import Testing
@testable import ApksimManager

/// Who has the keyboard once the palette is gone. The window is never on the screen.
@MainActor @Suite(.serialized) struct PaletteFocusTests {
    /// Keeps nothing, and reads nothing of what the app has kept on this Mac.
    private final class NoSettings: UserDefaults {
        override func data(forKey key: String) -> Data? { nil }
        override func set(_ value: Any?, forKey key: String) {}
    }

    private final class ListView: NSView { override var acceptsFirstResponder: Bool { true } }

    private struct Stand: NSViewRepresentable {
        let view: ListView
        func makeNSView(context: Context) -> ListView { view }
        func updateNSView(_ view: ListView, context: Context) {}
    }

    private struct Content: View {
        @Bindable var store: Store
        let interface: Interface, list: ListView

        var body: some View {
            HStack {
                SidebarView(store: store, interface: interface).frame(width: 220)
                VStack {
                    TokenField(label: "Tìm instance", chips: [], text: $store.typed, rows: [], singleLine: true, focus: store.focusSearch,
                               accept: { _ in }, remove: { _ in })
                    Stand(view: list)
                }
            }
            .overlay { if interface.showsPalette { PaletteView(store: store, interface: interface) } }
        }
    }

    private let store = Store(nil, NoSettings()), interface = Interface(), list = ListView(), window: NSWindow

    init() {
        window = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 900, height: 700), styleMask: [.titled], backing: .buffered, defer: true)
        window.isReleasedWhenClosed = false
        window.contentView = NSHostingView(rootView: Content(store: store, interface: interface, list: list))
    }

    private func settle() async throws {
        for _ in 0..<8 {
            window.layoutIfNeeded()
            try await Task.sleep(for: .milliseconds(20))
        }
    }

    /// The label of the field that is typed in; nil when there is none.
    private var field: String? { ((window.firstResponder as? NSTextView)?.delegate as? NSTextField)?.accessibilityLabel() }

    private func press(_ key: Selector) async throws {
        (window.firstResponder as? NSTextView)?.doCommand(by: key)
        try await settle()
    }

    /// Opens it from the list.
    private func open() async throws {
        try await settle()
        window.makeFirstResponder(list)
        interface.openPalette()
        try await settle()
        try #require(field == "Tìm lệnh")
    }

    @Test func closingItGivesTheKeyboardBack() async throws {
        try await open()
        try await press(#selector(NSResponder.cancelOperation(_:)))
        #expect(!interface.showsPalette && window.firstResponder === list)
        // As a click beside it does.
        try await open()
        interface.showsPalette = false
        try await settle()
        #expect(window.firstResponder === list)
    }

    @Test func aLineThatMovesNothingGivesItBackToo() async throws {
        try await open()
        (window.firstResponder as? NSTextView)?.insertText("dang mo", replacementRange: NSRange(location: 0, length: 0))
        try await settle()
        try await press(#selector(NSResponder.insertNewline(_:)))
        #expect(!interface.showsPalette && store.scope == .running && window.firstResponder === list)
    }

    @Test func aCommandThatTakesTheKeyboardKeepsIt() async throws {
        try await open()
        AppCommand.find.run(store, interface)
        try await settle()
        #expect(!interface.showsPalette && field == "Tìm instance")
        try await open()
        AppCommand.category.run(store, interface)
        try await settle()
        #expect(!interface.showsPalette && interface.renamingCategory != nil)
        #expect(window.firstResponder !== list && window.firstResponder is NSTextView && field != "Tìm instance")
    }

    @Test func tabAndShiftTabStayInIt() async throws {
        try await open()
        for key in [#selector(NSResponder.insertTab(_:)), #selector(NSResponder.insertBacktab(_:))] {
            try await press(key)
            #expect(interface.showsPalette && field == "Tìm lệnh")
        }
    }
}
