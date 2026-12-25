import AppKit
import ManagerCore
import SwiftUI

/// The same rows as cards. Each card draws itself, so a screen full of them is one view apiece.
struct InstanceGrid: NSViewRepresentable {
    let store: Store
    let interface: Interface
    let rows: [Instance]
    let apps: [String: AppInfo]
    let selection: Set<String>

    func makeCoordinator() -> Coordinator { Coordinator(store, interface) }

    func makeNSView(context: Context) -> NSScrollView {
        let layout = Cards()
        layout.minimumInteritemSpacing = 12
        layout.minimumLineSpacing = 12
        layout.sectionInset = NSEdgeInsets(top: 8, left: 20, bottom: 20, right: 20)
        let grid = Grid()
        grid.collectionViewLayout = layout
        grid.isSelectable = true
        grid.allowsMultipleSelection = true
        grid.allowsEmptySelection = true
        grid.backgroundColors = [.clear]
        grid.register(Item.self, forItemWithIdentifier: Item.id)
        grid.dataSource = context.coordinator
        grid.delegate = context.coordinator
        grid.setDraggingSourceOperationMask(.copy, forLocal: true)
        grid.setAccessibilityLabel("Lưới instance")
        grid.opened = { [store] in store.open($0) }
        let menu = NSMenu()
        menu.delegate = context.coordinator.batchMenu
        grid.menu = menu
        context.coordinator.grid = grid
        interface.list = grid

        let scroll = NSScrollView()
        scroll.documentView = grid
        scroll.hasVerticalScroller = true
        scroll.autohidesScrollers = true
        scroll.drawsBackground = false
        return scroll
    }

    func updateNSView(_ view: NSScrollView, context: Context) { context.coordinator.show(rows, apps, selection) }

    /// Lines of cards that fill the width.
    final class Cards: NSCollectionViewFlowLayout {
        /// The width the cards were last shared out over.
        private var across: CGFloat = 0

        /// The clip's width: the grid's own is still the old one while the window is resized.
        private var clip: CGFloat { collectionView?.enclosingScrollView?.contentView.bounds.width ?? 0 }

        override func prepare() {
            across = clip
            let width = CardGrid(across: across - sectionInset.left - sectionInset.right, smallest: 180, spacing: minimumInteritemSpacing).width
            if itemSize.width != width { itemSize = NSSize(width: width, height: 248) }
            super.prepare()
        }

        override func shouldInvalidateLayout(forBoundsChange new: NSRect) -> Bool { clip != across }

        override func invalidationContext(forBoundsChange new: NSRect) -> NSCollectionViewLayoutInvalidationContext {
            let context = super.invalidationContext(forBoundsChange: new)
            // Or it keeps the places of the cards at their old width.
            (context as? NSCollectionViewFlowLayoutInvalidationContext)?.invalidateFlowLayoutDelegateMetrics = true
            return context
        }
    }

    @MainActor final class Coordinator: NSObject, NSCollectionViewDataSource, NSCollectionViewDelegate {
        let store: Store, batchMenu: BatchMenu
        weak var grid: NSCollectionView?
        private var rows: [Instance] = []
        private var apps: [String: AppInfo] = [:]

        init(_ store: Store, _ interface: Interface) {
            self.store = store
            batchMenu = BatchMenu(store, interface)
        }

        func show(_ new: [Instance], _ apps: [String: AppInfo], _ selection: Set<String>) {
            guard let grid else { return }
            let old = rows
            rows = new
            let renamed = apps != self.apps
            self.apps = apps
            if old.count == new.count && zip(old, new).allSatisfy({ $0.id == $1.id }) {
                // Set in place: reloading an item would drop its selection.
                for path in grid.indexPathsForVisibleItems()
                where renamed || old[path.item] != new[path.item] || new[path.item].state == .queued {
                    (grid.item(at: path) as? Item)?.show(new[path.item], store)
                }
            } else {
                grid.reloadData()
            }
            let wanted = Set(new.indices.filter { selection.contains(new[$0].id) }.map { IndexPath(item: $0, section: 0) })
            if wanted != grid.selectionIndexPaths {
                grid.selectionIndexPaths = wanted
                if let first = wanted.min(), grid.indexPathsForVisibleItems().isDisjoint(with: wanted) {
                    DispatchQueue.main.async { grid.scrollToItems(at: [first], scrollPosition: .top) }
                }
            }
        }

        func collectionView(_ grid: NSCollectionView, numberOfItemsInSection section: Int) -> Int { rows.count }

        func collectionView(_ grid: NSCollectionView, itemForRepresentedObjectAt path: IndexPath) -> NSCollectionViewItem {
            let item = grid.makeItem(withIdentifier: Item.id, for: path)
            if let item = item as? Item, let i = rows[safe: path.item] { item.show(i, store) }
            return item
        }

        func collectionView(_ grid: NSCollectionView, didSelectItemsAt paths: Set<IndexPath>) { report() }
        func collectionView(_ grid: NSCollectionView, didDeselectItemsAt paths: Set<IndexPath>) { report() }

        func collectionView(_ grid: NSCollectionView, pasteboardWriterForItemAt path: IndexPath) -> NSPasteboardWriting? {
            rows[safe: path.item].map { DragItem.text($0.id) as NSString }
        }

        private func report() {
            guard let grid else { return }
            store.selection = Set(grid.selectionIndexPaths.compactMap { rows[safe: $0.item]?.id })
        }
    }

    final class Grid: NSCollectionView {
        var opened: (String) -> Void = { _ in }

        override func mouseDown(with event: NSEvent) {
            super.mouseDown(with: event)
            if event.clickCount == 2, let path = indexPathForItem(at: convert(event.locationInWindow, from: nil)),
               let id = (item(at: path) as? Item)?.instanceID { opened(id) }
        }

        override func menu(for event: NSEvent) -> NSMenu? {
            guard let path = indexPathForItem(at: convert(event.locationInWindow, from: nil)) else { return nil }
            if !selectionIndexPaths.contains(path) {
                selectionIndexPaths = [path]
                delegate?.collectionView?(self, didSelectItemsAt: [path])
            }
            return menu
        }
    }

    final class Item: NSCollectionViewItem {
        static let id = NSUserInterfaceItemIdentifier("card")
        private(set) var instanceID: String?

        override func loadView() { view = Card() }

        override var isSelected: Bool { didSet { (view as? Card)?.isSelected = isSelected } }

        func show(_ i: Instance, _ store: Store) {
            instanceID = i.id
            guard let card = view as? Card else { return }
            let app = store.catalog.apps[i.appID], device = store.catalog.devices[i.deviceID]
            card.content = Card.Content(
                name: i.name, device: store.deviceName(i.deviceID), state: i.mark, detail: store.stateDetail(i), proxy: store.proxyName(i),
                symbol: app?.symbol ?? "app",
                aspect: device.map { CGFloat($0.width) / CGFloat($0.height) } ?? 0.46, isFold: device?.form == .fold)
        }
    }

    final class Card: NSView {
        struct Content: Equatable {
            var name = "", device = "", state = RunState.stopped, detail = "", proxy = ""
            var symbol = "", aspect: CGFloat = 0.5, isFold = false
        }

        var content = Content() {
            didSet {
                guard content != oldValue else { return }
                needsDisplay = true
                setAccessibilityLabel("\(content.name), \(content.state.title) \(content.detail), \(content.device), \(content.proxy)")
            }
        }
        var isSelected = false { didSet { if isSelected != oldValue { needsDisplay = true } } }

        override func setFrameSize(_ size: NSSize) {
            if size != frame.size { needsDisplay = true }
            super.setFrameSize(size)
        }

        override init(frame: NSRect) {
            super.init(frame: frame)
            wantsLayer = true
            layerContentsRedrawPolicy = .onSetNeedsDisplay
            // Without it every card on screen is drawn again for each strip a scroll uncovers (the default since macOS 14).
            clipsToBounds = true
            setAccessibilityElement(true)
            setAccessibilityRole(.cell)
        }

        required init?(coder: NSCoder) { fatalError("not used") }

        override var isFlipped: Bool { true }

        override func draw(_ dirty: NSRect) {
            let box = NSBezierPath(roundedRect: bounds.insetBy(dx: 1, dy: 1), xRadius: 12, yRadius: 12)
            (isSelected ? NSColor.controlAccentColor.withAlphaComponent(0.18) : NSColor.labelColor.withAlphaComponent(0.045)).setFill()
            box.fill()
            if isSelected {
                NSColor.controlAccentColor.setStroke()
                box.lineWidth = 2
                box.stroke()
            }

            // The device's outline, in its proportions.
            let area = NSRect(x: 14, y: 16, width: bounds.width - 28, height: 132)
            let size = content.aspect > area.width / area.height
                ? NSSize(width: area.width, height: area.width / content.aspect)
                : NSSize(width: area.height * content.aspect, height: area.height)
            let device = NSRect(x: area.midX - size.width / 2, y: area.midY - size.height / 2, width: size.width, height: size.height)
            let live = content.state == .running
            let outline = NSBezierPath(roundedRect: device, xRadius: 10, yRadius: 10)
            (live ? Style.liveScreen : NSColor.black.withAlphaComponent(0.28)).setFill()
            outline.fill()
            NSColor.white.withAlphaComponent(live ? 0.42 : 0.2).setStroke()
            outline.lineWidth = 1
            outline.stroke()
            if content.isFold {
                NSColor.white.withAlphaComponent(0.12).setFill()
                NSRect(x: device.midX - 0.5, y: device.minY + 1, width: 1, height: device.height - 2).fill()
            }
            if let icon = Style.icon(content.symbol) {
                icon.draw(in: NSRect(x: device.midX - 20, y: device.midY - 20, width: 40, height: 40), from: .zero,
                          operation: .sourceOver, fraction: live ? 1 : 0.5, respectFlipped: true, hints: nil)
            } else {
                symbol(content.symbol, 26, live ? .labelColor : .tertiaryLabelColor, center: NSPoint(x: device.midX, y: device.midY))
            }

            let inner = bounds.width - 28, proxy = content.proxy.isEmpty ? 0 : inner * 0.4
            text(content.name, .systemFont(ofSize: 14, weight: .medium), .labelColor, NSRect(x: 14, y: 161, width: inner, height: 19))
            text(content.device, .systemFont(ofSize: 13), .secondaryLabelColor, NSRect(x: 14, y: 181, width: inner - proxy, height: 18))
            text(content.proxy, .systemFont(ofSize: 13), .secondaryLabelColor,
                 NSRect(x: bounds.width - 14 - proxy, y: 181, width: proxy, height: 18), .right)
            symbol(content.state.symbol, 11, content.state.color, center: NSPoint(x: 20, y: 214))
            // Two lines: some causes are that long.
            text(content.detail, .systemFont(ofSize: 13), content.state == .failed ? .systemRed : .secondaryLabelColor,
                 NSRect(x: 33, y: 205, width: bounds.width - 47, height: 34), wraps: true)
        }

        private func text(_ s: String, _ font: NSFont, _ color: NSColor, _ box: NSRect, _ align: NSTextAlignment = .left,
                          wraps: Bool = false) {
            let style = NSMutableParagraphStyle()
            style.alignment = align
            style.lineBreakMode = wraps ? .byWordWrapping : .byTruncatingMiddle
            NSAttributedString(string: s, attributes: [.font: font, .foregroundColor: color, .paragraphStyle: style])
                .draw(with: box, options: [.usesLineFragmentOrigin, .truncatesLastVisibleLine])
        }

        private static var symbols: [String: NSImage] = [:]

        private func symbol(_ name: String, _ size: CGFloat, _ color: NSColor, center: NSPoint) {
            let key = "\(name) \(size) \(color)"
            guard let image = Self.symbols[key] ?? NSImage(systemSymbolName: name, accessibilityDescription: nil)?
                .withSymbolConfiguration(.init(pointSize: size, weight: .regular).applying(.init(paletteColors: [color]))) else { return }
            Self.symbols[key] = image
            image.draw(in: NSRect(x: center.x - image.size.width / 2, y: center.y - image.size.height / 2,
                                  width: image.size.width, height: image.size.height),
                       from: .zero, operation: .sourceOver, fraction: 1, respectFlipped: true, hints: nil)
        }
    }
}
