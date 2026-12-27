import ManagerCore
import SwiftUI

/// The window's first view: a screen for each app that is on or broke, side by side, and the closed ones on a shelf under
/// them, opened with one click. With nothing on, the shelf is the whole view.
struct DeskView: View {
    let store: Store
    let interface: Interface
    @FocusState private var focused: String?
    @Environment(\.accessibilityReduceMotion) private var reducesMotion
    @State private var size = CGSize(width: 760, height: 700)
    @State private var isWindowVisible = false
    @Environment(\.displayScale) private var displayScale
    /// When a click last did something here, by the events' clock.
    @State private var actedAt: TimeInterval?
    /// What the last click that did something was on.
    @State private var actedOn: String?

    private static let edge: CGFloat = Space.margin

    var body: some View {
        let desk = Desk(store.library.instances, dismissed: interface.dismissed, name: store.shownName)
        let hasScreens = !desk.screens.isEmpty
        let cell: CGFloat = hasScreens ? 100 : 132
        let columns = max(Int((size.width - 2 * Self.edge) / cell), 1)
        VStack(spacing: 0) {
            if desk.screens.isEmpty && desk.shelf.isEmpty {
                empty
            } else {
                if hasScreens {
                    screens(desk, columns: columns)
                    Divider()
                }
                shelf(desk, columns: columns, fills: !hasScreens)
            }
        }
        .animation(reducesMotion ? nil : .snappy(duration: 0.25), value: desk.screens.map(\.id))
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .onGeometryChange(for: CGSize.self) { $0.size } action: { size = $0 }
        .background(WindowVisibility { isWindowVisible = $0 }.accessibilityHidden(true))
        // What has the insertion point is what the menus and the panel are about. A Command-click gives it that too, and
        // adds to what is selected: `tap` sees to it.
        .onChange(of: focused) {
            guard let focused else { return }
            // A later click of a double-click gave it to what slid under the pointer: back to the one the first was on,
            // which Return and the panel are about.
            if let actedOn, focused != actedOn, let click, repeats(click) {
                self.focused = actedOn
                return
            }
            // With nothing pressed, the icon that had it went up to the screens and its neighbour was given it: it goes
            // back to the one selected, which Return and the panel are about.
            if !isFromInput {
                if store.selection.count == 1, let chosen = store.selection.first, chosen != focused { self.focused = chosen }
                return
            }
            if !store.selection.contains(focused), !isCommandDown { store.selection = [focused] }
        }
    }

    private var empty: some View {
        VStack(spacing: Space.item) {
            if !store.isReady {
                Text(store.problem == nil ? "Đang đọc danh sách app" : "Chưa đọc được danh sách app").font(.pageMessage)
            } else {
                Image(systemName: "square.and.arrow.down").font(.system(size: 40)).foregroundStyle(.secondary).accessibilityHidden(true)
                Text("Chưa có app nào").font(.pageMessage)
                Text("Kéo file APK vào đây, hoặc bấm Thêm app.").font(.main).foregroundStyle(.secondary)
                Button("Thêm app") { interface.openForm() }.controlSize(.large)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    // MARK: Screens

    private func screens(_ desk: Desk, columns: Int) -> some View {
        GeometryReader { box in
            // The header, the buttons and the margins around the screen.
            let room = (width: 520.0, height: Double(min(max(box.size.height - 170, 180), 640)))
            ScrollViewReader { reader in
                ScrollView(.horizontal) {
                    LazyHStack(alignment: .center, spacing: Space.group) {
                        ForEach(desk.screens) { i in
                            let size = store.screenSize(i.deviceID), app = store.catalog.apps[i.appID]
                            let shape = Desk.screen(width: size?.width ?? 0, height: size?.height ?? 0, within: room)
                            ScreenCard(
                                model: .init(i, name: store.shownName(i), detail: store.stateDetail(i), symbol: app?.symbol ?? "app",
                                             isSelected: store.selection.contains(i.id), push: store.pushes[i.id]),
                                screen: CGSize(width: shape.width, height: shape.height),
                                // The demo's ports are made up, and an Android emulator has none of this kind.
                                port: i.state == .running && !i.isEmulator && !Options.demo ? i.controlPort : nil,
                                pixels: Int(max(shape.width, shape.height) * displayScale), isWindowVisible: isWindowVisible,
                                tap: { tap(i) }, run: { action in act { action.run([i.id], store, interface) } },
                                dismiss: Dismissals.offers(i) ? { act { interface.dismissed.dismiss(i) } } : nil)
                                .modifier(DeskItem(store: store, interface: interface, instance: i, focused: $focused,
                                                   move: { move(desk, i.id, $0, columns) }))
                                .id(i.id)
                        }
                    }
                    .padding(.horizontal, Self.edge)
                    // Centred while they all fit, scrolled once they do not.
                    .frame(minWidth: box.size.width, minHeight: box.size.height)
                }
                .onChange(of: focused) { if let focused, !isPressing { reader.scrollTo(focused) } }
                .onChange(of: store.selection) { show(reader) }
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityLabel("App đang mở")
    }

    // MARK: Shelf

    private func shelf(_ desk: Desk, columns: Int, fills: Bool) -> some View {
        // Room for a name of two lines.
        let icon: CGFloat = fills ? 80 : 52, row = icon + 50
        let rows = (desk.shelf.count + columns - 1) / columns
        // Two lines and the top of the next, which says that there is more.
        let height = min(CGFloat(rows), 2.3) * (row + Space.item)
        return VStack(alignment: .leading, spacing: Space.item) {
            HStack(alignment: .firstTextBaseline) {
                Text(fills ? "Chọn app để mở" : "Chưa mở (\(desk.shelf.count))")
                    .font(fills ? .panelTitle : .groupTitle).monospacedDigit()
                    .accessibilityAddTraits(.isHeader)
                Spacer()
                Text("Bấm một lần để mở").font(.detail).foregroundStyle(.secondary)
            }
            .padding(.horizontal, Self.edge)
            if desk.shelf.isEmpty {
                Text("Mọi app đều đang mở").font(.main).foregroundStyle(.secondary).padding(.horizontal, Self.edge)
            } else {
                ScrollViewReader { reader in
                    ScrollView {
                        LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 0, alignment: .top), count: columns),
                                  spacing: Space.item) {
                            ForEach(desk.shelf) { i in
                                ShelfIcon(model: .init(i, name: store.shownName(i), detail: store.stateDetail(i),
                                                       symbol: store.catalog.apps[i.appID]?.symbol ?? "app",
                                                       isSelected: store.selection.contains(i.id), push: store.pushes[i.id]),
                                          size: icon, tap: { tap(i) })
                                    .modifier(DeskItem(store: store, interface: interface, instance: i, focused: $focused,
                                                       move: { move(desk, i.id, $0, columns) }))
                                    .id(i.id)
                            }
                        }
                        .padding(.horizontal, Self.edge)
                    }
                    .frame(height: fills ? nil : height)
                    .onChange(of: focused) { if let focused, !isPressing { reader.scrollTo(focused) } }
                    .onChange(of: store.selection) { show(reader) }
                }
            }
        }
        .padding(.vertical, Space.card)
        .frame(maxHeight: fills ? .infinity : nil, alignment: .top)
        .accessibilityElement(children: .contain)
        .accessibilityLabel("App chưa mở")
    }

    // MARK: Doing

    /// The one selected, wherever it was selected from. The ids in the scroll views are not optionals.
    private func show(_ reader: ScrollViewProxy) {
        if store.selection.count == 1, let id = store.selection.first, !(isPressing && id == focused) { reader.scrollTo(id) }
    }

    /// A button of the mouse went down on something and is not up yet. What it went down on must stay under the pointer, or
    /// a card that shows only in part would slide away and never get the click.
    private var isPressing: Bool { [.leftMouseDown, .rightMouseDown].contains(NSApp.currentEvent?.type) }

    /// A click opens a closed one and shows the window of an open one; with Command it only selects, for more than one.
    private func tap(_ i: Instance) {
        if isCommandDown {
            if store.selection.remove(i.id) == nil { store.selection.insert(i.id) }
            return
        }
        act {
            actedOn = i.id
            store.selection = [i.id]
            focused = i.id
            if i.state == .running { store.showWindow(i.id) } else if i.canOpen || i.blocked { store.start([i.id]) }
        }
    }

    /// Whether a press of the mouse or of a key is being handled.
    private var isFromInput: Bool { isPressing || NSApp.currentEvent?.type == .keyDown }

    /// Of the event being handled.
    private var isCommandDown: Bool { (NSApp.currentEvent?.modifierFlags ?? NSEvent.modifierFlags).contains(.command) }

    private var click: NSEvent? { NSApp.currentEvent.flatMap { [.leftMouseDown, .leftMouseUp].contains($0.type) ? $0 : nil } }

    private func repeats(_ click: NSEvent) -> Bool {
        Desk.repeats(clickCount: click.clickCount, at: click.timestamp, actedAt: actedAt, interval: NSEvent.doubleClickInterval)
    }

    /// Does what a click asked for, unless it repeats one that did. A key or VoiceOver has no count of clicks.
    private func act(_ action: () -> Void) {
        let click = click
        if let click, repeats(click) { return }
        action()
        if let click { actedAt = click.timestamp }
    }

    private func move(_ desk: Desk, _ id: String, _ direction: MoveCommandDirection, _ columns: Int) {
        let move: Desk.Move = switch direction {
        case .left: .left
        case .right: .right
        case .up: .up
        case .down: .down
        @unknown default: .right
        }
        guard let next = desk.next(from: id, move, columns: columns) else { return }
        store.selection = [next]
        focused = next
    }
}

/// What a screen and an icon share: the keyboard and the context menu.
private struct DeskItem: ViewModifier {
    let store: Store
    let interface: Interface
    let instance: Instance
    let focused: FocusState<String?>.Binding
    let move: (MoveCommandDirection) -> Void

    func body(content: Content) -> some View {
        content
            .modifier(MediaDrop(name: store.shownName(instance), add: interface.create,
                                push: { store.push($0, to: instance.id) }))
            .focusable()
            .focusEffectDisabled()
            .focused(focused, equals: instance.id)
            .onMoveCommand(perform: move)
            .onKeyPress(.return) {
                store.open(instance.id)
                return .handled
            }
            .contextMenu {
                // A closed one has no other way to show its details without opening.
                Button("Chi tiết", systemImage: "info.circle") {
                    store.selection = [instance.id]
                    interface.showsDetail = true
                }
                if Dismissals.offers(instance) && !interface.dismissed.covers(instance) {
                    Button("Bỏ qua lỗi", systemImage: "eye.slash") { interface.dismissed.dismiss(instance) }
                }
                Divider()
                let ids = store.selection.contains(instance.id) ? store.selection : [instance.id]
                let list = store.library.instances.filter { ids.contains($0.id) }
                ForEach(BatchAction.allCases.filter { $0.applies(to: list) }) { action in
                    Button(action.title(for: list), systemImage: action.symbol) { action.run(ids, store, interface) }
                }
            }
    }
}

/// What a screen and an icon show of an instance: a card that has not changed is not drawn again.
struct DeskModel: Equatable {
    let id: String, appID: String, name: String, state: RunState, status: String, symbol: String
    let isSelected: Bool, isCopying: Bool
    let first: [BatchAction]
    let push: PushState?

    @MainActor init(_ i: Instance, name: String, detail: String, symbol: String, isSelected: Bool, push: PushState?) {
        self.push = push
        (id, appID, self.name, state, self.symbol, self.isSelected) = (i.id, i.appID, name, i.mark, symbol, isSelected)
        isCopying = i.stage?.isCopying == true
        status = switch i.mark {
        case .failed: "Lỗi: \(i.fault?.title ?? (detail.isEmpty ? i.mark.title : detail))"
        case .running: i.stage?.title ?? (detail == "Vừa mở" ? "Đang chạy, vừa mở" : "Đang chạy \(detail)")
        case .stopped: i.broken ? "Không đọc được" : i.blocked || i.stage?.isCopying == true ? detail : ""
        default: detail.isEmpty || detail == i.state.title ? i.state.title : "\(i.state.title): \(detail)"
        }
        first = if i.mark == .failed {
            i.state.isOpen ? [.stop, .log] : i.fault?.needsAPK == true && i.canChangeAPK ? [.apk, .log] : [.start, .log]
        } else {
            BatchAction.first(for: i)
        }
    }
}

/// One app that is on: who it is, how it is, its screen and the two things to do first.
private struct ScreenCard: View {
    let model: DeskModel
    let screen: CGSize
    /// Where a running app is asked for its picture; nil when there is none to ask.
    let port: Int?
    let pixels: Int
    let isWindowVisible: Bool
    let tap: () -> Void
    let run: (BatchAction) -> Void
    /// Puts a failed one away; nil for any other.
    let dismiss: (() -> Void)?

    var body: some View {
        let isFailed = model.state == .failed
        let shape = RoundedRectangle(cornerRadius: min(screen.width, screen.height) * 0.11, style: .continuous)
        VStack(spacing: Space.item) {
            VStack(spacing: Space.tight) {
                HStack(spacing: Space.near) {
                    AppIconView(symbol: model.symbol, app: model.appID, size: 28)
                    Text(model.name).font(.panelTitle).lineLimit(1).truncationMode(.middle)
                }
                HStack(spacing: Space.tight) {
                    StateIcon(state: model.state).font(.system(size: 11)).accessibilityHidden(true)
                    Text(model.status).font(.detail).lineLimit(1)
                        .foregroundStyle(isFailed ? Color(nsColor: .systemRed) : .primary)
                }
                .help(model.status)
            }
            // The picture of a running app lies over this; without one, its icon says whose screen this is.
            // A button and not a tap gesture: it takes the first click in a window that is not active.
            Button(action: tap) {
                shape.fill(Color(nsColor: .underPageBackgroundColor))
                    .overlay {
                        VStack(spacing: Space.item) {
                            AppIconView(symbol: model.symbol, app: model.appID, size: min(screen.width, screen.height) * 0.4)
                            if isFailed {
                                Image(systemName: "exclamationmark.triangle.fill").font(.system(size: 32))
                                    .foregroundStyle(Color(nsColor: .systemRed))
                            } else if model.state != .running {
                                ProgressView().controlSize(.small)
                            }
                        }
                    }
                    .overlay {
                        if let port {
                            // A restarted app listens elsewhere, and what the last run showed is not this one's.
                            LiveScreen(port: port, pixels: pixels, isWindowVisible: isWindowVisible)
                                .id(port)
                                .clipShape(shape)
                        }
                    }
                    .overlay(shape.strokeBorder(Color(nsColor: isFailed ? .systemRed : model.state == .running ? .systemGreen : .separatorColor),
                                                lineWidth: 1.5))
                    .frame(width: screen.width, height: screen.height)
                    .contentShape(shape)
            }
            .buttonStyle(AsDrawn())
            // The card is what the keyboard goes to.
            .focusable(false)
            .help(model.state == .running ? "Hiện cửa sổ của \(model.name)" : model.status)
            .overlay(alignment: .bottom) {
                if let push = model.push { PushLine(state: push).padding(Space.near) }
            }
            .accessibilityLabel("Màn hình \(model.name), \(model.status)")
            HStack(spacing: Space.near) {
                ForEach(Array(model.first.enumerated()), id: \.element) { n, action in button(action, isMain: n == 0) }
                if let dismiss {
                    Button("Bỏ qua", action: dismiss)
                        .help("Đưa \(model.name) xuống dải dưới, vẫn đánh dấu lỗi")
                }
            }
            .controlSize(.large)
        }
        // Three buttons need more than two.
        .frame(width: max(screen.width, dismiss == nil ? 210 : 290))
        .padding(Space.item)
        .selection(model.isSelected, fill: 0.09, radius: Size.sheetRadius)
        .contentShape(Rectangle())
        .accessibilityElement(children: .contain)
        .accessibilityLabel("\(model.name), \(model.status)")
        .accessibilityAddTraits(model.isSelected ? .isSelected : [])
    }

    @ViewBuilder private func button(_ action: BatchAction, isMain: Bool) -> some View {
        let title = switch action {
        case .start where model.state == .failed: "Thử lại"
        case .log where model.state == .failed: "Xem lỗi"
        case .apk: "Chọn lại APK"
        default: action.title
        }
        if action == .stop && !isMain {
            Button { run(action) } label: { Image(systemName: action.symbol) }
                .help("Dừng \(model.name)")
                .accessibilityLabel("Dừng \(model.name)")
        } else if isMain && action != .stop {
            Button(title) { run(action) }.buttonStyle(.borderedProminent)
        } else {
            Button(title) { run(action) }
        }
    }
}

/// A closed app: its icon in full colour and its name.
private struct ShelfIcon: View {
    let model: DeskModel
    let size: CGFloat
    let tap: () -> Void

    var body: some View {
        Button(action: tap) {
            VStack(spacing: Space.tight + 2) {
                AppIconView(symbol: model.symbol, app: model.appID, size: size)
                    .overlay(alignment: .bottomTrailing) {
                        if let push = model.push {
                            PushBadge(state: push)
                        } else if model.isCopying {
                            Image(systemName: "arrow.triangle.2.circlepath.circle.fill").font(.system(size: 14))
                                .foregroundStyle(.white, Color(nsColor: .systemGray))
                        } else if !model.status.isEmpty {
                            Image(systemName: "exclamationmark.circle.fill").font(.system(size: 14))
                                .foregroundStyle(.white, Color(nsColor: .systemOrange))
                        }
                    }
                // What a drop did takes the name's place for a moment, at the name's height, so nothing moves.
                Text(model.name).lineLimit(2).opacity(model.push == nil ? 1 : 0)
                    .overlay(alignment: .top) { if let push = model.push { Text(push.text).lineLimit(2) } }
                    .font(.detail).multilineTextAlignment(.center).truncationMode(.middle)
            }
            .padding(.vertical, Space.tight)
            .padding(.horizontal, Space.tight)
            .frame(maxWidth: .infinity)
            .selection(model.isSelected, fill: 0.12, radius: Size.cardRadius)
            .contentShape(Rectangle())
        }
        .buttonStyle(AsDrawn())
        .focusable(false)
        .help(model.push?.text ?? (model.status.isEmpty ? "Mở \(model.name)" : "\(model.name): \(model.status)"))
        .accessibilityLabel(model.status.isEmpty ? "Mở \(model.name)" : "\(model.name), \(model.status)")
        .accessibilityAddTraits(model.isSelected ? .isSelected : [])
    }
}

/// A button that looks like its label, pressed or not.
private struct AsDrawn: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View { configuration.label }
}

private struct PushBadge: View {
    let state: PushState

    var body: some View {
        switch state {
        case .sending: ProgressView().controlSize(.small)
        case .done: Image(systemName: "checkmark.circle.fill").font(.system(size: 14)).foregroundStyle(.white, Color(nsColor: .systemGreen))
        case .failed: Image(systemName: "xmark.circle.fill").font(.system(size: 14)).foregroundStyle(.white, Color(nsColor: .systemRed))
        }
    }
}

/// Over the foot of a screen.
private struct PushLine: View {
    let state: PushState

    var body: some View {
        HStack(spacing: Space.tight) {
            PushBadge(state: state)
            Text(state.text).font(.detail).lineLimit(3).multilineTextAlignment(.center)
        }
        .padding(Space.near)
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: Size.cardRadius))
        .help(state.text)
    }
}

private extension View {
    /// A tint alone is too faint to say where the arrow keys are.
    func selection(_ isSelected: Bool, fill: Double, radius: CGFloat) -> some View {
        let shape = RoundedRectangle(cornerRadius: radius)
        return background(Color.primary.opacity(isSelected ? fill : 0), in: shape)
            .overlay(shape.strokeBorder(Color.accentColor, lineWidth: 2).opacity(isSelected ? 1 : 0).allowsHitTesting(false))
    }
}

/// The desk's panel: the details of what is selected, and another copy of it on another device.
struct DeskPanel: View {
    let store: Store
    let interface: Interface

    var body: some View {
        let list = store.selected()
        VStack(spacing: 0) {
            DetailView(store: store, interface: interface)
            if list.count == 1, !list[0].broken, !list[0].apk.isEmpty {
                Divider()
                Button("Tạo bản máy khác…") { interface.create(picked: [list[0].apk]) }
                    .controlSize(.large)
                    .padding(Space.item)
            }
        }
    }
}

struct DeskToolbar: ToolbarContent {
    let store: Store
    let interface: Interface

    var body: some ToolbarContent {
        ToolbarItem {
            Button { interface.manage() } label: { Label("Quản lý", systemImage: "list.bullet.rectangle").labelStyle(.titleAndIcon) }
                .help("Bảng, category, bộ lọc và thao tác hàng loạt (⌘1, ⌘2)")
        }
        ToolbarItem {
            Button { interface.openForm() } label: { Label("Thêm app", systemImage: "plus").labelStyle(.titleAndIcon) }
                .help("Thêm app (⌘N)")
        }
        // Older SDKs, CI's among them, do not have the type, and a builder of it alone would be empty there.
        #if compiler(>=6.2)
        if #available(macOS 26, *) { ToolbarSpacer(.fixed) }
        #endif
        ToolbarItem {
            Button { interface.openPalette() } label: {
                Label("Tìm và mở app (⌘K)", systemImage: "magnifyingglass").labelStyle(.titleAndIcon)
                    .frame(minWidth: 200, alignment: .leading)
            }
            .help("Tìm app theo tên và mở (⌘K)")
        }
    }
}
