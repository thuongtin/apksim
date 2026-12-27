import AppKit
import ManagerCore
import SwiftUI

/// The picture of a running app, about once a second, over whatever stands there until the first one. Asked for only
/// while the window can be seen and this screen is scrolled into view.
struct LiveScreen: View {
    let port: Int
    /// The card's long side in pixels of the display.
    let pixels: Int
    let isWindowVisible: Bool
    @State private var picture: Picture?
    @State private var isScrolledIn = false

    private struct Picture {
        let image: CGImage
        let hash: String
    }

    private struct Question: Equatable {
        let pixels: Int, isAsked: Bool
    }

    /// Enough for any card at two pixels a point, and no more than half of a phone's screen each way.
    private static let largest = 900

    var body: some View {
        Color.clear
            .overlay {
                if let picture {
                    Image(decorative: picture.image, scale: 1).resizable().interpolation(.medium).aspectRatio(contentMode: .fit)
                        .background(Color.black)
                }
            }
            .onScrollVisibilityChange(threshold: 0.01) { isScrolledIn = $0 }
            .task(id: Question(pixels: min(pixels, Self.largest), isAsked: isWindowVisible && isScrolledIn)) {
                await watch(min(pixels, Self.largest), isAsked: isWindowVisible && isScrolledIn)
            }
    }

    private func watch(_ most: Int, isAsked: Bool) async {
        guard isAsked else { return }
        let port = port
        while !Task.isCancelled {
            let shown = picture?.hash
            let answer = await Task.detached(priority: .utility) { Thumb.fetch(port: port, max: most, shown: shown) }.value
            if Task.isCancelled { return }
            switch answer {
            case .new(let thumb): if let image = Self.image(thumb) { picture = Picture(image: image, hash: thumb.hash) }
            case .same: break
            case .withheld: picture = nil
            case .unsupported: return
            }
            try? await Task.sleep(for: .seconds(1))
        }
    }

    private static func image(_ thumb: Thumb) -> CGImage? {
        guard let data = CGDataProvider(data: thumb.pixels as CFData),
              let colors = CGColorSpace(name: CGColorSpace.sRGB) else { return nil }
        // The screen is opaque: its alpha is not used.
        let layout = CGBitmapInfo.byteOrder32Little.rawValue | CGImageAlphaInfo.noneSkipFirst.rawValue
        return CGImage(width: thumb.width, height: thumb.height, bitsPerComponent: 8, bitsPerPixel: 32,
                       bytesPerRow: thumb.width * 4, space: colors, bitmapInfo: CGBitmapInfo(rawValue: layout),
                       provider: data, decode: nil, shouldInterpolate: true, intent: .defaultIntent)
    }
}

/// Says whether any of the window this is in can be seen: not when it is minimized, covered or on another space.
struct WindowVisibility: NSViewRepresentable {
    let changed: (Bool) -> Void

    func makeNSView(context: Context) -> Watcher { Watcher(changed) }
    func updateNSView(_ view: Watcher, context: Context) { view.changed = changed }

    final class Watcher: NSView {
        var changed: (Bool) -> Void

        init(_ changed: @escaping (Bool) -> Void) {
            self.changed = changed
            super.init(frame: .zero)
        }

        @available(*, unavailable) required init?(coder: NSCoder) { fatalError() }

        override func viewDidMoveToWindow() {
            super.viewDidMoveToWindow()
            let center = NotificationCenter.default
            center.removeObserver(self)
            guard let window else { return }
            center.addObserver(self, selector: #selector(report), name: NSWindow.didChangeOcclusionStateNotification, object: window)
            // Not during the update that put this view there.
            DispatchQueue.main.async { [weak self] in self?.report() }
        }

        @objc private func report() {
            guard let window else { return }
            changed(window.occlusionState.contains(.visible))
        }
    }
}
