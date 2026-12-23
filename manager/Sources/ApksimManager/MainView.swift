import ManagerCore
import SwiftUI

struct MainView: View {
    @Bindable var store: Store
    @Bindable var interface: Interface
    @Environment(\.undoManager) private var undo
    /// The list's column has no room for a notice beside the actions, so the bar below the list says it.
    @State private var isNarrow = false

    private var sidebar: Binding<NavigationSplitViewVisibility> {
        Binding { interface.showsSidebar ? .all : .detailOnly } set: { interface.showsSidebar = $0 != .detailOnly }
    }

    private var title: String {
        if let filter = store.activeFilter { return filter.name }
        if case .category(let id?) = store.scope { return id }
        return store.scope == .category(nil) ? "Chưa xếp" : store.scope.title
    }

    var body: some View {
        NavigationSplitView(columnVisibility: sidebar) {
            SidebarView(store: store, interface: interface).navigationSplitViewColumnWidth(min: 210, ideal: 250, max: 360)
        } detail: {
            VStack(spacing: 0) {
                if let problem = store.problem { ProblemBar(problem: problem, store: store, interface: interface) }
                SearchBar(store: store, interface: interface).zIndex(1)
                ActionBar(store: store, interface: interface, notice: isNarrow ? "" : store.notice)
                Divider()
                list
                Divider()
                StatusBar(store: store, notice: isNarrow ? store.notice : "")
            }
            .onGeometryChange(for: Bool.self) { $0.size.width < 760 } action: { isNarrow = $0 }
            .modifier(AppDrop(store: store) { interface.create($0) })
            .navigationTitle(title)
            .navigationSubtitle("\(store.visible.count) instance")
            .inspector(isPresented: $interface.showsDetail) {
                DetailView(store: store, interface: interface).inspectorColumnWidth(min: 380, ideal: 440, max: 620)
            }
        }
        .toolbar {
            if Options.demo { ToolbarItem(placement: .principal) { SampleBadge() } }
            ToolbarItemGroup(placement: .primaryAction) {
                Picker("Kiểu xem", selection: $interface.viewMode) {
                    Image(systemName: "list.bullet").help("Bảng").accessibilityLabel("Bảng").tag(Interface.ViewMode.table)
                    Image(systemName: "square.grid.2x2").help("Lưới").accessibilityLabel("Lưới").tag(Interface.ViewMode.grid)
                }
                .pickerStyle(.segmented)
                Button { interface.creating = true } label: { Label("Tạo instance", systemImage: "plus") }
                    .help("Tạo instance (Cmd+N)")
                Button { interface.showsDetail.toggle() } label: { Label("Chi tiết", systemImage: "sidebar.trailing") }
                    .help("Ẩn hoặc hiện chi tiết")
            }
        }
        .sheet(isPresented: $interface.creating) { interface.dropped = nil } content: { BatchSheet(store: store, app: interface.dropped) }
        .sheet(item: $interface.assigning) { AssignSheet(store: store, key: $0.key) }
        .modifier(Questions(store: store, interface: interface))
        .onChange(of: undo, initial: true) { store.undo = undo }
    }

    @ViewBuilder private var list: some View {
        ZStack {
            switch interface.viewMode {
            case .table:
                InstanceTable(store: store, interface: interface, rows: store.visible, apps: store.catalog.apps,
                              selection: store.selection, sort: store.sort)
            case .grid:
                InstanceGrid(store: store, interface: interface, rows: store.visible, apps: store.catalog.apps,
                             selection: store.selection)
            }
            if store.visible.isEmpty {
                VStack(spacing: 10) {
                    if !store.isReady {
                        Text(store.problem == nil ? "Đang đọc danh sách instance" : "Chưa đọc được danh sách instance")
                            .font(.system(size: 17, weight: .medium))
                    } else if store.library.instances.isEmpty {
                        Text("Chưa có instance nào").font(.system(size: 17, weight: .medium))
                        Button("Tạo instance") { interface.creating = true }
                    } else {
                        Text("Không có instance nào khớp").font(.system(size: 17, weight: .medium))
                        Button("Xóa bộ lọc") { store.clearFilters() }.disabled(store.effectiveQuery.isEmpty)
                    }
                }
                .padding(24)
                .background(Color(nsColor: .windowBackgroundColor), in: RoundedRectangle(cornerRadius: 12))
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}

/// Takes an APK, a set of splits or a folder of APKs dropped from Finder.
struct AppDrop: ViewModifier {
    let store: Store
    /// Given the app's id.
    let take: (String) -> Void
    @State private var targeted = false

    func body(content: Content) -> some View {
        content
            .overlay { if targeted { Rectangle().strokeBorder(Color.accentColor, lineWidth: 3).allowsHitTesting(false) } }
            .dropDestination(for: URL.self) { files, _ in
                guard let path = AppFile.dropped(files) else {
                    store.say("Chỉ nhận một APK, XAPK, APKS, APKM hoặc thư mục")
                    return false
                }
                take(store.addAPK(path))
                return true
            } isTargeted: { targeted = $0 }
    }
}

struct SampleBadge: View {
    var body: some View {
        Label("Dữ liệu mẫu", systemImage: "testtube.2")
            .labelStyle(.titleAndIcon)
            .font(.system(size: 13, weight: .medium))
            .padding(.horizontal, 12)
            .help("Mọi app và instance ở đây là dữ liệu bịa. Không có tiến trình apksim nào được mở.")
    }
}

/// apksim is not there or stopped talking: what is shown may be old, and says so.
struct ProblemBar: View {
    let problem: String
    let store: Store
    let interface: Interface

    var body: some View {
        HStack(spacing: 10) {
            Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(Color(nsColor: .systemYellow))
            Text(problem).lineLimit(2).textSelection(.enabled).help(problem)
            Spacer()
            if store.backend == nil { Button("Chọn lệnh apksim") { interface.chooseLauncher(store) } }
        }
        .font(.system(size: 14))
        .padding(.horizontal, 16)
        .padding(.vertical, 8)
        .background(Color(nsColor: .systemYellow).opacity(0.14))
    }
}

/// What is asked before it is done: deleting, replacing a backup, and ending what does not stop by itself. And what did not
/// work after it: a notice is gone after five seconds and has room for one line.
struct Questions: ViewModifier {
    let store: Store
    let interface: Interface

    func body(content: Content) -> some View {
        content
            .alert(interface.deleting?.title ?? "",
                   isPresented: Binding { interface.deleting != nil } set: { if !$0 { interface.deleting = nil } },
                   presenting: interface.deleting) { question in
                Button("Xóa", role: .destructive) { confirm(question, question.toDelete, "Không xóa được", store.delete) }
                Button("Hủy", role: .cancel) {}
            } message: { question in
                let saved = question.backups.count
                Text((question.going.count > 1 ? question.names + "\n\n" : "") + "Danh tính và toàn bộ dữ liệu app trong instance bị xóa hẳn, không hoàn tác được."
                    + (saved == 0 ? "" : question.going.count == 1 ? " Bản sao lưu của nó cũng bị xóa." : " Bản sao lưu của \(saved) máy ảo Android trong số đó cũng bị xóa.")
                    + (question.left > 0 ? " \(question.left) instance đang mở hoặc không đọc được sẽ giữ nguyên." : ""))
            }
            .alert(interface.backingUp?.title ?? "",
                   isPresented: Binding { interface.backingUp != nil } set: { if !$0 { interface.backingUp = nil } },
                   presenting: interface.backingUp) { question in
                Button("Sao lưu", role: .destructive) { confirm(question, question.toBackUp, "Không sao lưu được", store.backUp) }
                Button("Hủy", role: .cancel) {}
            } message: { question in
                Text(Format.replaced(question))
            }
            .alert(interface.restoring?.title ?? "",
                   isPresented: Binding { interface.restoring != nil } set: { if !$0 { interface.restoring = nil } },
                   presenting: interface.restoring) { question in
                Button("Khôi phục", role: .destructive) {
                    confirm(question, question.toRestore, "Không khôi phục được") { $0.forEach(store.restore) }
                }
                Button("Hủy", role: .cancel) {}
            } message: { question in
                Text("Mọi thứ trong máy ảo này sau lần sao lưu \(Format.ago(question.going.first?.backup)) sẽ mất, không hoàn tác được.")
            }
            .alert(interface.forcing?.title ?? "",
                   isPresented: Binding { interface.forcing != nil } set: { if !$0 { interface.forcing = nil } },
                   presenting: interface.forcing) { question in
                Button("Buộc dừng", role: .destructive) {
                    let ids = question.toForce(store.stuck)
                    store.say(question.notForced(ids, in: store.library.instances))
                    store.answered(question)
                    store.stop(ids, force: true)
                }
                Button("Để chạy tiếp", role: .cancel) { store.answered(question) }
            } message: { question in
                Text(question.why + "\n\nBuộc dừng có thể mất dữ liệu app chưa kịp ghi.")
            }
            .alert(interface.telling?.title ?? "",
                   isPresented: Binding { interface.telling != nil } set: { if !$0 { interface.telling = nil } },
                   presenting: interface.telling) { _ in
                Button("Đóng") {}.keyboardShortcut(.defaultAction)
            } message: { failure in
                Text(failure.why)
            }
            // One that gets stuck, or fails, while a box is open is asked or told about after it. The pause lets that box go
            // away and its button do its work first, and keeps a second click from answering the next one.
            .task(id: interface.isAsking ? [] : store.stuck.keys.sorted() + store.failures.map(\.title)) {
                try? await Task.sleep(for: .milliseconds(500))
                guard !Task.isCancelled, !interface.isAsking else { return }
                let question = Question.force(store.stuck, in: store.library.instances)
                if question.going.isEmpty { interface.telling = store.nextFailure() } else { interface.forcing = question }
            }
    }

    private func confirm(_ question: Question, _ left: ([Instance]) -> Set<String>, _ failed: String, _ run: (Set<String>) -> Void) {
        let now = store.library.instances
        question.confirm(left(now), in: now, failed, run, tell: store.tell)
    }
}

/// The token search and the filter menus: two ways to edit the same query.
/// This bar and the two below it set how narrow the list's column gets. The window's smallest width leaves it 500 points
/// beside the sidebar and the details, and a bar that needs more pushes both out of the window. `ActionBar` needs all 500.
struct SearchBar: View {
    @Bindable var store: Store
    @Bindable var interface: Interface
    @State private var name = ""

    private var suggestions: [Suggestion] {
        Completion.suggest(store.typed, query: store.query, catalog: store.catalog, counts: store.facets.counts)
    }

    private var chips: [TokenField.Chip] {
        store.query.tokens.enumerated().map { n, token in
            .init(id: "\(n) \(token.raw)", prefix: (token.negated ? "-" : "") + token.key.rawValue + ":",
                  title: token.values.joined(separator: ", "))
        }
    }

    var body: some View {
        let suggestions = suggestions
        // After `tag:` every line is a tag, so none of them says so.
        let keyed = store.typed.split(separator: " ").last?.contains(":") ?? false
        HStack(spacing: 10) {
            TokenField(
                label: "Tìm instance", placeholder: "Tìm theo tên, hoặc gõ app: device: proxy: tag:",
                symbol: "magnifyingglass", chips: chips, text: $store.typed,
                rows: suggestions.map { .init(id: $0.id, title: $0.title, detail: keyed ? "" : $0.detail, symbol: $0.symbol, count: $0.count) },
                // "chat" and Return is a plain search; "app:ch" and Return means the first app.
                preselects: keyed && !store.typed.hasSuffix(" "),
                singleLine: true, focus: store.focusSearch,
                accept: { id in
                    guard let chosen = suggestions.first(where: { $0.id == id }) else { return }
                    let next = Completion.accept(chosen, typed: store.typed, query: store.query)
                    store.query = next.query
                    store.typed = next.typed
                },
                remove: { id in
                    if let n = chips.firstIndex(where: { $0.id == id }) { store.query.tokens.remove(at: n) }
                },
                submit: store.commitTyped)
                .frame(minWidth: 220, maxWidth: 900)
            ViewThatFits(in: .horizontal) {
                // Apart only where the search keeps the 300 it has in the narrowest window: at 220 it cuts off its only chip.
                WithRoom(beside: 80) {
                    HStack(spacing: 2) {
                        ForEach(Key.allCases, id: \.self) { FilterMenu(store: store, key: $0) }
                    }
                    .fixedSize()
                }
                AllFilters(store: store)
            }
            .layoutPriority(1)
            IconButton(title: "Lưu bộ lọc", symbol: "bookmark") { interface.namingFilter = true }
                .disabled(!store.canSaveFilter)
                .alert("Lưu bộ lọc", isPresented: $interface.namingFilter) {
                    TextField("Tên", text: $name)
                    Button("Lưu", action: save).keyboardShortcut(.defaultAction).disabled(name.isEmpty)
                    Button("Hủy", role: .cancel) {}
                }
                .onChange(of: interface.namingFilter) { name = "" }
            IconButton(title: "Xóa bộ lọc", symbol: "xmark.circle") { store.clearFilters() }
                .disabled(store.effectiveQuery.isEmpty)
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 9)
    }

    private func save() {
        guard !name.isEmpty else { return }
        store.saveFilter(named: name)
    }
}

/// One view at its own size, for which `ViewThatFits` has to find this much more.
struct WithRoom: Layout {
    let beside: CGFloat

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let size = subviews[0].sizeThatFits(.unspecified)
        return CGSize(width: size.width + (proposal.width == nil ? beside : 0), height: size.height)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        subviews[0].place(at: bounds.origin, proposal: .unspecified)
    }
}

struct FilterMenu: View {
    let store: Store
    let key: Key

    var body: some View {
        let active = store.query.tokens.contains { $0.key == key }
        Menu {
            FilterChoices(store: store, key: key)
        } label: {
            Text(key.title).foregroundStyle(active ? Color.accentColor : .primary)
        }
        .menuStyle(.borderlessButton)
        .font(.system(size: 14))
        .fixedSize()
        .padding(.horizontal, 6)
        .accessibilityLabel("Lọc \(key.title)")
    }
}

/// The filter menus in one, where there is no room for them side by side.
struct AllFilters: View {
    let store: Store

    var body: some View {
        Menu {
            ForEach(Key.allCases, id: \.self) { key in
                Menu(key.title) { FilterChoices(store: store, key: key) }
            }
        } label: {
            Text("Bộ lọc").foregroundStyle(store.query.tokens.isEmpty ? .primary : Color.accentColor)
        }
        .menuStyle(.borderlessButton)
        .font(.system(size: 14))
        .fixedSize()
        .padding(.horizontal, 6)
        .accessibilityLabel("Bộ lọc")
    }
}

struct FilterChoices: View {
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

/// Always there, so nothing moves when a selection starts; only the buttons turn on and off.
struct ActionBar: View {
    let store: Store
    let interface: Interface
    let notice: String

    var body: some View {
        let list = store.selected()
        ViewThatFits(in: .horizontal) {
            actions(list, spacing: 6)
            actions(list, spacing: 1)
        }
        .font(.system(size: 14))
        .frame(height: 34)
        .padding(.horizontal, 16)
        .padding(.bottom, 6)
    }

    private func actions(_ list: [Instance], spacing: CGFloat) -> some View {
        HStack(spacing: spacing) {
            Text(list.isEmpty ? "Chưa chọn" : "\(list.count) đã chọn")
                .monospacedDigit()
                .foregroundStyle(list.isEmpty ? .secondary : .primary)
                .frame(width: 96, alignment: .leading)
            ForEach(BatchAction.allCases) { action in
                if action.startsGroup { Divider().frame(height: 18).padding(.horizontal, 4) }
                IconButton(title: action.title, symbol: action.symbol) { action.run(store.selection, store, interface) }
                    .disabled(!action.applies(to: list))
            }
            // It takes what is left and asks for nothing: a notice that comes and goes must not move the buttons.
            Text(notice).foregroundStyle(.secondary).lineLimit(1).help(notice)
                .padding(.leading, 14)
                .frame(minWidth: 0, idealWidth: 0, maxWidth: .infinity, alignment: .leading)
        }
    }
}

struct StatusBar: View {
    let store: Store
    /// Said here for a moment in place of the counts.
    let notice: String

    var body: some View {
        let failed = store.scopeCounts[.failed] ?? 0
        HStack(spacing: 12) {
            if notice.isEmpty {
                ViewThatFits(in: .horizontal) {
                    counts(short: false)
                    counts(short: true)
                }
            } else {
                Text(notice).help(notice)
            }
            Spacer(minLength: 0)
            Button { store.scope = .failed } label: { Text("\(failed) cần xử lý") }
                .buttonStyle(.plain)
                .foregroundStyle(failed == 0 ? Color.secondary : Color(nsColor: .systemRed))
                .opacity(failed == 0 ? 0 : 1)
                .fixedSize()
        }
        .font(.system(size: 13))
        .monospacedDigit()
        .lineLimit(1)
        .foregroundStyle(.secondary)
        .padding(.horizontal, 16)
        .frame(height: 30)
    }

    private func counts(short: Bool) -> some View {
        let live = store.library.instances.filter { $0.controlPort != nil || $0.isEmulator && $0.pid != nil }
        return HStack(spacing: short ? 12 : 22) {
            Text("\(live.count)/\(store.queue.limits.running) tiến trình").help("Đủ giới hạn thì instance mới đứng chờ")
            Text("\(store.queue.waiting.count) \(short ? "chờ" : "đang chờ")")
            if store.isShortOfMemory {
                Text(short ? "Chờ RAM" : "Chờ RAM trống")
                    .help("Hàng đợi giữ lại \(Format.megabytes(Double(store.queue.limits.reserveMB))) cho phần còn lại của máy")
            }
            Text("RAM \(Format.megabytes(Double(live.reduce(0) { $0 + $1.memoryMB })))")
        }
    }
}
