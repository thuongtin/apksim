import AppKit
import ManagerCore
import SwiftUI
import Testing
@testable import ApksimManager

/// What a sheet, a menu or the palette was opened for stays what it is about. The selection moves under them when apps that
/// were being added are there, as the window then shows those.
@MainActor @Suite(.serialized) struct FrozenTests {
    private let ids = ["i00000011aa", "i00000022bb", "i00000033cc"]
    private let backend: Refusing, store: Store, interface = Interface()

    init() throws {
        _ = NSApplication.shared
        backend = try Refusing(ids)
        store = Store(backend, NoSettings())
        store.selection = Set(ids.prefix(2))
    }

    /// An app is added while `open` is open.
    private func addApp(under open: () async throws -> Void) async throws {
        backend.isHeld = true
        store.adder.add(batches(["a"]), opens: false)
        try await wait { store.adder.job?.entries[0].phase == .creating }
        try await open()
        backend.isHeld = false
        try await wait { store.adder.job == nil }
        try #require(store.selection == ["new-a"])
    }

    private func tags() -> [String: [String]] { store.byID.mapValues(\.tags) }

    @Test func theSheetGivesTagsToThoseItWasOpenedFor() async throws {
        try await addApp { BatchAction.tag.run(store.selection, store, interface) }
        let sheet = try #require(interface.assigning)
        #expect(sheet.key == .tag && sheet.left(store) == Set(ids.prefix(2)))
        sheet.apply(["mới"], store)
        #expect(tags() == [ids[0]: ["mới"], ids[1]: ["mới"], ids[2]: [], "new-a": []])
    }

    @Test func theSheetPassesOverWhatIsGone() async throws {
        try await addApp { BatchAction.category.run(store.selection, store, interface) }
        let sheet = try #require(interface.assigning)
        backend.hear(.event(.deleted(ids[0])))
        #expect(sheet.left(store) == [ids[1]])
        sheet.apply(["A"], store)
        #expect(store.byID.mapValues(\.categoryID) == [ids[1]: "A", ids[2]: nil, "new-a": nil])
        backend.hear(.event(.deleted(ids[1])))
        #expect(sheet.left(store).isEmpty)
    }

    @Test func theBoxDeletesThoseItAskedAbout() async throws {
        try await addApp { BatchAction.delete.run(store.selection, store, interface) }
        let question = try #require(interface.deleting)
        #expect(question.toDelete(in: store.library.instances) == Set(ids.prefix(2)))
    }

    @Test func theContextMenuIsAboutTheRowsItOpenedOn() async throws {
        let batch = BatchMenu(store, interface), menu = NSMenu()
        try await addApp { batch.menuNeedsUpdate(menu) }
        let item = try #require(menu.items.firstIndex { $0.title == BatchAction.tag.title })
        menu.performActionForItem(at: item)
        #expect(interface.assigning?.ids == Set(ids.prefix(2)))
    }

    @Test func thePaletteIsAboutWhatWasSelectedWhenItOpened() async throws {
        let window = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 900, height: 700), styleMask: [.titled], backing: .buffered, defer: true)
        window.isReleasedWhenClosed = false
        func typing() -> NSTextView? {
            window.layoutIfNeeded()
            return window.firstResponder as? NSTextView
        }
        try await addApp {
            interface.openPalette()
            window.contentView = NSHostingView(rootView: PaletteView(store: store, interface: interface))
            try await wait { typing() != nil }
        }
        typing()?.insertText("them tag", replacementRange: NSRange(location: 0, length: 0))
        try await Task.sleep(for: .milliseconds(100))
        typing()?.doCommand(by: #selector(NSResponder.insertNewline(_:)))
        try await wait { interface.assigning != nil }
        #expect(interface.assigning?.ids == Set(ids.prefix(2)))
    }

    @Test func aFilterIsSavedAsItWasWhenItsNameWasAskedFor() async throws {
        store.selection = []
        store.typed = "quay"
        AppCommand.saveFilter.run(store, interface)
        let query = try #require(interface.naming)
        // As when the apps that were being added are shown.
        store.clearFilters()
        store.saveFilter(query, named: "Của tôi")
        #expect(store.savedFilters.map(\.query) == [query] && !query.isEmpty)
    }
}
