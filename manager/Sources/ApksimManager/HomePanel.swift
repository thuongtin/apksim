import ManagerCore
import SwiftUI

/// With nothing selected: what broke, what is open, and how much of this Mac it all takes.
struct HomePanel: View {
    let store: Store
    let interface: Interface
    private static let mostBroken = 5, mostOpen = 8

    var body: some View {
        let context = ScopeContext(store.library.instances)
        let broken = store.library.instances.filter { Scope.failed.contains($0, context) }
        let open = store.library.instances.filter { Scope.running.contains($0, context) }
        PanelScroll {
            Text("Tổng quan").font(.panelTitle)
        } content: {
            VStack(alignment: .leading, spacing: Space.group) {
                if !broken.isEmpty {
                    Fold("Cần xử lý", .attention, interface) {
                        VStack(spacing: Space.near) {
                            ForEach(broken.prefix(Self.mostBroken)) { BrokenCard(store: store, interface: interface, instance: $0) }
                            rest(of: broken.count, Self.mostBroken, .failed)
                        }
                    }
                }
                Fold("Đang mở", .open, interface) {
                    VStack(spacing: 0) {
                        ForEach(open.prefix(Self.mostOpen)) { OpenLine(store: store, interface: interface, instance: $0) }
                        rest(of: open.count, Self.mostOpen, .running)
                        if open.isEmpty {
                            Text("Không có instance nào đang mở").foregroundStyle(.secondary).frame(maxWidth: .infinity, minHeight: Size.fact, alignment: .leading)
                        }
                    }
                }
                Fold("Máy Mac", .machine, interface) { machine }
            }
        }
    }

    @ViewBuilder private func rest(of count: Int, _ most: Int, _ scope: Scope) -> some View {
        if count > most {
            Button("Xem tất cả \(count) instance") { interface.show(scope, store) }
                .buttonStyle(.borderless)
                .frame(maxWidth: .infinity, minHeight: Size.fact, alignment: .leading)
        }
    }

    private var machine: some View {
        let live = store.library.instances.filter { $0.controlPort != nil || $0.isEmulator && $0.pid != nil }
        return VStack(spacing: 0) {
            Fact("Tiến trình", "\(live.count) / \(store.queue.limits.running)").help("Đủ giới hạn thì instance mới đứng chờ")
            Fact("Đang chờ", "\(store.queue.waiting.count)")
            if store.isShortOfMemory {
                Fact("Hàng đợi", "Chờ RAM trống")
                    .help("Hàng đợi giữ lại \(Format.megabytes(Double(store.queue.limits.reserveMB))) cho phần còn lại của máy")
            }
            Fact("RAM đang dùng", Format.megabytes(Double(live.reduce(0) { $0 + $1.memoryMB })))
        }
        .monospacedDigit()
    }
}

/// A name and what it is now, at both ends of a line.
private struct Fact: View {
    let title: String, value: String

    init(_ title: String, _ value: String) { (self.title, self.value) = (title, value) }

    var body: some View {
        HStack {
            Text(title).foregroundStyle(.secondary)
            Spacer()
            Text(value)
        }
        .frame(height: Size.fact)
        .accessibilityElement(children: .combine)
    }
}

private struct BrokenCard: View {
    let store: Store
    let interface: Interface
    let instance: Instance

    var body: some View {
        VStack(alignment: .leading, spacing: Space.item) {
            Button { interface.reveal(instance.id, store) } label: {
                VStack(alignment: .leading, spacing: Space.tight) {
                    HStack {
                        Text(store.shownName(instance)).fontWeight(.medium).truncationMode(.middle)
                        Spacer(minLength: Space.near)
                        Text(store.deviceName(instance.deviceID)).font(.detail).foregroundStyle(.secondary)
                    }
                    StateLine(state: .failed, text: instance.fault?.title ?? store.stateDetail(instance))
                }
                .lineLimit(1)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .help("Chọn \(store.shownName(instance))")
            HStack(spacing: Space.near) {
                ForEach(BatchAction.first(for: instance)) {
                    ActionButton(action: $0, list: [instance], isMain: false, store: store, interface: interface)
                }
            }
        }
        .padding(Space.item)
        .background(Color.primary.opacity(0.05), in: RoundedRectangle(cornerRadius: Size.cardRadius))
    }
}

private struct OpenLine: View {
    let store: Store
    let interface: Interface
    let instance: Instance

    var body: some View {
        HStack(spacing: Space.item) {
            Button { interface.reveal(instance.id, store) } label: {
                HStack(spacing: Space.near) {
                    RowSymbol(name: store.catalog.apps[instance.appID]?.symbol ?? "app")
                    VStack(alignment: .leading, spacing: 1) {
                        Text(store.shownName(instance)).truncationMode(.middle)
                        Text(store.stateDetail(instance)).font(.note).foregroundStyle(.secondary)
                    }
                    .lineLimit(1)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .help("Chọn \(store.shownName(instance))")
            icon(.window)
            icon(.stop)
        }
        .frame(height: Size.tallRow)
    }

    private func icon(_ action: BatchAction) -> some View {
        IconButton(title: "\(action.title) \(store.shownName(instance))", symbol: action.symbol) { action.run([instance.id], store, interface) }
            .disabled(!action.applies(to: [instance]))
    }
}
