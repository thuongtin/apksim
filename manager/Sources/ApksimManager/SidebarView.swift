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
            // An empty group would be a heading with nothing under it.
            if !store.savedFilters.isEmpty { savedFilters }
            categories
        }
        .listStyle(.sidebar)
        .font(.main)
        .contentMargins(.top, Space.near, for: .scrollContent)
        .safeAreaInset(edge: .bottom, spacing: 0) {
            VStack(spacing: 0) {
                Divider()
                Button(action: interface.openLibrary) {
                    SidebarRow(title: AppCommand.apks.title, symbol: AppCommand.apks.symbol, count: store.kept.isEmpty ? nil : store.kept.count)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .padding(.horizontal, Space.card)  // where the list has its rows
                .padding(.vertical, Space.near)
                .help("Các APK apksim đang giữ (\(AppCommand.apks.keys))")
                if Options.demo { SampleBadge() }
            }
        }
    }

    private var savedFilters: some View {
        Section {
            if interface.isOpen(.saved).wrappedValue {
                ForEach(store.savedFilters) { filter in
                    row(filter.name, "line.3.horizontal.decrease.circle", store.savedCounts[filter.id])
                        .tag(Item.saved(filter.id))
                        .help(filter.query.raw)
                        .contextMenu {
                            Button("Xóa bộ lọc") { store.savedFilters.removeAll { $0.id == filter.id } }
                        }
                }
            }
        } header: {
            SidebarHeading(title: "Bộ lọc đã lưu", isOpen: interface.isOpen(.saved)) {}
        }
    }

    private var categories: some View {
        Section {
            if interface.isOpen(.categories).wrappedValue {
                ForEach(store.library.categories) { category in
                    CategoryRow(store: store, interface: interface, category: category)
                        .tag(Item.scope(.category(category.id)))
                }
                .onMove(perform: store.moveCategories)
                CategoryDrop(store: store, id: nil) {
                    row("Chưa xếp", Scope.category(nil).symbol, store.scopeCounts[.category(nil)])
                }
                .tag(Item.scope(.category(nil)))
            }
        } header: {
            SidebarHeading(title: "Category", isOpen: interface.isOpen(.categories)) {
                IconButton(title: "Tạo category (⇧⌘N)", symbol: "plus") { interface.newCategory(store) }
            }
        }
    }

    private func row(_ title: String, _ symbol: String, _ count: Int?) -> some View { SidebarRow(title: title, symbol: symbol, count: count) }
}

/// A group's heading, over its rows' icons at one end and their counts at the other. The fold is beside the words, so that
/// what else the heading has is in the counts' column.
private struct SidebarHeading<Trailing: View>: View {
    let title: String
    @Binding var isOpen: Bool
    @ViewBuilder let trailing: Trailing

    var body: some View {
        HStack(spacing: Space.near) {
            Button { isOpen.toggle() } label: {
                HStack(spacing: Space.tight) {
                    Text(title).font(.groupTitle)
                    Image(systemName: "chevron.right").inIconSquare(10, weight: .semibold).rotationEffect(.degrees(isOpen ? 90 : 0))
                    Spacer(minLength: 0)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityAddTraits(.isHeader)
            .accessibilityValue(isOpen ? "Đang mở rộng" : "Đang thu gọn")
            trailing
        }
        .foregroundStyle(.secondary)
        .frame(height: Size.heading)
        // The system sets a heading wider than the rows: its title starts with their icons, its button ends with their counts.
        .padding(.leading, 4)
        .padding(.trailing, 11)
    }
}

private struct SampleBadge: View {
    var body: some View {
        SidebarRow(title: "Dữ liệu mẫu", symbol: "testtube.2")
            .foregroundStyle(.secondary)
            .padding(.horizontal, Space.card)
            .padding(.bottom, Space.near)
            .help("Mọi app và instance ở đây là dữ liệu bịa. Không có tiến trình apksim nào được mở.")
    }
}

struct SidebarRow: View {
    var title: String
    var symbol: String
    var count: Int?

    var body: some View {
        HStack(spacing: Space.near) {
            Image(systemName: symbol).inIconSquare().foregroundStyle(.secondary)
            Text(title).lineLimit(1)
            Spacer(minLength: Space.near)
            if let count { Text("\(count)").monospacedDigit().foregroundStyle(.secondary).font(.detail) }
        }
        .frame(height: Size.sidebarRow)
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
            .background(targeted ? Color.accentColor.opacity(0.4) : .clear, in: RoundedRectangle(cornerRadius: Size.controlRadius))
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
                HStack(spacing: Space.near) {
                    Image(systemName: "folder").inIconSquare().foregroundStyle(.secondary)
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
                .frame(height: Size.sidebarRow)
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
