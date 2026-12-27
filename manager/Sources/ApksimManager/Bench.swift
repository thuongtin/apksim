import AppKit
import ManagerCore

/// Times the work the main thread does for each keystroke and each scroll step in the real window, drawing included.
@MainActor enum Bench {
    static func run(_ store: Store, _ interface: Interface) async {
        interface.manage()  // the desk is built away before anything is timed
        try? await Task.sleep(for: .seconds(2))
        guard let window = NSApp.windows.first(where: { $0.contentView != nil && $0.isVisible }) else { exit(1) }
        for mode in [Interface.ViewMode.table, .grid] {
            interface.manage(mode)
            store.clearFilters()
            window.setFrame(NSRect(x: 40, y: 60, width: 2900, height: 1500), display: true)
            try? await Task.sleep(for: .seconds(1))
            print("\(mode.rawValue): \(store.visible.count) rows, window \(Int(window.frame.width))x\(Int(window.frame.height)) pt")

            var keys: [Double] = []
            for word in ["demo", "device:galaxy", "proxy:none", "tag:smoke", "app -tag:kiểm"] {
                for n in 1...word.count {
                    keys.append(time { store.typed = String(word.prefix(n)) })
                    draw(window, &keys)
                    await Task.yield()
                }
                store.typed = ""
                try? await Task.sleep(for: .milliseconds(50))
            }
            report("\(mode.rawValue): keystroke", keys)

            guard let list = find(in: window.contentView!), let clip = list.enclosingScrollView?.contentView else { continue }
            var steps: [Double] = []
            let bottom = list.frame.height - clip.bounds.height
            var y: CGFloat = 0
            while y < bottom && steps.count < 600 {
                y += 96  // about 11,500 pt/s at 120 Hz: a hard flick
                steps.append(time {
                    clip.scroll(to: NSPoint(x: clip.bounds.minX, y: min(y, bottom)))
                    list.enclosingScrollView?.reflectScrolledClipView(clip)
                })
                draw(window, &steps)
                await Task.yield()
            }
            report("\(mode.rawValue): scroll step", steps)
        }
        exit(0)
    }

    private static func time(_ work: () -> Void) -> Double {
        let t = ContinuousClock().measure(work)
        return Double(t.components.attoseconds) / 1e15 + Double(t.components.seconds) * 1000
    }

    /// Adds layout, drawing and the commit to the last entry.
    private static func draw(_ window: NSWindow, _ list: inout [Double]) {
        list[list.count - 1] += time {
            RunLoop.main.run(until: Date())  // lets SwiftUI apply the change
            window.layoutIfNeeded()
            window.displayIfNeeded()
            CATransaction.flush()
        }
    }

    private static func find(in view: NSView) -> NSView? {
        if view is NSTableView, view.accessibilityLabel() == "Danh sách instance" { return view }
        if view is NSCollectionView { return view }
        return view.subviews.lazy.compactMap(find).first
    }

    private static func report(_ name: String, _ ms: [Double]) {
        let s = ms.sorted()
        guard !s.isEmpty else { return }
        func at(_ q: Double) -> String { String(format: "%.1f", s[Int(Double(s.count - 1) * q)]) }
        print("\(name): \(s.count) samples, median \(at(0.5)) ms, p95 \(at(0.95)) ms, max \(at(1)) ms")
    }
}
