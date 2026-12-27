import ManagerCore
import SwiftUI
import UniformTypeIdentifiers

/// Takes APKs, sets of splits and folders of APKs dropped from Finder, and says over what it covers what it would do with
/// them.
struct AppDrop: ViewModifier {
    /// While false nothing can be dropped, and Finder takes the files back.
    var isOn = true
    let take: ([URL]) -> Void
    @State private var hover = AppHover()

    func body(content: Content) -> some View {
        content
            .overlay { if hover.isOver { DropZone(files: hover.files) } }
            .onDrop(of: [.fileURL], delegate: Taker(isOn: isOn, hover: hover, take: take))
    }

    private struct Taker: DropDelegate {
        let isOn: Bool
        let hover: AppHover
        let take: ([URL]) -> Void

        func validateDrop(info: DropInfo) -> Bool { isOn && info.hasItemsConforming(to: [.fileURL]) }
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

/// What is being dragged over the window, or over one of its parts, now.
@MainActor @Observable
final class AppHover {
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

/// One instance's place to drop pictures and videos. An app dropped there is added, as anywhere else in the window.
struct MediaDrop: ViewModifier {
    let name: String
    let add: ([URL]) -> Void
    let push: ([URL]) -> Void
    @State private var hover = AppHover()

    func body(content: Content) -> some View {
        content
            .overlay {
                if hover.isOver {
                    let adds = (hover.files?.count ?? 0) > 0
                    RoundedRectangle(cornerRadius: Size.cardRadius)
                        .fill(Color.accentColor.opacity(0.18))
                        .strokeBorder(Color.accentColor, style: StrokeStyle(lineWidth: 2, dash: [6, 4]))
                        .overlay {
                            Text(adds ? "Thêm app" : "Thả vào \(name)").font(.detail).multilineTextAlignment(.center)
                                .padding(Space.tight)
                                .background(.regularMaterial, in: RoundedRectangle(cornerRadius: Space.tight))
                        }
                        .allowsHitTesting(false)
                }
            }
            .onDrop(of: [.fileURL], delegate: Taker(hover: hover, add: add, push: push))
    }

    private struct Taker: DropDelegate {
        let hover: AppHover
        let add: ([URL]) -> Void
        let push: ([URL]) -> Void

        func validateDrop(info: DropInfo) -> Bool { info.hasItemsConforming(to: [.fileURL]) }
        func dropEntered(info: DropInfo) { hover.enter(info.itemProviders(for: [.fileURL])) }
        func dropExited(info: DropInfo) { hover.leave() }
        func dropUpdated(info: DropInfo) -> DropProposal? { DropProposal(operation: .copy) }

        func performDrop(info: DropInfo) -> Bool {
            let providers = info.itemProviders(for: [.fileURL])
            hover.leave()
            Task {
                let urls = await AppHover.urls(providers)
                if AppFiles(urls).count > 0 { add(urls) } else { push(urls) }
            }
            return true
        }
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
            RoundedRectangle(cornerRadius: Size.sheetRadius).strokeBorder(color, style: .init(lineWidth: 2, dash: [8, 6])).padding(Space.margin)
            VStack(spacing: Space.item) {
                Image(systemName: isUsable ? "square.and.arrow.down" : "nosign").font(.system(size: 40)).foregroundStyle(color)
                Text(title).font(.panelTitle)
                Text(detail).font(.main).foregroundStyle(.secondary)
                if isUsable, let refused = files?.refused, !refused.isEmpty {
                    Text("Bỏ qua: \(refused.joined(separator: ", "))").font(.detail).foregroundStyle(.secondary).lineLimit(2)
                }
            }
            .multilineTextAlignment(.center)
            .padding(2 * Space.margin)
        }
        .allowsHitTesting(false)
        .accessibilityElement(children: .combine)
    }
}
