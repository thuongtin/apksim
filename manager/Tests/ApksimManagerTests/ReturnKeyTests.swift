import AppKit
import Observation
import SwiftUI
import Testing
@testable import ApksimManager
@testable import ManagerCore

/// Return in the fields that choose: it takes what is typed or highlighted, and what is chosen already stays.
@MainActor @Suite(.serialized) struct ReturnKeyTests {
    @Observable final class Form {
        var chosen: [String] = []
        var brand: String?
        var submitted = 0
        var height: CGFloat = 370
    }

    private struct Fields: View {
        let store: Store
        @Bindable var form: Form
        let key: Key
        let multiple: Bool
        var offered: [Choice]?

        var body: some View {
            ChoiceField(store: store, key: key, selection: $form.chosen, multiple: multiple, allowsNew: true, allowsNone: true,
                        offered: offered, submit: { form.submitted += 1 })
        }
    }

    /// A field in a scroll view whose height the test changes, as a form that is scrolled leaves less room for a list.
    private struct Shrinking: View {
        let store: Store
        @Bindable var form: Form

        var body: some View {
            ScrollView {
                ChoiceField(store: store, key: .category, selection: $form.chosen, multiple: false,
                            offered: (1...7).map { Choice(id: "\($0)", title: "Loại \($0)") })
            }
            .environment(\.listsStayInView, true)
            .frame(height: form.height)
        }
    }

    private let form = Form(), store: Store
    private let window = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 560, height: 390), styleMask: [.titled], backing: .buffered, defer: true)

    init() throws {
        let ids = ["i00000011aa", "i00000022bb"], backend = try Refusing(ids)
        for (id, name) in zip(ids, ["Alpha", "Beta"]) {
            (backend.rows[id]!.details!.category, backend.rows[id]!.details!.tags) = (name, [name])
        }
        store = Store(backend, NoSettings())
        window.isReleasedWhenClosed = false
    }

    private func show(_ view: some View) async throws {
        window.contentView = NSHostingView(rootView: view)
        try await settle()
        window.makeFirstResponder(try #require(field(in: window.contentView!)))
        try await settle()
    }

    private func settle() async throws {
        for _ in 0..<5 {
            window.layoutIfNeeded()
            try await Task.sleep(for: .milliseconds(20))
        }
    }

    private func field(in view: NSView) -> CommandTextField.Field? {
        view as? CommandTextField.Field ?? view.subviews.lazy.compactMap { field(in: $0) }.first
    }

    private func scrolls(in view: NSView) -> [NSScrollView] {
        ((view as? NSScrollView).map { [$0] } ?? []) + view.subviews.flatMap { scrolls(in: $0) }
    }

    private var editor: NSTextView? { window.firstResponder as? NSTextView }

    private func press(_ keys: Selector...) async throws {
        for key in keys {
            try #require(editor).doCommand(by: key)
            try await settle()
        }
    }

    private func type(_ text: String) async throws {
        try #require(editor).insertText(text, replacementRange: NSRange(location: NSNotFound, length: 0))
        try await settle()
    }

    private let enter = #selector(NSResponder.insertNewline(_:)), down = #selector(NSResponder.moveDown(_:)), up = #selector(NSResponder.moveUp(_:))
    private let tab = #selector(NSResponder.insertTab(_:)), escape = #selector(NSResponder.cancelOperation(_:))

    @Test(arguments: [(Key.category, false), (.tag, true)]) func returnAgainKeepsWhatIsChosen(_ key: Key, _ multiple: Bool) async throws {
        try await show(Fields(store: store, form: form, key: key, multiple: multiple))
        try await type("beta")
        try await press(enter)
        #expect(form.chosen == ["Beta"] && form.submitted == 0)
        // The list is open still, and its first row is another one.
        try await press(enter)
        #expect(form.chosen == ["Beta"] && form.submitted == 1)
        // Spaces are nothing typed, for Tab too.
        try await type(" ")
        try await press(enter)
        #expect(form.chosen == ["Beta"] && form.submitted == 2)
        try await type(" ")
        try await press(tab)
        #expect(form.chosen == ["Beta"] && form.submitted == 2)
    }

    @Test func theArrowsAndTypingStillChooseAnother() async throws {
        form.chosen = ["Beta"]
        try await show(Fields(store: store, form: form, key: .category, multiple: false))
        // The first opens the list: Alpha, then "Chưa xếp".
        try await press(down, down, down)
        try await press(enter)
        #expect(form.chosen == [Catalog.none] && form.submitted == 0)
        try await type("alp")
        try await press(enter)
        #expect(form.chosen == ["Alpha"] && form.submitted == 0)
        // Its own name typed again is not another one.
        try await type("Alpha")
        try await press(escape, enter)
        #expect(form.chosen == ["Alpha"] && form.submitted == 0)
        // Return took it out of the field, so the next one is the form's.
        try await press(enter)
        #expect(form.chosen == ["Alpha"] && form.submitted == 1)
    }

    @Test func returnTakesTheFirstRowWhenNothingIsChosen() async throws {
        try await show(Fields(store: store, form: form, key: .category, multiple: false))
        try await press(down, enter)
        #expect(form.chosen == ["Alpha"] && form.submitted == 0)
    }

    /// "Ma" and "Mã" are two names: typing one without its accent finds it, but Return keeps what was typed.
    @Test(arguments: [false, true]) func returnKeepsTheAccentsAsTyped(_ multiple: Bool) async throws {
        let names = ["Mã", "Điện thoại"].map { Choice(id: $0, title: $0) }
        try await show(Fields(store: store, form: form, key: .tag, multiple: multiple, offered: names))
        try await type("Ma")
        try await press(enter)
        #expect(form.chosen == ["Ma"])
        // Chosen already: Return again does not take the other one in its place.
        try await type("Ma")
        try await press(enter)
        #expect(form.chosen == ["Ma"])
        // The other one is in the list still, under what was typed.
        form.chosen = []
        try await settle()
        try await type("Ma")
        try await press(down, enter)
        #expect(form.chosen == ["Mã"])
        // The start of a name takes the suggestion, and so does its own name in another case.
        form.chosen = []
        try await settle()
        try await type("dien")
        try await press(enter)
        #expect(form.chosen == ["Điện thoại"])
        form.chosen = []
        try await settle()
        try await type("mã")
        try await press(enter)
        #expect(form.chosen == ["Mã"])
    }

    /// Its own name is taken, not the one without the accent that ranks the same.
    @Test func returnTakesTheNameWithTheAccentsTyped() async throws {
        let names = ["Ma", "Mã"].map { Choice(id: $0, title: $0) }
        try await show(Fields(store: store, form: form, key: .category, multiple: false, offered: names))
        try await type("Mã")
        try await press(enter)
        #expect(form.chosen == ["Mã"])
    }

    @Test func returnTakesNoneTypedWithoutAccents() async throws {
        let offered = [Choice(id: Catalog.none, title: "Chưa xếp"), Choice(id: "Beta", title: "Beta")]
        try await show(Fields(store: store, form: form, key: .category, multiple: false, offered: offered))
        try await type("chua xep")
        try await press(enter)
        #expect(form.chosen == [Catalog.none])
    }

    /// "Chưa xếp" is never made a category, also by a field that does not offer it.
    @Test(arguments: ["Chưa xếp", "chua xep", "Chưa\u{A0}xếp", "Chưa x\u{200B}ếp"]) func noCategoryIsNamedForNone(_ name: String) async throws {
        try await show(Fields(store: store, form: form, key: .category, multiple: false, offered: [Choice(id: "Beta", title: "Beta")]))
        try await type(name)
        try await press(enter)
        #expect(form.chosen == [])
        try await type(name)
        try await press(tab)
        #expect(form.chosen == [])
    }

    /// The row that says what is chosen names it, not what was typed.
    @Test func theChosenRowNamesWhatIsChosen() {
        let names = ["Mã", "Ma"].map { Choice(id: $0, title: $0) }
        let field = ChoiceField(store: store, key: .tag, selection: .constant(["Ma"]), allowsNew: true, offered: names)
        #expect(field.rows("ma").first?.title == "Đã chọn \"Ma\"")
    }

    @Test func theArrowsGoFromAppToApp() async throws {
        let apps = ["Shop 2", "Shop 1", "Chat"].map { Choice(id: "/library/\($0).apk", title: $0) }
        try await show(Fields(store: store, form: form, key: .app, multiple: true, offered: apps))
        // Words that find apps offer no file of that name between them.
        try await type("shop")
        try await press(down, enter)
        #expect(form.chosen == [apps[1].id])
        // A path does, and so do words that find nothing.
        try await type("/x/chat.apk")
        try await press(enter)
        #expect(form.chosen == [apps[1].id, "/x/chat.apk"])
        try await type("nothing")
        try await press(enter)
        #expect(form.chosen == [apps[1].id, "/x/chat.apk", "nothing"])
    }

    /// Return takes the highlighted row, so it stays in sight when the list gets fewer rows while it is open.
    @Test func aListMadeShorterKeepsTheHighlightedRowInSight() async throws {
        try await show(Shrinking(store: store, form: form))
        // Opened, and from the first row up to the last.
        try await press(down, down, up, up)
        form.height = 130
        try await settle()
        let outer = try #require(scrolls(in: window.contentView!).first)
        let inside = try #require(outer.documentView)
        let list = try #require(scrolls(in: inside).first)
        let rows = try #require(list.documentView)
        #expect(list.frame.height < 4 * Size.row, "\(list.frame)")
        // The last row ends where the padding under it starts.
        #expect(list.contentView.bounds.maxY >= rows.frame.height - Space.tight - 1, "\(list.contentView.bounds) of \(rows.frame)")
    }

    @Test func theDetailsKeepTheCategory() async throws {
        let id = "i00000022bb"
        try await show(OverviewTab(store: store, instance: try #require(store.byID[id])))
        try await press(down, enter)
        #expect(store.byID[id]?.categoryID == "Beta" && !store.isSaving)
    }

    @Test func theBrandStays() async throws {
        let brands = ["Acer", "Google"].map { Choice(id: $0, title: $0) }
        try await show(BrandField(brands: brands, brand: Binding { form.brand } set: { form.brand = $0 }))
        try await type("goo")
        try await press(enter)
        try await press(enter)
        #expect(form.brand == "Google")
    }

    @Test func returnAppliesTheSheet() async throws {
        let ids: Set = ["i00000011aa", "i00000022bb"]
        try await show(AssignSheet(store: store, assign: .init(key: .category, ids: ids)))
        // Nothing chosen and no list: nothing to apply.
        try await press(enter)
        #expect(store.byID["i00000011aa"]?.categoryID == "Alpha")
        try await type("beta")
        try await press(enter)
        #expect(store.byID["i00000011aa"]?.categoryID == "Alpha")
        try await press(enter)
        #expect(store.byID["i00000011aa"]?.categoryID == "Beta")
        try await wait { !store.isSaving }
    }
}
