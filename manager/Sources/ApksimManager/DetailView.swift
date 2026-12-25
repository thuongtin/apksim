import ManagerCore
import SwiftUI

/// The panel at the window's right: what is selected and what can be done to it, or, with nothing selected, what needs a look.
struct DetailView: View {
    let store: Store
    let interface: Interface

    var body: some View {
        let list = store.selected()
        Group {
            if list.isEmpty {
                HomePanel(store: store, interface: interface)
            } else if list.count == 1 {
                OnePanel(store: store, interface: interface, instance: list[0]).id(list[0].id)
            } else {
                ManyPanel(store: store, interface: interface, list: list)
            }
        }
        .font(.system(size: 14))
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
    }
}

/// One instance: who it is and how it is, the two things to do first, and the tabs.
private struct OnePanel: View {
    let store: Store
    @Bindable var interface: Interface
    let instance: Instance

    var body: some View {
        let i = instance, first = BatchAction.first(for: i)
        VStack(alignment: .leading, spacing: 14) {
            header
            if let why {
                Text(why)
                    .font(.system(size: 13))
                    .foregroundStyle(.secondary)
                    .lineLimit(4)
                    .fixedSize(horizontal: false, vertical: true)
                    .help(why)
                    .textSelection(.enabled)
            }
            HStack(spacing: 8) {
                ForEach(first) { ActionButton(action: $0, list: [i], isMain: [.start, .apk].contains($0), store: store, interface: interface) }
            }
            Picker("Mục", selection: $interface.tab) {
                ForEach(Interface.DetailTab.allCases, id: \.self) { Text($0.title).tag($0) }
            }
            .labelsHidden()
            .pickerStyle(.segmented)
            .controlSize(.large)
            // A log is read from its end, and followed there.
            ScrollView {
                tab(first).frame(maxWidth: .infinity, alignment: .topLeading).padding(.horizontal, 20).padding(.bottom, 16)
            }
            .padding(.horizontal, -20)
            .defaultScrollAnchor(interface.tab == .log ? .bottom : .top)
            .defaultScrollAnchor(.top, for: .alignment)
            .id(interface.tab)
        }
        .padding(.horizontal, 20)
        .padding(.top, 12)
    }

    private var header: some View {
        let i = instance, app = store.catalog.apps[i.appID]
        return HStack(spacing: 14) {
            DeviceDrawing(device: store.catalog.devices[i.deviceID], symbol: app?.symbol ?? "app", isLive: i.mark == .running)
            VStack(alignment: .leading, spacing: 4) {
                Text(i.name).font(.system(size: 18, weight: .semibold)).lineLimit(1).truncationMode(.middle).textSelection(.enabled).help(i.name)
                Text(store.deviceName(i.deviceID)).foregroundStyle(.secondary).lineLimit(1)
                StateLine(state: i.mark, text: status)
            }
        }
    }

    private var status: String {
        let i = instance, detail = store.stateDetail(i)
        return switch i.mark {
        // A fault's own words, under the buttons, say that Android is on.
        case .failed: i.fault?.title ?? (i.state == .running ? "\(detail), Android vẫn chạy" : i.mark.title)
        case .stopped: i.stage == nil && !i.blocked && i.lastOpened != nil ? "Đã dừng, mở \(detail)" : detail
        default: detail.isEmpty || detail == i.state.title ? i.state.title : "\(i.state.title), \(detail.prefix(1).lowercased() + detail.dropFirst())"
        }
    }

    /// Only for what somebody has to understand before going on.
    private var why: String? {
        let i = instance
        if let fault = i.fault {
            return [fault.explanation, fault.detail.map { CoreWords.said($0, of: i.id) }].compactMap { $0 }.joined(separator: " ")
        }
        return i.blocked && !i.state.isOpen ? "apksim chưa hỗ trợ proxy. Instance này không được mở bằng mạng trực tiếp của Mac." : nil
    }

    @ViewBuilder private func tab(_ first: [BatchAction]) -> some View {
        switch interface.tab {
        case .overview:
            VStack(alignment: .leading, spacing: 20) {
                Fold("Hành động", .actions, interface) {
                    ActionRows(actions: BatchAction.allCases.filter { !first.contains($0) }, list: [instance], store: store, interface: interface)
                }
                Fold("Thông tin", .facts, interface) { OverviewTab(store: store, instance: instance).padding(.top, 6) }
            }
            .padding(.top, 6)
        case .device: DeviceTab(store: store, instance: instance)
        case .proxy: ProxyTab(store: store, instance: instance)
        case .snapshots: BackupTab(store: store, interface: interface, instance: instance)
        case .log: LogTab(instance: instance)
        }
    }
}

/// Several at once: how many are how, and what can be done to them together.
private struct ManyPanel: View {
    let store: Store
    let interface: Interface
    let list: [Instance]
    private static let most = 100

    var body: some View {
        PanelScroll {
            VStack(alignment: .leading, spacing: 4) {
                HStack(alignment: .firstTextBaseline) {
                    Text("\(list.count) đã chọn").font(.system(size: 18, weight: .semibold)).monospacedDigit()
                    Spacer()
                    Button("Bỏ chọn") { store.selection = [] }.buttonStyle(.borderless)
                }
                Text(summary).foregroundStyle(.secondary)
            }
        } content: {
            VStack(alignment: .leading, spacing: 20) {
                HStack(spacing: 8) {
                    ForEach([BatchAction.start, .stop]) {
                        ActionButton(action: $0, list: list, isMain: $0 == .start, store: store, interface: interface)
                    }
                }
                Fold("Hành động", .actions, interface) {
                    ActionRows(actions: BatchAction.allCases.filter { $0 != .start && $0 != .stop }, list: list, store: store, interface: interface)
                }
                Fold("Đã chọn", .chosen, interface) {
                    LazyVStack(spacing: 0) {
                        ForEach(list.prefix(Self.most)) { InstanceLine(store: store, instance: $0) }
                        if list.count > Self.most {
                            Text("và \(list.count - Self.most) instance khác")
                                .foregroundStyle(.secondary)
                                .frame(maxWidth: .infinity, minHeight: 32, alignment: .leading)
                        }
                    }
                }
            }
        }
    }

    private var summary: String {
        let states: [(RunState, String)] = [(.running, "đang chạy"), (.starting, "đang mở"), (.queued, "đang chờ"),
                                            (.stopping, "đang dừng"), (.failed, "lỗi"), (.stopped, "đã dừng")]
        return states.compactMap { state, word in
            let count = list.count { $0.mark == state }
            return count == 0 ? nil : "\(count) \(word)"
        }
        .joined(separator: ", ")
    }
}

/// One of the selected, by name: a click keeps it alone.
private struct InstanceLine: View {
    let store: Store
    let instance: Instance

    var body: some View {
        Button { store.selection = [instance.id] } label: {
            HStack(spacing: 10) {
                RowSymbol(name: store.catalog.apps[instance.appID]?.symbol ?? "app")
                Text(instance.name).lineLimit(1).truncationMode(.middle)
                Spacer(minLength: 8)
                Text(store.deviceName(instance.deviceID)).font(.system(size: 13)).foregroundStyle(.secondary).lineLimit(1)
                StateIcon(state: instance.mark).font(.system(size: 11)).frame(width: 16)
            }
            .frame(height: 32)
        }
        .buttonStyle(RowButtonStyle())
        .help("Chỉ chọn \(instance.name)")
    }
}
