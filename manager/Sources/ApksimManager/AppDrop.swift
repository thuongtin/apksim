import ManagerCore
import SwiftUI
import UniformTypeIdentifiers

/// Takes APKs, sets of splits and folders of APKs dropped from Finder, and says over what it covers what it would do with
/// them.
struct AppDrop: ViewModifier {
    let take: ([URL]) -> Void
    @State private var hover = AppHover()

    func body(content: Content) -> some View {
        content
            .overlay { if hover.isOver { DropZone(files: hover.files) } }
            .onDrop(of: [.fileURL], delegate: Taker(hover: hover, take: take))
    }

    private struct Taker: DropDelegate {
        let hover: AppHover
        let take: ([URL]) -> Void

        func validateDrop(info: DropInfo) -> Bool { info.hasItemsConforming(to: [.fileURL]) }
        func dropEntered(info: DropInfo) { hover.enter(info.itemProviders(for: [.fileURL])) }
        func dropExited(info: DropInfo) { hover.leave() }
        func dropUpdated(info: DropInfo) -> DropProposal? { DropProposal(operation: hover.files?.count == 0 ? .forbidden : .copy) }

        func performDrop(info: DropInfo) -> Bool {
            let providers = info.itemProviders(for: [.fileURL])
            hover.leave()
            Task { take(await AppHover.urls(providers)) }
            return true
        }
    }
}

/// What is being dragged over the window now.
@MainActor @Observable
private final class AppHover {
    private(set) var isOver = false
    /// nil until they are known.
    private(set) var files: AppFiles?
    @ObservationIgnored private var turn = 0

    func enter(_ providers: [NSItemProvider]) {
        leave()
        isOver = true
        let mine = turn
        Task {
            let found = AppFiles(await Self.urls(providers))
            if mine == turn { files = found }
        }
    }

    func leave() {
        turn += 1
        (isOver, files) = (false, nil)
    }

    static func urls(_ providers: [NSItemProvider]) async -> [URL] {
        var all: [URL] = []
        for provider in providers {
            let url = await withCheckedContinuation { done in
                _ = provider.loadObject(ofClass: URL.self) { url, _ in done.resume(returning: url) }
            }
            if let url { all.append(url) }
        }
        return all
    }
}

private struct DropZone: View {
    let files: AppFiles?

    private var isUsable: Bool { files?.count != 0 }

    private var title: String {
        guard let files else { return "Thả để thêm app" }
        guard isUsable else { return "Không có app nào ở đây" }
        return files.apps.map { "Thả để thêm \($0) app" } ?? "Thả để thêm \(files.count) file"
    }

    private var detail: String {
        guard isUsable else { return "Chỉ nhận \(AppFiles.kinds)." }
        guard let files, files.count > 1 else { return "Bạn chọn thiết bị ở bước sau." }
        return (files.apps == nil ? "Các file của cùng một app được gộp lại." : "Mỗi app tạo một instance.") + " Bạn chọn thiết bị ở bước sau."
    }

    var body: some View {
        let color = isUsable ? Color.accentColor : Color(nsColor: .systemRed)
        ZStack {
            Rectangle().fill(Color(nsColor: .windowBackgroundColor)).opacity(0.97)
            RoundedRectangle(cornerRadius: 14).strokeBorder(color, style: .init(lineWidth: 2, dash: [8, 6])).padding(16)
            VStack(spacing: 10) {
                Image(systemName: isUsable ? "square.and.arrow.down" : "nosign").font(.system(size: 40)).foregroundStyle(color)
                Text(title).font(.system(size: 22, weight: .semibold))
                Text(detail).font(.system(size: 14)).foregroundStyle(.secondary)
                if isUsable, let refused = files?.refused, !refused.isEmpty {
                    Text("Bỏ qua: \(refused.joined(separator: ", "))").font(.system(size: 13)).foregroundStyle(.secondary).lineLimit(2)
                }
            }
            .multilineTextAlignment(.center)
            .padding(40)
        }
        .allowsHitTesting(false)
        .accessibilityElement(children: .combine)
    }
}
