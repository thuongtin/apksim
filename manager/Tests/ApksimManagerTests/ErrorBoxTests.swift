import AppKit
import SwiftUI
import Testing
@testable import ApksimManager
@testable import ManagerCore

/// The boxes that say what went wrong: their words can be copied whole. The window is never seen, and the clipboard is
/// the test's own.
@MainActor @Suite(.serialized) struct ErrorBoxTests {
    private let backend = DemoBackend(count: 4), interface = Interface()
    private let store: Store
    private let window = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 1320, height: 800), styleMask: [.titled, .resizable],
                                  backing: .buffered, defer: true)
    /// Longer than a box holds, and what to do at its end.
    private let why = "Chưa xóa hết. Các mục chưa xóa được:\n"
        + (1...40).map { "  /Users/nobody/Library/Application Support/apksim/instances/i00000011aa/data/locked-\($0).txt\n" }.joined()
        + "Sau đó chạy lệnh này trong Terminal: `apksim instance delete i00000011aa --yes`"

    init() {
        store = Store(backend, NoSettings())
        window.isReleasedWhenClosed = false
        interface.pasteboard = NSPasteboard.withUniqueName()
    }

    private func wait(for done: () -> Bool) async throws {
        for _ in 0..<200 where !done() {
            window.layoutIfNeeded()
            try await Task.sleep(for: .milliseconds(20))
        }
        try #require(done())
    }

    private func all<V: NSView>(_ type: V.Type, in view: NSView) -> [V] {
        ((view as? V).map { [$0] } ?? []) + view.subviews.flatMap { all(type, in: $0) }
    }

    private func button(_ title: String) -> NSButton? {
        window.attachedSheet.flatMap { all(NSButton.self, in: $0.contentView!).first { $0.title == title } }
    }

    private func show() {
        interface.showDesk(store)
        window.contentViewController = NSHostingController(rootView: MainView(store: store, interface: interface))
        window.setContentSize(NSSize(width: 1320, height: 800))
        window.alphaValue = 0
        window.orderBack(nil)
    }

    private func close() {
        if let sheet = window.attachedSheet { window.endSheet(sheet) }
        window.close()
        interface.pasteboard.releaseGlobally()
    }

    private var copied: String? { interface.pasteboard.string(forType: .string) }

    @Test func aFailureIsCopiedWholeAndStays() async throws {
        show()
        defer { close() }
        store.tell(Failure(title: "Không xóa được alpha", why: why))
        try await wait { button("Sao chép") != nil }
        try #require(button("Sao chép")).performClick(nil)
        #expect(copied == "Không xóa được alpha\n" + why)
        // Told again, with the same buttons.
        try await wait { interface.telling == nil }
        try await wait { interface.telling != nil && button("Đóng") != nil }
        try #require(button("Đóng")).performClick(nil)
        try await wait { interface.telling == nil && window.attachedSheet == nil }
        #expect(store.failures.isEmpty)
    }

    /// The box stays short, with one line for reasons alike and none past the fifth kind. What it copies has each one's.
    @Test func whatIsCopiedHasEveryInstancesOwnWords() async throws {
        show()
        defer { close() }
        try await wait { store.library.instances.count == 4 }
        let ids = (1...9).map { "i000000000\($0)" }
        let reasons = Dictionary(uniqueKeysWithValues: ids.enumerated().map { n, id in
            (id, n < 3 ? "Chạy lệnh `apksim instance delete \(id) --yes`" : "lỗi số \(n)")
        })
        store.tell(Failure("Không xóa được", reasons, of: 9, in: []))
        try await wait { button("Sao chép") != nil }
        try #require(button("Sao chép")).performClick(nil)
        let text = try #require(copied)
        for (n, id) in ids.enumerated() {
            let reason = n < 3 ? "Chạy lệnh `apksim instance delete \(id) --yes`" : "lỗi số \(n)"
            #expect(text.contains("\(id): \(reason)"), "\(id)")
        }
        try await wait { interface.telling != nil && button("Đóng") != nil }
        try #require(button("Đóng")).performClick(nil)
    }

    @Test func theKeyboardCopies() async throws {
        show()
        defer { close() }
        store.tell(Failure(title: "Không xóa được alpha", why: "Hết chỗ trên ổ đĩa"))
        try await wait { button("Sao chép") != nil }
        let key = try #require(NSEvent.keyEvent(with: .keyDown, location: .zero, modifierFlags: [.command, .shift], timestamp: 0,
                                                windowNumber: window.attachedSheet!.windowNumber, context: nil, characters: "C",
                                                charactersIgnoringModifiers: "c", isARepeat: false, keyCode: 8))
        #expect(window.attachedSheet!.performKeyEquivalent(with: key))
        try await wait { copied == "Không xóa được alpha\nHết chỗ trên ổ đĩa" }
    }

    @Test func whatIsAskedAboutAStuckOneIsCopiedAndAskedAgain() async throws {
        backend.stuck = true
        show()
        defer { close() }
        try await wait { store.library.instances.contains(where: \.canStop) }
        let found = store.library.instances.first { $0.canStop }
        let open = try #require(found)
        store.stop([open.id])
        try await wait { button("Sao chép") != nil }
        let asked = Question.force(store.stuck, in: store.library.instances)
        #expect(asked.going.map(\.id) == [open.id])
        try #require(button("Sao chép")).performClick(nil)
        #expect(copied == "\(asked.title)\n\(asked.why)")
        // Nothing is answered, so it is asked again.
        try await wait { interface.forcing == nil }
        try await wait { interface.forcing != nil && button("Để chạy tiếp") != nil }
        try #require(button("Để chạy tiếp")).performClick(nil)
        try await wait { interface.forcing == nil && window.attachedSheet == nil }
        #expect(store.stuck.isEmpty)
    }

    @Test func aLongTextLosesItsMiddleOnly() {
        let shown = Questions.shown(why)
        #expect(shown.hasPrefix("Chưa xóa hết.") && shown.hasSuffix("`apksim instance delete i00000011aa --yes`"))
        #expect(shown.contains("Sao chép") && !shown.contains("locked-20.txt"))
        #expect(Questions.shown("Hết chỗ\ntrên ổ đĩa") == "Hết chỗ\ntrên ổ đĩa")
    }
}
