import ManagerCore
import SwiftUI
import UniformTypeIdentifiers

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
        .font(.main)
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
        VStack(alignment: .leading, spacing: Space.item) {
            header
            if let why {
                Text(why)
                    .font(.detail)
                    .foregroundStyle(.secondary)
                    .lineLimit(4)
                    .fixedSize(horizontal: false, vertical: true)
                    .help(why)
                    .textSelection(.enabled)
            }
            HStack(spacing: Space.near) {
                ForEach(first) { ActionButton(action: $0, list: [i], isMain: [.start, .apk].contains($0), store: store, interface: interface) }
            }
            if !i.broken { GiveFiles(store: store, interface: interface, id: i.id) }
            Tabs(label: "Mục", selection: $interface.tab, values: Interface.DetailTab.allCases.map { ($0, $0.title) })
            // A log is read from its end, and followed there.
            MarginScroll { tab(first) }
            .environment(\.listsStayInView, true)
            .padding(.horizontal, -Space.margin)
            .defaultScrollAnchor(interface.tab == .log ? .bottom : .top)
            .defaultScrollAnchor(.top, for: .alignment)
            .id(interface.tab)
        }
        .padding(.horizontal, Space.margin)
        .padding(.top, Space.item)
    }

    private var header: some View {
        let i = instance, app = store.catalog.apps[i.appID]
        return HStack(spacing: Space.item) {
            DeviceDrawing(screen: store.screenSize(i.deviceID), symbol: app?.symbol ?? "app", isLive: i.mark == .running)
            VStack(alignment: .leading, spacing: Space.tight) {
                Text(store.shownName(i)).font(.panelTitle).lineLimit(1).truncationMode(.middle).textSelection(.enabled).help(i.name)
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
            VStack(alignment: .leading, spacing: Space.group) {
                Fold("Hành động", .actions, interface) {
                    ActionRows(actions: BatchAction.allCases.filter { !first.contains($0) }, list: [instance], store: store, interface: interface)
                }
                Fold("Thông tin", .facts, interface) { OverviewTab(store: store, instance: instance) }
            }
        case .device: DeviceTab(store: store, interface: interface, instance: instance)
        case .proxy: ProxyTab(store: store, instance: instance)
        case .snapshots: BackupTab(store: store, interface: interface, instance: instance)
        case .log: LogTab(instance: instance)
        }
    }
}

/// Where pictures and videos go into an instance's storage, by dropping or choosing them. Its height stays, whatever it
/// says.
private struct GiveFiles: View {
    let store: Store
    let interface: Interface
    let id: String
    @State private var chooses = false
    private static let kinds = [UTType.image, .movie] + ["mkv", "webm", "3gp"].compactMap { UTType(filenameExtension: $0) }

    var body: some View {
        let state = store.pushes[id]
        HStack(spacing: Space.near) {
            Text(state?.text ?? "Thả ảnh, video vào đây").font(.detail).lineLimit(2).help(state?.text ?? "")
                .foregroundStyle(.secondary)
                .frame(maxWidth: .infinity, alignment: .leading)
            Button("Chọn file…") { chooses = true }
                .accessibilityLabel("Chọn ảnh, video để đưa vào app")
        }
        .frame(height: 34)
        .padding(.horizontal, Space.near)
        .padding(.vertical, Space.tight)
        .overlay(RoundedRectangle(cornerRadius: Size.cardRadius)
            .strokeBorder(Color(nsColor: .separatorColor), style: StrokeStyle(lineWidth: 1, dash: [5, 3])))
        .modifier(MediaDrop(name: "app này", add: interface.create, push: { store.push($0, to: id) }))
        .fileImporter(isPresented: $chooses, allowedContentTypes: Self.kinds, allowsMultipleSelection: true) { result in
            if case .success(let files) = result { store.push(files, to: id) }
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
            VStack(alignment: .leading, spacing: Space.tight) {
                HStack(alignment: .firstTextBaseline) {
                    Text("\(list.count) đã chọn").font(.panelTitle).monospacedDigit()
                    Spacer()
                    Button("Bỏ chọn") { store.selection = [] }.buttonStyle(.borderless)
                }
                Text(summary).foregroundStyle(.secondary)
            }
        } content: {
            VStack(alignment: .leading, spacing: Space.group) {
                HStack(spacing: Space.near) {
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
                                .frame(maxWidth: .infinity, minHeight: Size.row, alignment: .leading)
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
            HStack(spacing: Space.near) {
                RowSymbol(name: store.catalog.apps[instance.appID]?.symbol ?? "app")
                Text(store.shownName(instance)).lineLimit(1).truncationMode(.middle)
                Spacer(minLength: Space.near)
                Text(store.deviceName(instance.deviceID)).font(.detail).foregroundStyle(.secondary).lineLimit(1)
                StateIcon(state: instance.mark).font(.system(size: Size.markSymbol)).frame(width: Size.icon)
            }
            .frame(height: Size.row)
        }
        .buttonStyle(RowButtonStyle())
        .help("Chỉ chọn \(store.shownName(instance))")
    }
}
