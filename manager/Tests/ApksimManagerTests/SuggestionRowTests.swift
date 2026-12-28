import AppKit
import SwiftUI
import Testing
@testable import ApksimManager

/// A row of the suggestions under a field: its name, and what is said about it at the other end.
@MainActor @Suite(.serialized) struct SuggestionRowTests {
    /// An app that is a file is told by its path, which is often longer than the list is wide.
    @Test func aLongPathLeavesTheNameWhole() async throws {
        let name = "Ứng dụng thử nghiệm 1.2.3"
        let path = "/Volumes/Data/builds/device-check/a-folder-with-a-long-name/another-one/app-universal-release-signed.apk"
        let short = try await drawn(name, detail: "ít"), long = try await drawn(name, detail: path)
        // The icon and the name, which end well before the middle of the list: the same whatever is said after them.
        #expect(short.pixels(upTo: 160) == long.pixels(upTo: 160))
    }

    /// A short word on a row, such as a number of devices or a size, is not what gives way to a long name.
    @Test(arguments: ["295 máy", "< 1 MB, 5 phút trước"]) func aLongNameLeavesAShortDetailAndTheCountWhole(detail: String) async throws {
        let name = String(repeating: "Ứng dụng thử nghiệm có tên rất dài ", count: 3)
        let short = try await drawn("A", detail: detail, count: 1234), long = try await drawn(name, detail: detail, count: 1234)
        // The count and the detail before it, at the end of the row.
        #expect(short.pixels(from: detail.count > 10 ? 220 : 290) == long.pixels(from: detail.count > 10 ? 220 : 290))
    }

    private func drawn(_ title: String, detail: String, count: Int? = nil) async throws -> NSBitmapImageRep {
        let size = CGSize(width: 390, height: 40)
        let view = NSHostingView(rootView: SuggestionList(label: "App", rows: [.init(id: "a", title: title, detail: detail, symbol: "app", count: count)],
                                                          current: nil) { _ in })
        let window = NSWindow(contentRect: NSRect(origin: .zero, size: size), styleMask: [.borderless], backing: .buffered, defer: true)
        window.isReleasedWhenClosed = false
        window.contentView = view
        window.alphaValue = 0
        window.orderBack(nil)
        defer { window.close() }
        for _ in 0..<10 {
            window.layoutIfNeeded()
            try await Task.sleep(for: .milliseconds(30))
        }
        let image = try #require(view.bitmapImageRepForCachingDisplay(in: view.bounds))
        view.cacheDisplay(in: view.bounds, to: image)
        return image
    }
}

private extension NSBitmapImageRep {
    /// The colours left of `points`.
    func pixels(upTo points: CGFloat) -> [NSColor?] {
        let width = Int(points * CGFloat(pixelsWide) / size.width)
        return (0..<pixelsHigh).flatMap { y in (0..<width).map { colorAt(x: $0, y: y) } }
    }

    /// The colours right of `points`.
    func pixels(from points: CGFloat) -> [NSColor?] {
        let start = Int(points * CGFloat(pixelsWide) / size.width)
        return (0..<pixelsHigh).flatMap { y in (start..<pixelsWide).map { colorAt(x: $0, y: y) } }
    }
}
