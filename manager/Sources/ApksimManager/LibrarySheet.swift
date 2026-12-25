import ManagerCore
import SwiftUI

/// Every APK apksim keeps: which instances have it, how much room it takes, and what can be done with it. An APK stays here
/// when its instances are deleted, until somebody deletes it.
struct LibrarySheet: View {
    let store: Store
    let interface: Interface
    @Environment(\.dismiss) private var dismiss
    @State private var typed = ""
    @State private var selection: Set<String> = []
    @State private var order = [KeyPathComparator(\Line.used, order: .reverse)]
    /// Adding or deleting: one at a time.
    @State private var working = ""
    /// What came of the last one.
    @State private var said = ""
    @State private var isWrong = false
    /// Asked about before they are deleted.
    @State private var deleting: Removal?
    @FocusState private var focus: Place?

    private enum Place { case search, table }

    /// An APK, and the names of the instances that have it now.
    struct Line: Identifiable {
        let apk: KeptAPK
        let users: [String]

        var id: String { apk.id }
        var name: String { apk.title.folded }
        var version: String { apk.version ?? "" }
        var bytes: Double { apk.bytes }
        var used: Double { apk.used }
        var count: Int { users.count }
    }

    /// What is asked before APKs are deleted. Nil when there is none, or an instance has one of them.
    @MainActor struct Removal {
        let apks: [KeptAPK]

        init?(_ lines: [Line]) {
            guard !lines.isEmpty, lines.allSatisfy(\.users.isEmpty) else { return nil }
            apks = lines.map(\.apk)
        }

        var title: String { apks.count == 1 ? "Xóa \(apks[0].title) khỏi kho?" : "Xóa \(apks.count) APK khỏi kho?" }
        /// At most: a copy shares its room with the file it was made from, while that is there unchanged.
        var text: String {
            "Giải phóng tối đa \(Format.megabytes(apks.reduce(0) { $0 + $1.megabytes })). Chỉ xóa bản apksim giữ, không xóa file gốc. Muốn dùng lại thì phải thêm lại."
        }
    }

    var body: some View {
        let users = store.usersOfAPKs
        let all = store.kept.map { one in Line(apk: one, users: (one.apk.flatMap { users[$0] } ?? []).map(\.name).sorted(by: before)) }
        let shown = all.filter { $0.apk.matches(typed, $0.users) }.sorted(using: order), chosen = shown.filter { selection.contains($0.id) }
        VStack(spacing: 0) {
            HStack(spacing: Space.item) {
                VStack(alignment: .leading, spacing: 0) {
                    Text("Kho APK").font(.panelTitle)
                    Text(all.isEmpty ? " " : "\(all.count) APK, \(Format.megabytes(all.reduce(0) { $0 + $1.apk.megabytes }))")
                        .font(.detail).foregroundStyle(.secondary)
                }
                Spacer()
                TextField("Tìm APK", text: $typed)
                    .focused($focus, equals: .search)
                    .textFieldStyle(BoxFieldStyle(isFocused: focus == .search))
                    .frame(width: 260)
                    .onKeyPress(.downArrow) {
                        guard let first = shown.first else { return .ignored }
                        if chosen.isEmpty { selection = [first.id] }
                        focus = .table
                        return .handled
                    }
                Button("Thêm APK...") { add(Interface.chooseApps()) }.disabled(!canWork)
            }
            .controlSize(.large)
            .padding([.horizontal, .top], Space.margin)
            .padding(.bottom, Space.item)
            Divider()
            table(shown, isEmpty: all.isEmpty)
            Divider()
            HStack(spacing: Space.near) {
                status(chosen)
                Spacer(minLength: Space.item)
                Button("Xóa khỏi kho") { ask(chosen) }.disabled(!canDelete(chosen)).fixedSize()
                Button("Đóng", role: .cancel) { dismiss() }.keyboardShortcut(.cancelAction).fixedSize()
                Button("Tạo instance") { create(chosen) }
                    .keyboardShortcut(.defaultAction)
                    .disabled(!chosen.contains(where: \.apk.isWhole))
                    .fixedSize()
            }
            .controlSize(.large)
            .padding(.horizontal, Space.margin)
            .frame(height: 56)
        }
        .font(.main)
        .frame(width: 900, height: 620)
        .modifier(AppDrop(isOn: canWork, take: add))
        .onAppear {
            store.readLibrary()
            focus = .search
        }
        .onChange(of: store.kept.map(\.id)) { selection.formIntersection(store.kept.map(\.id)) }
        .onChange(of: selection) { if !selection.isEmpty { (said, isWrong) = ("", false) } }
        .alert(deleting?.title ?? "", isPresented: Binding { deleting != nil } set: { if !$0 { deleting = nil } }, presenting: deleting) { removal in
            Button("Xóa", role: .destructive) { delete(removal.apks) }
            Button("Hủy", role: .cancel) {}
        } message: { Text($0.text) }
    }

    /// How much further in than its cells the system begins the title of a column.
    private static let lead: CGFloat = 2

    private func table(_ lines: [Line], isEmpty: Bool) -> some View {
        Table(lines, selection: $selection, sortOrder: $order) {
            TableColumn("App", value: \.name) { line in
                HStack(spacing: Space.near) {
                    RowSymbol(name: line.apk.isWhole ? line.apk.icon ?? "app" : "exclamationmark.triangle")
                    VStack(alignment: .leading, spacing: 0) {
                        Text(line.apk.name)
                        Text(line.apk.problem ?? line.apk.package ?? "").font(.note)
                            .foregroundStyle(line.apk.isWhole ? Color.secondary : Color(nsColor: .systemRed))
                    }
                    .lineLimit(1)
                }
                .frame(height: Size.tallRow)
                .padding(.leading, Self.lead)
                .help([line.apk.problem, line.apk.file].compactMap(\.self).joined(separator: "\n"))
            }
            // With hundreds of lines the system takes the ideal widths as they are, before it takes off a scroll bar that
            // is always shown: together they leave room for one, or the table scrolls sideways.
            .width(min: 200, ideal: 280)
            TableColumn("Phiên bản", value: \.version) {
                Text($0.version).padding(.leading, Self.lead).help($0.apk.versionCode.map { "Mã phiên bản \($0)" } ?? "")
            }
                .width(min: 80, ideal: 110)
            TableColumn("Dung lượng", value: \.bytes) { Text(Format.megabytes($0.apk.megabytes)).monospacedDigit().padding(.leading, Self.lead) }
                .width(min: 90, ideal: 95)
            TableColumn("Dùng gần nhất", value: \.used) {
                Text(Format.ago($0.apk.lastUsed)).padding(.leading, Self.lead).help(Format.date($0.apk.lastUsed))
            }
                .width(min: 128, ideal: 128)
            TableColumn("Instance", value: \.count) { line in
                Text(line.users.isEmpty ? "Không có" : "\(line.count): \(line.users.prefix(5).joined(separator: ", "))")
                    .foregroundStyle(line.users.isEmpty ? .secondary : .primary)
                    .padding(.leading, Self.lead)
                    .help(line.users.prefix(40).joined(separator: "\n") + (line.count > 40 ? "\nvà \(line.count - 40) instance khác" : ""))
            }
            .width(min: 100, ideal: 150)
        }
        .lineLimit(1)
        .alternatingRowBackgrounds(.disabled)  // it paints lines of another height under the last one
        .padding(.horizontal, Self.lead)
        .focused($focus, equals: .table)
        .onDeleteCommand { ask(lines.filter { selection.contains($0.id) }) }
        .contextMenu(forSelectionType: String.self) { ids in
            let these = lines.filter { ids.contains($0.id) }
            if !these.isEmpty {
                Button("Tạo instance") { create(these) }.disabled(!these.contains(where: \.apk.isWhole))
                Button("Xóa khỏi kho", role: .destructive) { ask(these) }.disabled(!canDelete(these))
            }
        } primaryAction: { ids in
            create(lines.filter { ids.contains($0.id) })
        }
        .overlay {
            if lines.isEmpty {
                VStack(spacing: Space.near) {
                    Text(store.libraryProblem ?? (!store.knowsLibrary ? "Đang đọc kho APK" : isEmpty ? "Kho chưa có APK nào" : "Không có APK nào khớp"))
                        .font(.pageMessage)
                    if isEmpty, store.knowsLibrary, store.libraryProblem == nil {
                        Text("Thả file vào đây hoặc bấm Thêm APK. APK dùng để tạo instance tự vào kho.").foregroundStyle(.secondary)
                    }
                }
                .multilineTextAlignment(.center)
                .padding(Space.margin)
            }
        }
    }

    /// Two lines at most, in a bar whose height stays.
    @ViewBuilder private func status(_ chosen: [Line]) -> some View {
        if !working.isEmpty {
            ProgressView().controlSize(.small)
            Text(working).foregroundStyle(.secondary)
        } else if !said.isEmpty {
            Text(said).foregroundStyle(isWrong ? Color(nsColor: .systemRed) : .secondary).lineLimit(2).textSelection(.enabled).help(said)
        } else if !chosen.isEmpty {
            let used = chosen.filter { !$0.users.isEmpty }
            Text(used.isEmpty ? "Đang chọn \(chosen.count) APK, \(Format.megabytes(chosen.reduce(0) { $0 + $1.apk.megabytes }))"
                : chosen.count == 1 ? "Không xóa được vì \(used[0].count) instance đang dùng"
                : "Không xóa được vì \(used.count) APK có instance đang dùng")
                .foregroundStyle(.secondary).lineLimit(2)
        }
    }

    private var canWork: Bool { working.isEmpty && store.knowsLibrary && store.libraryProblem == nil }

    private func canDelete(_ lines: [Line]) -> Bool { canWork && Removal(lines) != nil }

    private func before(_ a: String, _ b: String) -> Bool { a.localizedStandardCompare(b) == .orderedAscending }

    private func add(_ urls: [URL]) {
        let files = AppFiles(urls), refused = files.refused.isEmpty ? "" : "Không phải file app: \(files.refused.joined(separator: ", "))"
        guard canWork, !urls.isEmpty else { return }
        (said, isWrong) = (refused, !refused.isEmpty)
        guard files.count > 0 else { return }
        working = "Đang thêm \(files.count) file"
        Task {
            let done = await store.addToLibrary(files)
            // What is new is what somebody goes on with, so nothing hides it.
            if !done.ids.isEmpty { (typed, selection) = ("", done.ids) }
            // After the selection, which takes the last words away.
            await Task.yield()
            (working, said, isWrong) = ("", [done.said, refused].filter { !$0.isEmpty }.joined(separator: ". "), done.isWrong || !refused.isEmpty)
        }
    }

    private func ask(_ lines: [Line]) { if canWork { deleting = Removal(lines) } }

    private func delete(_ apks: [KeptAPK]) {
        working = "Đang xóa \(apks.count) APK"
        Task {
            let done = await store.deleteFromLibrary(Set(apks.map(\.id)))
            await Task.yield()
            (working, said, isWrong) = ("", done.said, done.isWrong)
        }
    }

    /// The form opens when this sheet is gone: a window has one at a time.
    private func create(_ lines: [Line]) {
        let builds = lines.filter(\.apk.isWhole).compactMap(\.apk.apk)
        guard !builds.isEmpty else { return }
        interface.picked = builds
        dismiss()
    }
}
