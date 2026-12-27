import AppKit
import ManagerCore
import SwiftUI

/// Command-K: every command, list and instance by name. In the window itself, not a panel of its own, so that the window
/// stays the one that is used and gets its insertion point back.
struct PaletteView: View {
    let store: Store
    let interface: Interface
    @State private var typed = ""
    /// The line Return runs; nil is the first that can be.
    @State private var chosen: String?
    @State private var focus = FocusBefore()
    /// What was selected when it opened, which its first lines are about for as long as it is open.
    @State private var ids: Set<String>

    init(store: Store, interface: Interface) {
        (self.store, self.interface) = (store, interface)
        _ids = State(initialValue: store.selection)
    }

    private var selected: [Instance] { ids.isEmpty ? [] : store.library.instances.filter { ids.contains($0.id) } }

    var body: some View {
        let lines = lines, sections = Palette.find(lines.map(\.item), typed), items = sections.flatMap(\.items)
        let current = chosen.flatMap { id in items.contains { $0.id == id && $0.isEnabled } ? id : nil } ?? items.first(where: \.isEnabled)?.id
        let run = { (id: String?) in
            guard let line = lines.first(where: { $0.item.id == id }), line.item.isEnabled else { return }
            interface.showsPalette = false
            // After the focus is back where it was: a command may move it on.
            Task { line.run() }
        }
        ZStack(alignment: .top) {
            Color.black.opacity(0.35).ignoresSafeArea().contentShape(Rectangle()).onTapGesture(perform: close).accessibilityHidden(true)
            VStack(spacing: 0) {
                HStack(spacing: Space.near) {
                    Image(systemName: "magnifyingglass").inIconSquare(18).foregroundStyle(.secondary)
                    CommandTextField(text: $typed, label: "Tìm lệnh", placeholder: "Tìm lệnh, instance, category, bộ lọc", focus: 1, size: 18,
                                     opened: {}, ended: leave) { command in
                        switch command {
                        case .down, .up: chosen = Palette.step(items, from: current, by: command == .down ? 1 : -1)
                        case .enter: run(current)
                        case .escape: close()
                        case .tab, .backtab: break
                        case .deleteWhenEmpty: return false
                        }
                        return true
                    }
                    .frame(height: Size.control)
                }
                .padding(.horizontal, Space.margin)
                .padding(.vertical, Space.item)
                Divider()
                if items.isEmpty {
                    Text("Không tìm thấy").font(.main).foregroundStyle(.secondary).frame(maxWidth: .infinity, minHeight: 90)
                } else {
                    PaletteList(sections: sections, current: current, heading: heading, run: run)
                }
                Divider()
                HStack(spacing: Space.card) {
                    Text("↑↓ chọn")
                    Text("↩ chạy")
                    Text("esc đóng")
                    Spacer()
                }
                .font(.note)
                .foregroundStyle(.secondary)
                .padding(.horizontal, Space.margin)
                .frame(height: Size.row)
            }
            .frame(width: 620)
            .background(.regularMaterial, in: RoundedRectangle(cornerRadius: Size.sheetRadius))
            .background(FocusKeeper(focus: focus))
            .overlay(RoundedRectangle(cornerRadius: Size.sheetRadius).strokeBorder(.white.opacity(0.14)))
            .shadow(color: .black.opacity(0.5), radius: 30, y: 14)
            .padding(.top, 98)
            .accessibilityElement(children: .contain)
            .accessibilityLabel("Bảng lệnh")
            .accessibilityAddTraits(.isModal)
        }
        .onChange(of: typed) { chosen = nil }
    }

    private func close() { interface.showsPalette = false }

    /// The field has lost the insertion point: with the palette still open, something else took it, as Command-F does.
    private func leave() {
        guard interface.showsPalette else { return }
        focus.isTaken = true
        close()
    }

    private func heading(_ group: PaletteItem.Group) -> String {
        switch group {
        case .selection:
            let list = selected
            return list.isEmpty ? "Instance đang chọn" : list.count == 1 ? "Instance đang chọn: \(store.shownName(list[0]))" : "\(list.count) instance đang chọn"
        case .commands: return "Lệnh"
        case .places: return "Đi tới"
        case .instances: return "Instance"
        case .apks: return "Tạo instance từ APK"
        }
    }

    // MARK: What is in it

    private struct Line {
        let item: PaletteItem
        let run: () -> Void
    }

    private var lines: [Line] { actions + commands + places + instances + apks }

    private var actions: [Line] {
        let list = selected
        return BatchAction.allCases.map { action in
            Line(item: PaletteItem(id: "action \(action.id)", group: .selection, title: action.title(for: list), detail: action.note(for: list),
                                   symbol: action.symbol, shortcut: action.keys, isEnabled: action.applies(to: list), isSuggested: true,
                                   also: [action.title])) { action.run(ids, store, interface) }
        }
    }

    private var commands: [Line] {
        AppCommand.allCases.map { command in
            let applies = command.applies(store, interface)
            return Line(item: PaletteItem(id: "command \(command.id)", group: .commands, title: command.title, detail: applies ? "" : "Không áp dụng lúc này",
                                          symbol: command.symbol, shortcut: command.keys, isEnabled: applies,
                                          isSuggested: [.create, .apks, .category, .find].contains(command))) { command.run(store, interface) }
        } + sidebarCommand
    }

    /// The desk has no sidebar.
    private var sidebarCommand: [Line] {
        guard interface.mode == .manage else { return [] }
        return [Line(item: PaletteItem(id: "command sidebar", group: .commands, title: "Ẩn hoặc hiện sidebar", symbol: "sidebar.leading",
                                       shortcut: "⌃⌘S")) { interface.showsSidebar.toggle() }]
    }

    private var places: [Line] {
        func place(_ scope: Scope, _ title: String, isSuggested: Bool = false) -> Line {
            Line(item: PaletteItem(id: "scope \(scope)", group: .places, title: title, detail: "\(store.scopeCounts[scope] ?? 0) instance",
                                   symbol: scope.symbol, isSuggested: isSuggested)) { interface.show(scope, store) }
        }
        return Scope.smartLists.map { place($0, $0.title, isSuggested: [.all, .running, .failed].contains($0)) }
            + store.library.categories.map { place(.category($0.id), $0.name) } + [place(.category(nil), "Chưa xếp")]
            + store.savedFilters.map { filter in
                Line(item: PaletteItem(id: "filter \(filter.id)", group: .places, title: filter.name,
                                       detail: "\(store.savedCounts[filter.id] ?? 0) instance", symbol: "line.3.horizontal.decrease.circle",
                                       also: ["bộ lọc"])) {
                    interface.manage()
                    store.apply(filter)
                }
            }
    }

    private var apks: [Line] {
        store.picks.map { pick in
            Line(item: PaletteItem(id: "apk \(pick.id)", group: .apks, title: pick.title, detail: pick.detail, symbol: pick.symbol)) {
                interface.create(picked: [store.file(ofPick: pick.id)])
            }
        }
    }

    private var instances: [Line] {
        store.library.instances.map { i in
            let app = store.catalog.apps[i.appID], device = store.deviceName(i.deviceID)
            return Line(item: PaletteItem(id: "instance \(i.id)", group: .instances, title: store.shownName(i), detail: device, symbol: app?.symbol ?? "app",
                                          also: [i.id, i.name, app?.name ?? i.appID, device, i.categoryID ?? ""] + i.tags)) {
                // On the desk finding an app opens it; among many it is only shown.
                if interface.mode == .desk {
                    store.reveal(i.id)
                    store.open(i.id)
                } else {
                    interface.reveal(i.id, store)
                }
            }
        }
    }
}

private struct PaletteList: View {
    let sections: [PaletteSection]
    let current: String?
    let heading: (PaletteItem.Group) -> String
    let run: (String?) -> Void
    @State private var height: CGFloat = 0

    var body: some View {
        ScrollViewReader { scroll in
            ScrollView {
                VStack(alignment: .leading, spacing: 0) {
                    ForEach(sections) { section in
                        Text(heading(section.group))
                            .font(.groupTitle)
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                            .padding(.horizontal, Space.item)
                            .frame(height: Size.heading)
                            .padding(.top, Space.near)
                            .accessibilityAddTraits(.isHeader)
                        ForEach(section.items) { item in
                            Button { run(item.id) } label: { PaletteRow(item: item, isCurrent: item.id == current) }
                                .buttonStyle(.plain)
                                .disabled(!item.isEnabled)
                                .id(item.id)
                        }
                    }
                }
                .padding(.horizontal, Space.margin - Space.item)
                .padding(.bottom, Space.near)
                .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { height = $0 }
            }
            .frame(height: min(height, 380))
            .onChange(of: current) { if let current { scroll.scrollTo(current) } }
        }
    }
}

private struct PaletteRow: View {
    let item: PaletteItem
    let isCurrent: Bool

    var body: some View {
        HStack(spacing: Space.near) {
            RowSymbol(name: item.symbol)
            Text(item.title).font(.main)
            Text(item.detail).font(.detail).foregroundStyle(.secondary)
            Spacer(minLength: Space.near)
            Text(item.shortcut).font(.detail).foregroundStyle(.secondary)
        }
        .lineLimit(1)
        .opacity(item.isEnabled ? 1 : 0.45)
        .padding(.horizontal, Space.item)
        .frame(height: Size.row)
        .background(isCurrent ? Color.accentColor.opacity(0.55) : .clear, in: RoundedRectangle(cornerRadius: Size.controlRadius))
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(isCurrent ? .isSelected : [])
    }
}

/// What had the insertion point, or the keyboard, before the palette.
@MainActor private final class FocusBefore {
    private weak var holder: NSResponder?
    private var range: NSRange?
    /// Somebody else has it by now, and keeps it.
    var isTaken = false

    func note(in window: NSWindow) {
        // A field being typed in has the window's editor in its place.
        let now = window.firstResponder, editor = (now as? NSTextView).flatMap { $0.isFieldEditor ? $0 : nil }
        holder = editor?.delegate as? NSResponder ?? now
        range = editor?.selectedRange()
    }

    func giveBack(in window: NSWindow) {
        // The window itself is nobody.
        guard let holder, !isTaken || window.firstResponder === window else { return }
        window.makeFirstResponder(holder)
        // A field selects all it has when it is entered, and the next key would replace that.
        if let range { (holder as? NSTextField)?.currentEditor()?.selectedRange = range }
    }
}

/// Comes and goes with the palette, and has the focus noted and given back then.
private struct FocusKeeper: NSViewRepresentable {
    let focus: FocusBefore

    final class Keeper: NSView {
        var focus: FocusBefore?

        override func viewWillMove(toWindow new: NSWindow?) {
            super.viewWillMove(toWindow: new)
            if let new { focus?.note(in: new) } else if let window { focus?.giveBack(in: window) }
        }
    }

    func makeNSView(context: Context) -> Keeper {
        let view = Keeper()
        view.focus = focus
        return view
    }

    func updateNSView(_ view: Keeper, context: Context) {}
}
