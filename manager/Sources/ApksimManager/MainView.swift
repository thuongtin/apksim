import ManagerCore
import SwiftUI

struct MainView: View {
    @Bindable var store: Store
    @Bindable var interface: Interface
    @Environment(\.undoManager) private var undo
    @State private var search = SearchPlace()
    /// The list's column, whose width the toolbar over it shares out.
    @State private var width: CGFloat = 0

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
        NavigationSplitView(columnVisibility: sidebar) {
            SidebarView(store: store, interface: interface).navigationSplitViewColumnWidth(min: 220, ideal: 230, max: 360)
        } detail: {
            VStack(spacing: 0) {
                if let problem = store.problem { ProblemBar(problem: problem, store: store, interface: interface) }
                list
            }
            .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
            .overlay(alignment: .bottomTrailing) { NoticeView(text: store.notice) }
            .overlay { SearchSuggestions(store: store, place: search) }
            .modifier(AppDrop(store: store) { interface.create($0) })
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
        .overlay { if interface.showsPalette { PaletteView(store: store, interface: interface) } }
        .sheet(isPresented: $interface.creating) { interface.dropped = nil } content: { BatchSheet(store: store, app: interface.dropped) }
        .sheet(item: $interface.assigning) { AssignSheet(store: store, key: $0.key) }
        .modifier(Questions(store: store, interface: interface))
        .onChange(of: interface.hasForm) { if interface.hasForm { interface.showsPalette = false } }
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

/// What was just done, for a moment, over the list: nothing moves for it.
struct NoticeView: View {
    let text: String

    var body: some View {
        if !text.isEmpty {
            Text(text)
                .font(.system(size: 14))
                .lineLimit(3)
                .help(text)
                .padding(.horizontal, 14)
                .padding(.vertical, 10)
                .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 12))
                .overlay(RoundedRectangle(cornerRadius: 12).strokeBorder(Color(nsColor: .separatorColor)))
                .shadow(color: .black.opacity(0.35), radius: 12, y: 4)
                .frame(maxWidth: 392, alignment: .trailing)
                .padding(20)
        }
    }
}
