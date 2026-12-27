import AppKit
import ManagerCore
import SwiftUI

/// What stands over the list: how it is shown, a new instance, and the search with its filters.
struct MainToolbar: ToolbarContent {
    let store: Store
    @Bindable var interface: Interface
    let place: SearchPlace
    /// The list's column.
    let width: CGFloat

    /// In the narrowest window the words give way: an item that does not fit is taken out without a word.
    private var isNarrow: Bool { width < 640 }

    var body: some ToolbarContent {
        BoxItem {
            Button { interface.showDesk(store) } label: {
                Image(systemName: AppCommand.desk.symbol).inIconSquare().frame(width: Size.control, height: Size.control)
                    .contentShape(Rectangle())
            }
            .buttonStyle(BoxButtonStyle())
            .modifier(ControlBox())
            .help("Bàn màn hình (⌘0)")
            .accessibilityLabel("Bàn màn hình")
        }
        BoxItem {
            HStack(spacing: 0) {
                if isNarrow {
                    mode(interface.viewMode == .table ? .grid : .table)
                } else {
                    mode(.table)
                    mode(.grid)
                }
            }
            .modifier(ControlBox())
            .accessibilityElement(children: .contain)
            .accessibilityLabel("Kiểu xem")
        }
        BoxItem {
            Button { interface.creating = true } label: {
                HStack(spacing: Space.tight) {
                    Image(systemName: "plus").inIconSquare()
                    if !isNarrow { Text("Tạo").font(.main) }
                }
                .padding(.leading, Space.tight)
                .padding(.trailing, isNarrow ? Space.tight : Space.item)
                .frame(height: Size.control)
                .contentShape(Rectangle())
            }
            .buttonStyle(BoxButtonStyle())
            .modifier(ControlBox())
            .help("Tạo instance (⌘N)")
            .accessibilityLabel("Tạo")
        }
        // An item that was too wide once stays out, however narrow it gets, so each width is an item of its own.
        if width < 640 { search(230) } else if width < 760 { search(250) } else if width < 860 { search(320) } else { search(420) }
    }

    private func mode(_ mode: Interface.ViewMode) -> some View {
        let isTable = mode == .table, isOn = interface.viewMode == mode
        return Button { interface.viewMode = mode } label: {
            Image(systemName: isTable ? "list.bullet" : "square.grid.2x2").inIconSquare()
                .frame(width: isNarrow ? Size.control : 36, height: Size.control)
                .contentShape(Rectangle())
        }
        .buttonStyle(BoxButtonStyle(isOn: isOn))
        .help(isTable ? "Xem dạng bảng (⌘1)" : "Xem dạng lưới (⌘2)")
        .accessibilityLabel(isNarrow ? (isTable ? "Xem dạng bảng" : "Xem dạng lưới") : (isTable ? "Bảng" : "Lưới"))
        .accessibilityAddTraits(isOn ? .isSelected : [])
    }

    private func search(_ width: CGFloat) -> some ToolbarContent {
        BoxItem { SearchField(store: store, interface: interface, place: place).frame(width: width) }
    }
}

/// An item that draws its own box, the same one for all of them: the system gives a segmented control, a button and a
/// view of one's own three different ones, and none at all to some while the window is not in front.
private struct BoxItem<Content: View>: ToolbarContent {
    @ViewBuilder let content: Content

    var body: some ToolbarContent {
        #if compiler(>=6.2)
        if #available(macOS 26, *) {
            // Without the system's box an item has no room of its own around it.
            ToolbarItem { content.padding(.leading, Space.near) }.sharedBackgroundVisibility(.hidden)
        } else {
            ToolbarItem { content }
        }
        #else
        ToolbarItem { content }
        #endif
    }
}

/// Over the details: the button that hides and shows them.
struct DetailToolbar: ToolbarContent {
    let interface: Interface

    var body: some ToolbarContent {
        #if compiler(>=6.2)
        if #available(macOS 26, *) { ToolbarSpacer(.flexible) }
        #endif
        ToolbarItem {
            Button { interface.showsDetail.toggle() } label: { Label("Chi tiết", systemImage: "sidebar.trailing") }
                .help("Ẩn hoặc hiện chi tiết (⌥⌘I)")
        }
    }
}

/// Where the search field is, and whether it wants its suggestions: it stands in the toolbar, which cuts off what hangs
/// below it, so the list draws them.
@MainActor @Observable
final class SearchPlace {
    var listing = TokenField.Listing()
    @ObservationIgnored let typing = CommandTextField.Typing()
    @ObservationIgnored weak var field: NSView?
    @ObservationIgnored weak var list: NSView?

    /// The field's place in the list, from its top left corner. By the screen: in full screen the toolbar has its own window.
    var frame: CGRect {
        guard let field, let list, let above = field.window, let below = list.window else { return .zero }
        let from = above.convertToScreen(field.convert(field.bounds, to: nil)), to = below.convertToScreen(list.convert(list.bounds, to: nil))
        return CGRect(x: from.minX - to.minX, y: to.maxY - from.minY, width: from.width, height: from.height)
    }
}

/// Tells an AppKit view's place, which SwiftUI does not know across the toolbar's edge.
private struct Anchor: NSViewRepresentable {
    let take: (NSView) -> Void

    func makeNSView(context: Context) -> NSView {
        let view = NSView()
        take(view)
        return view
    }

    func updateNSView(_ view: NSView, context: Context) {}
}

/// The token search. Its menu of filters edits the same query.
struct SearchField: View {
    @Bindable var store: Store
    let interface: Interface
    let place: SearchPlace

    private var chips: [TokenField.Chip] {
        store.query.tokens.enumerated().map { n, token in
            .init(id: "\(n) \(token.raw)", prefix: (token.negated ? "-" : "") + token.key.rawValue + ":",
                  title: token.values.joined(separator: ", "))
        }
    }

    var body: some View {
        let suggestions = Suggestions(store)
        HStack(spacing: 0) {
            TokenField(
                label: "Tìm instance", placeholder: "Tìm tên, app:, device:",
                symbol: "magnifyingglass", chips: chips, text: $store.typed, rows: suggestions.rows,
                // "chat" and Return is a plain search; "app:ch" and Return means the first app.
                preselects: suggestions.isKeyed && !store.typed.hasSuffix(" "),
                singleLine: true, focus: store.focusSearch, typing: place.typing,
                elsewhere: { place.listing = $0 }, isBare: true,
                accept: { suggestions.accept($0, store) },
                remove: { id in
                    if let n = chips.firstIndex(where: { $0.id == id }) { store.query.tokens.remove(at: n) }
                },
                submit: store.commitTyped)
            FilterMenu(store: store, interface: interface)
        }
        .modifier(ControlBox())
        .background(Anchor { place.field = $0 })
    }
}

/// What the search offers for what is typed now.
@MainActor private struct Suggestions {
    let all: [Suggestion]
    /// After `tag:` every line is a tag, so none of them says so.
    let isKeyed: Bool

    init(_ store: Store) {
        all = Completion.suggest(store.typed, query: store.query, catalog: store.catalog, counts: store.facets.counts)
        isKeyed = store.typed.split(separator: " ").last?.contains(":") ?? false
    }

    var rows: [TokenField.Row] {
        all.map { .init(id: $0.id, title: $0.title, detail: isKeyed ? "" : $0.detail, symbol: $0.symbol, count: $0.count) }
    }

    func accept(_ id: String, _ store: Store) {
        guard let chosen = all.first(where: { $0.id == id }) else { return }
        let next = Completion.accept(chosen, typed: store.typed, query: store.query)
        store.query = next.query
        store.typed = next.typed
    }
}

/// The search's suggestions, under its field and over the list.
struct SearchSuggestions: View {
    let store: Store
    let place: SearchPlace

    var body: some View {
        GeometryReader { box in
            if place.listing.isOpen {
                let suggestions = Suggestions(store), field = place.frame, width = max(field.width, 320)
                if !suggestions.rows.isEmpty {
                    SuggestionList(label: "Tìm instance", rows: suggestions.rows, current: place.listing.highlighted) {
                        suggestions.accept($0.id, store)
                    }
                    .frame(width: width)
                    .offset(x: max(min(field.minX, box.size.width - width - Space.near), Space.near), y: max(field.maxY, 0) + Space.tight)
                }
            }
        }
        .background(Anchor { place.list = $0 })
    }
}

/// Every filter there is to choose, one menu for each key, at the end of the search field.
private struct FilterMenu: View {
    let store: Store
    let interface: Interface

    var body: some View {
        let active = !store.query.tokens.isEmpty
        Menu {
            ForEach(Key.allCases, id: \.self) { key in
                Menu(key.title) { FilterChoices(store: store, key: key) }
            }
            Divider()
            ForEach([AppCommand.saveFilter, .clearFilter]) { command in
                Button(command.title) { command.run(store, interface) }.disabled(!command.applies(store, interface))
            }
        } label: {
            Image(systemName: "line.3.horizontal.decrease")
                .inIconSquare()
                .foregroundStyle(active ? Color.accentColor : .secondary)
        }
        .menuStyle(.button)
        .buttonStyle(.plain)
        .menuIndicator(.hidden)
        .fixedSize()
        .padding(.trailing, Space.near)
        .help("Chọn bộ lọc")
        .accessibilityLabel("Bộ lọc")
    }
}

private struct FilterChoices: View {
    let store: Store
    let key: Key

    /// Hundreds of tags or proxies do not fit a menu: it has the first ones, and the search field finds the others.
    private var choices: [Choice] { Array((store.catalog.choices[key] ?? []).prefix(60)) }

    var body: some View {
        let counts = store.facets.counts[key] ?? [:]
        ForEach(choices) { choice in
            Toggle(isOn: Binding { store.query.contains(key, choice.value) } set: { _ in store.query.toggle(key, choice.value) }) {
                Text("\(choice.title)  (\(counts[choice.id] ?? 0))")
            }
        }
    }
}
