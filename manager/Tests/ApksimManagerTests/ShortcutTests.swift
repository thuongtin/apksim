import AppKit
import SwiftUI
import Testing
@testable import ApksimManager

/// The commands' shortcuts, in a menu that is never on the screen.
@MainActor struct ShortcutTests {
    private let store = Store(nil, NoSettings()), interface = Interface(), menu: NSMenu

    init() {
        _ = NSApplication.shared  // sends a menu item's action
        menu = NSHostingMenu(rootView: ForEach(AppCommand.allCases) { [store, interface] in CommandItem($0, store, interface) })
        menu.update()
    }

    /// Chooses what has this shortcut, as `KeyDriver` does.
    private func press(_ key: String, _ modifiers: NSEvent.ModifierFlags) throws {
        menu.performActionForItem(at: try #require(menu.items.firstIndex { $0.keyEquivalent == key && $0.keyEquivalentModifierMask == modifiers }))
    }

    private func pressLibrary() throws { try press("k", [.command, .shift]) }
    private func pressCreate() throws { try press("n", .command) }

    @Test func openTheLibraryAndTheForm() throws {
        try pressLibrary()
        #expect(interface.showsLibrary && !interface.creating)
        interface.showsLibrary = false
        try pressCreate()
        #expect(interface.creating && !interface.showsLibrary)
    }

    /// Or the second would come up when the first is closed.
    @Test func openNoSecondSheet() throws {
        interface.showsLibrary = true
        try pressCreate()
        #expect(!interface.creating)
        (interface.showsLibrary, interface.creating) = (false, true)
        try pressLibrary()
        #expect(!interface.showsLibrary)
        (interface.creating, interface.isLeaving) = (false, true)
        try pressCreate()
        try pressLibrary()
        #expect(!interface.creating && !interface.showsLibrary)
        interface.isLeaving = false
        try pressCreate()
        #expect(interface.creating)
    }

    @Test func areNotTheSameForTwoCommands() {
        let keys = AppCommand.allCases.map(\.keys).filter { !$0.isEmpty }
        #expect(Set(keys).count == keys.count)
    }
}
