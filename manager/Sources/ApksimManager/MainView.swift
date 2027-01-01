import AppKit
import ManagerCore
import SwiftUI

struct MainView: View {
    @Bindable var store: Store
    @Bindable var interface: Interface
    @Environment(\.undoManager) private var undo
    @State private var search = SearchPlace()
    /// The list's column, whose width the toolbar over it shares out.
    @State private var width: CGFloat = 0
    /// The window's content, which a sheet has to fit in.
    @State private var room: CGSize?

    private var sidebar: Binding<NavigationSplitViewVisibility> {
        Binding { interface.showsSidebar ? .all : .detailOnly } set: { interface.showsSidebar = $0 != .detailOnly }
    }

    private var title: String {
        if let filter = store.activeFilter { return filter.name }
        if case .category(let id?) = store.scope { return id }
        return store.scope == .category(nil) ? "Chưa xếp" : store.scope.title
    }

    private var subtitle: String {
        // The sidebar has the badge while it is there.
        "\(store.visible.count) instance" + (Options.demo && !interface.showsSidebar ? ", dữ liệu mẫu" : "")
    }

    var body: some View {
        Group {
            switch interface.mode {
            case .desk: desk
            case .manage: manager
            }
        }
        .onGeometryChange(for: CGSize.self) { $0.size } action: { room = $0 }
        .background(ScreenWidth { interface.screenWidth = $0 })
        .overlay { if interface.showsPalette { PaletteView(store: store, interface: interface) } }
        .sheet(isPresented: $interface.creating) {
            (interface.dropped, interface.picked) = ([], [])
            store.forgetPicks()
        } content: {
            var sheet = BatchSheet(store: store, dropped: interface.dropped, picked: interface.picked)
            if let room { sheet.room = CGSize(width: min(room.width, interface.screenWidth ?? room.width), height: room.height) }
            return sheet
        }
        .sheet(isPresented: $interface.showsLibrary) {
            if !interface.picked.isEmpty { interface.creating = true }
        } content: {
            LibrarySheet(store: store, interface: interface)
        }
        .sheet(item: $interface.assigning) { AssignSheet(store: store, assign: $0) }
        .sheet(item: $interface.changingDevice) { DeviceSheet(store: store, instance: $0) }
        .modifier(Questions(store: store, interface: interface))
        .onChange(of: interface.hasForm) { if interface.hasForm { interface.showsPalette = false } }
        .onChange(of: undo, initial: true) { store.undo = undo }
        // In either view: one that was dismissed and is opened again has its next failure shown.
        .onChange(of: store.library.instances.filter { interface.dismissed.marks[$0.id] != nil }) { _, marked in
            interface.dismissed.forget(marked)
        }
    }

    private var desk: some View {
        column { DeskView(store: store, interface: interface) }
            .navigationTitle("APKSim")
            .navigationSubtitle(Options.demo ? "Dữ liệu mẫu" : "")
            .toolbar { DeskToolbar(store: store, interface: interface) }
            .inspector(isPresented: $interface.showsDetail) {
                DeskPanel(store: store, interface: interface)
                    .inspectorColumnWidth(min: 320, ideal: 340, max: 620)
                    .toolbar { DetailToolbar(interface: interface) }
            }
    }

    private var manager: some View {
        NavigationSplitView(columnVisibility: sidebar) {
            SidebarView(store: store, interface: interface).navigationSplitViewColumnWidth(min: 220, ideal: 230, max: 360)
        } detail: {
            column { list }
                .overlay { SearchSuggestions(store: store, place: search) }
                .navigationTitle(title)
                .navigationSubtitle(subtitle)
                .toolbar { MainToolbar(store: store, interface: interface, place: search, width: width) }
                // What its toolbar needs, whatever the columns beside it are dragged to.
                .navigationSplitViewColumnWidth(min: 530, ideal: 800)
        }
        .inspector(isPresented: $interface.showsDetail) {
            DetailView(store: store, interface: interface)
                .inspectorColumnWidth(min: 320, ideal: 340, max: 620)
                .toolbar { DetailToolbar(interface: interface) }
        }
    }

    /// The window's main column: what is wrong with apksim over it, what just happened in its corner, and APKs dropped on it.
    private func column(@ViewBuilder _ content: () -> some View) -> some View {
        VStack(spacing: 0) {
            if let problem = store.problem { ProblemBar(problem: problem, store: store, interface: interface) }
            content()
        }
        .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
        .overlay(alignment: .bottomTrailing) { NoticeStack(store: store, interface: interface, width: width) }
        .modifier(AppDrop(take: interface.create))
    }

    @ViewBuilder private var list: some View {
        ZStack {
            switch interface.viewMode {
            case .table:
                InstanceTable(store: store, interface: interface, rows: store.visible, apps: store.catalog.apps,
                              shortNames: store.shortNames, selection: store.selection, sort: store.sort)
            case .grid:
                InstanceGrid(store: store, interface: interface, rows: store.visible, apps: store.catalog.apps,
                             shortNames: store.shortNames, selection: store.selection)
            }
            if store.visible.isEmpty {
                VStack(spacing: Space.item) {
                    if !store.isReady {
                        Text(store.problem == nil ? "Đang đọc danh sách instance" : "Chưa đọc được danh sách instance")
                            .font(.pageMessage)
                    } else if store.library.instances.isEmpty {
                        Text("Chưa có instance nào").font(.pageMessage)
                        Button("Tạo instance") { interface.creating = true }
                    } else {
                        Text("Không có instance nào khớp").font(.pageMessage)
                        Button("Xóa bộ lọc") { store.clearFilters() }.disabled(store.effectiveQuery.isEmpty)
                    }
                }
                .padding(Space.margin)
                .background(Color(nsColor: .windowBackgroundColor), in: RoundedRectangle(cornerRadius: Size.cardRadius))
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}

/// apksim is not there or stopped talking: what is shown may be old, and says so.
struct ProblemBar: View {
    let problem: String
    let store: Store
    let interface: Interface

    var body: some View {
        HStack(spacing: Space.near) {
            Image(systemName: "exclamationmark.triangle.fill").inIconSquare().foregroundStyle(Color(nsColor: .systemYellow))
            Text(problem).lineLimit(2).textSelection(.enabled).help(problem)
            Spacer()
            if store.backend == nil { Button("Chọn lệnh apksim") { interface.chooseLauncher(store) } }
        }
        .font(.main)
        .padding(.horizontal, Space.margin)
        .padding(.vertical, Space.near)
        .background(Color(nsColor: .systemYellow).opacity(0.14))
    }
}

/// Tells how wide the screen is that the window is on, now and when it goes to another one.
private struct ScreenWidth: NSViewRepresentable {
    let tell: (CGFloat) -> Void

    func makeNSView(context: Context) -> Reader { Reader(tell) }
    func updateNSView(_ view: Reader, context: Context) {}

    final class Reader: NSView {
        private let tell: (CGFloat) -> Void

        init(_ tell: @escaping (CGFloat) -> Void) {
            self.tell = tell
            super.init(frame: .zero)
        }

        required init?(coder: NSCoder) { nil }

        override func viewWillMove(toWindow window: NSWindow?) {
            let center = NotificationCenter.default
            center.removeObserver(self)
            guard let window else { return }
            for name in [NSWindow.didChangeScreenNotification, NSWindow.didChangeScreenProfileNotification] {
                center.addObserver(self, selector: #selector(read), name: name, object: window)
            }
            center.addObserver(self, selector: #selector(read), name: NSApplication.didChangeScreenParametersNotification, object: nil)
        }

        override func viewDidMoveToWindow() { read() }

        @objc private func read() {
            guard let width = window?.screen?.visibleFrame.width else { return }
            // Not while SwiftUI is laying this view out.
            DispatchQueue.main.async { [tell] in tell(width) }
        }
    }
}
