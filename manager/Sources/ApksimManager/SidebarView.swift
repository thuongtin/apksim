import ManagerCore
import SwiftUI

struct SidebarView: View {
    @Bindable var store: Store
    @Bindable var interface: Interface

    enum Item: Hashable {
        case scope(Scope)
        case saved(String)
    }

    private var selected: Binding<Item?> {
        Binding {
            store.activeFilter.map { .saved($0.id) } ?? .scope(store.scope)
        } set: { item in
            switch item {
            case .scope(let scope):
                if store.activeFilter != nil { store.clearFilters() }
                store.scope = scope
            case .saved(let id): store.savedFilters.first { $0.id == id }.map(store.apply)
            case nil: break
            }
        }
    }

    var body: some View {
        List(selection: selected) {
            Section {
                ForEach(Scope.smartLists, id: \.self) { scope in
                    row(scope.title, scope.symbol, store.scopeCounts[scope]).tag(Item.scope(scope))
                }
            }
            Section("Bộ lọc đã lưu", isExpanded: interface.isOpen(.saved)) {
                ForEach(store.savedFilters) { filter in
                    row(filter.name, "line.3.horizontal.decrease.circle", store.savedCounts[filter.id])
                        .tag(Item.saved(filter.id))
                        .help(filter.query.raw)
                        .contextMenu {
                            Button("Xóa bộ lọc") { store.savedFilters.removeAll { $0.id == filter.id } }
                        }
                }
            }
            Section(isExpanded: interface.isOpen(.categories)) {
                ForEach(store.library.categories) { category in
                    CategoryRow(store: store, interface: interface, category: category)
                        .tag(Item.scope(.category(category.id)))
                }
                .onMove(perform: store.moveCategories)
                CategoryDrop(store: store, id: nil) {
                    row("Chưa xếp", Scope.category(nil).symbol, store.scopeCounts[.category(nil)])
                }
                .tag(Item.scope(.category(nil)))
            } header: {
                HStack {
                    Text("Category")
                    Spacer()
                    Button("Category mới", systemImage: "plus") { interface.newCategory(store) }
                        .labelStyle(.iconOnly)
                        .buttonStyle(.borderless)
                        .font(.system(size: 13, weight: .medium))
                        .help("Tạo category (Shift+Cmd+N)")
                }
            }
        }
        .listStyle(.sidebar)
        .font(.system(size: 14))
        .safeAreaInset(edge: .bottom) { if Options.demo { SampleBadge() } }
    }

    private func row(_ title: String, _ symbol: String, _ count: Int?) -> some View { SidebarRow(title: title, symbol: symbol, count: count) }
}

private struct SampleBadge: View {
    var body: some View {
        Label("Dữ liệu mẫu", systemImage: "testtube.2")
            .font(.system(size: 13, weight: .medium))
            .foregroundStyle(.secondary)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 18)
            .padding(.vertical, 12)
            .help("Mọi app và instance ở đây là dữ liệu bịa. Không có tiến trình apksim nào được mở.")
    }
}

struct SidebarRow: View {
    var title: String
    var symbol: String
    var count: Int?

    var body: some View {
        HStack(spacing: 8) {
            Image(systemName: symbol).frame(width: 20).foregroundStyle(.secondary)
            Text(title).lineLimit(1)
            Spacer(minLength: 6)
            if let count { Text("\(count)").monospacedDigit().foregroundStyle(.secondary).font(.system(size: 13)) }
        }
        .frame(height: 24)
        .accessibilityElement(children: .combine)
    }
}

/// Takes instances dragged from the table or the grid.
struct CategoryDrop<Content: View>: View {
    let store: Store
    let id: String?
    @ViewBuilder var content: Content
    @State private var targeted = false

    var body: some View {
        content
            .background(targeted ? Color.accentColor.opacity(0.4) : .clear, in: RoundedRectangle(cornerRadius: 6))
            .dropDestination(for: String.self) { items, _ in
                let ids = DragItem.ids(items)
                if !ids.isEmpty { store.setCategory(ids, id) }
                return !ids.isEmpty
            } isTargeted: { targeted = $0 }
    }
}

struct CategoryRow: View {
    let store: Store
    @Bindable var interface: Interface
    let category: ManagerCore.Category
    @State private var name = ""
    @FocusState private var focused: Bool

    var body: some View {
        CategoryDrop(store: store, id: category.id) {
            if interface.renamingCategory == category.id {
                HStack(spacing: 8) {
                    Image(systemName: "folder").frame(width: 20).foregroundStyle(.secondary)
                    TextField("Tên category", text: $name)
                        .focused($focused)
                        .onSubmit(finish)
                        .onExitCommand { interface.renamingCategory = nil }
                        .onAppear {
                            name = category.name
                            focused = true
                        }
                        .onChange(of: focused) { if !focused { finish() } }
                }
                .frame(height: 24)
            } else {
                SidebarRow(title: category.name, symbol: "folder", count: store.scopeCounts[.category(category.id)])
            }
        }
        .contextMenu {
            Button("Đổi tên") { interface.renamingCategory = category.id }
            Button("Xóa category") { store.deleteCategory(category.id) }
        }
    }

    private func finish() {
        guard interface.renamingCategory == category.id else { return }
        store.renameCategory(category.id, name.trimmingCharacters(in: .whitespaces))
        interface.renamingCategory = nil
    }
}
