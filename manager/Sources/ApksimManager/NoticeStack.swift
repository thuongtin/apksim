import ManagerCore
import SwiftUI

/// What was just done or went wrong, and how far the adding of apps is, in the corner of the list: nothing moves for it and
/// it takes no focus.
struct NoticeStack: View {
    let store: Store
    let interface: Interface
    /// The list's.
    let width: CGFloat
    @Environment(\.accessibilityReduceMotion) private var still

    var body: some View {
        let notices = store.notices.all.shown
        VStack(alignment: .trailing, spacing: Space.near) {
            ForEach(notices) { notice in
                FloatingCard { NoticeRow(notice: notice, store: store, interface: interface) }.transition(coming)
            }
            if let job = store.adder.job {
                FloatingCard { AddProgress(job: job, store: store) }.transition(coming)
            }
        }
        .frame(width: max(0, min(392, width - 2 * Space.margin)))
        .onContinuousHover { store.notices.isHeld = if case .active = $0 { true } else { false } }
        .padding(Space.margin)
        .animation(still ? nil : .snappy(duration: 0.25), value: notices.map(\.id))
        .animation(still ? nil : .snappy(duration: 0.25), value: store.adder.job == nil)
    }

    private var coming: AnyTransition { .move(edge: .trailing).combined(with: .opacity) }
}

private struct FloatingCard<Content: View>: View {
    @ViewBuilder let content: Content

    var body: some View {
        content
            .padding(Space.item)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(.regularMaterial, in: RoundedRectangle(cornerRadius: Size.cardRadius))
            .overlay(RoundedRectangle(cornerRadius: Size.cardRadius).strokeBorder(Color(nsColor: .separatorColor)))
            .shadow(color: .black.opacity(0.35), radius: 12, y: 4)
    }
}

private struct NoticeRow: View {
    let notice: Notice
    let store: Store
    let interface: Interface

    var body: some View {
        HStack(spacing: Space.near) {
            symbol.frame(width: Size.icon, height: Size.icon)
            VStack(alignment: .leading, spacing: 2) {
                Text(notice.title).font(.main.weight(notice.kind == .error ? .medium : .regular)).lineLimit(2).help(notice.title)
                if let detail = notice.detail { Text(detail).font(.detail).foregroundStyle(.secondary).lineLimit(2).help(detail) }
            }
            .accessibilityElement(children: .combine)
            Spacer(minLength: 0)
            action.controlSize(.large)
            if notice.kind == .error { IconButton(title: "Đóng thông báo", symbol: "xmark") { store.notices.close(notice.id) } }
        }
    }

    @ViewBuilder private var symbol: some View {
        switch notice.kind {
        case .done: Image(systemName: "checkmark.circle.fill").foregroundStyle(Color(nsColor: .systemGreen)).accessibilityLabel("Xong")
        case .busy: ProgressView().controlSize(.small).accessibilityLabel("Đang làm")
        case .error:
            Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(Color(nsColor: .systemRed)).accessibilityLabel("Lỗi")
        }
    }

    @ViewBuilder private var action: some View {
        switch notice.action {
        case .undo: Button("Hoàn tác") { store.takeBack(notice.id) }
        case .log(let id): Button("Xem log") { interface.showLog(id, store) }
        case .apk(let id): Button("Chọn lại APK") { interface.chooseAPK(id, store) }
        case .failed: Button("Xem các lỗi") { interface.show(.failed, store) }
        case nil: EmptyView()
        }
    }
}

/// How many of the apps are done, and how far each is.
private struct AddProgress: View {
    let job: AddJob
    let store: Store

    /// More of them scroll.
    private static let rows = 6

    var body: some View {
        VStack(alignment: .leading, spacing: Space.near) {
            HStack(spacing: Space.near) {
                Text(job.title).font(.main.weight(.medium)).lineLimit(1)
                Spacer(minLength: 0)
                Text("Xong \(job.done) trên \(job.entries.count)").font(.detail).monospacedDigit().foregroundStyle(.secondary)
                if job.isOver {
                    IconButton(title: "Đóng thông báo", symbol: "xmark") { store.adder.close() }
                } else if !job.isCancelled {
                    Button("Hủy") { store.adder.cancel() }.controlSize(.large).help("Dừng phần chưa bắt đầu. Những gì đã tạo được giữ lại.")
                }
            }
            .frame(height: Size.control)
            ProgressView(value: Double(job.done), total: Double(job.entries.count))
                .labelsHidden()
                .accessibilityLabel(job.title)
                .accessibilityValue("Xong \(job.done) trên \(job.entries.count)")
            if job.entries.count > Self.rows {
                ScrollViewReader { scroll in
                    ScrollView { entries }
                        .frame(height: (CGFloat(Self.rows) + 0.5) * Size.sidebarRow)
                        // Follows the app apksim is at, unless somebody is looking at another.
                        .onChange(of: job.entries.first { $0.phase == .creating }?.id) { _, now in
                            if let now, !store.notices.isHeld { scroll.scrollTo(now, anchor: .center) }
                        }
                }
            } else {
                entries
            }
        }
    }

    private var entries: some View {
        LazyVStack(spacing: 0) { ForEach(job.entries) { AddRow(entry: $0, job: job, store: store) } }
    }
}

private struct AddRow: View {
    let entry: AddJob.Entry
    let job: AddJob
    let store: Store

    var body: some View {
        let instances = entry.ids.compactMap { store.byID[$0] }, word = job.word(entry, instances, store.stateDetail)
        let (symbol, color) = look(instances)
        HStack(spacing: Space.near) {
            Image(systemName: symbol).foregroundStyle(color).frame(width: Size.icon).accessibilityHidden(true)
            Text(entry.name).lineLimit(1).truncationMode(.middle).layoutPriority(1)
            Spacer(minLength: 0)
            Text(word).monospacedDigit().foregroundStyle(.secondary).lineLimit(1)
        }
        .font(.detail)
        .frame(height: Size.sidebarRow)
        .help(entry.why ?? "\(entry.name): \(word)")
        .accessibilityElement(children: .combine)
    }

    private func look(_ instances: [Instance]) -> (String, Color) {
        switch entry.phase {
        case .waiting: ("clock", .secondary)
        case .creating: ("arrow.down.circle", .primary)
        case .failed: ("exclamationmark.triangle.fill", Color(nsColor: .systemRed))
        case .cancelled: ("minus.circle", .secondary)
        case .made where instances.contains(where: \.didNotOpen): ("exclamationmark.triangle.fill", Color(nsColor: .systemRed))
        case .made where instances.contains { $0.state == .queued }: ("clock", .secondary)
        case .made where instances.contains { $0.state == .starting }: ("arrow.down.circle", .primary)
        case .made: ("checkmark.circle.fill", Color(nsColor: .systemGreen))
        }
    }
}
