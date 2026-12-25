import AppKit

/// `--keys PATH`: works the app from the keyboard without giving it the user's focus, for checks and screenshots.
/// PATH is a named pipe; each line is `type TEXT`, `key NAME` (`down`, `return`, `cmd+shift+n`, ...), `over PATH PATH...`,
/// files dragged to the middle of the window and held there, `leave`, which takes them away again, `drop PATH PATH...`,
/// which lets them go there, or `size WIDTHxHEIGHT`, the window's in points. The events go straight to this app's own
/// window, so they take the same path as real ones and no other app sees them.
@MainActor enum KeyDriver {
    private static let named: [String: (UInt16, String)] = [
        "return": (36, "\r"), "tab": (48, "\t"), "space": (49, " "), "delete": (51, "\u{7f}"), "escape": (53, "\u{1b}"),
        "left": (123, "\u{f702}"), "right": (124, "\u{f703}"), "down": (125, "\u{f701}"), "up": (126, "\u{f700}"),
    ]

    /// The files held over the window, and the view they are over.
    private static var held: (NSView, Drag)?

    /// The key being sent and where to. For a real one these are the app's current event and key window.
    private(set) static var pressed: (NSEvent?, NSWindow?)?

    static func listen(_ path: String) {
        Task.detached {
            while let pipe = FileHandle(forReadingAtPath: path) {  // waits for a writer; one connection per command
                let text = String(decoding: pipe.readDataToEndOfFile(), as: UTF8.self)
                try? pipe.close()
                for line in text.split(separator: "\n") { await run(String(line)) }
            }
        }
    }

    private static func run(_ line: String) async {
        let parts = line.split(separator: " ", maxSplits: 1).map(String.init)
        if parts == ["leave"] { return leave() }
        guard parts.count == 2 else { return }
        if parts[0] == "type" {
            for character in parts[1] { await send(0, String(character), []) }
        } else if parts[0] == "over" || parts[0] == "drop" {
            hold(parts[1].split(separator: #/ (?=/)/#).map { URL(filePath: String($0)) })
            if parts[0] == "drop" { letGo() }
        } else if parts[0] == "size" {
            resize(parts[1].split(separator: "x").compactMap { Double($0) })
        } else {
            var keys = parts[1].split(separator: "+").map(String.init)
            let name = keys.removeLast()
            var flags: NSEvent.ModifierFlags = []
            if keys.contains("cmd") { flags.insert(.command) }
            if keys.contains("shift") { flags.insert(.shift) }
            if keys.contains("opt") { flags.insert(.option) }
            let (code, characters) = named[name] ?? (0, name)
            if (123...126).contains(code) { flags.formUnion([.function, .numericPad]) }
            await send(code, name == "tab" && flags == .shift ? "\u{19}" : characters, flags)
        }
    }

    private static var front: NSWindow? {
        let main = NSApp.windows.first { $0.isVisible && $0.sheetParent == nil && $0.contentView != nil }
        var front = main
        while let sheet = front?.attachedSheet { front = sheet }  // a question over a sheet
        return front
    }

    /// As dragging its corner would, so it gets no smaller than the window allows.
    private static func resize(_ size: [Double]) {
        guard size.count == 2, var window = front else { return }
        while let parent = window.sheetParent { window = parent }
        var frame = window.frame
        frame.size = NSSize(width: max(size[0], window.minSize.width), height: max(size[1], window.minSize.height))
        window.setFrame(frame, display: true)
    }

    /// Drags files to the window's middle. SwiftUI registers a view of its own for drops, laid over what it covers and
    /// left out of hit tests, so the one that takes the files is looked for among all views there.
    private static func hold(_ files: [URL]) {
        leave()
        guard let window = front, let content = window.contentView else { return }
        let drag = Drag(files, window, NSPoint(x: content.bounds.midX, y: content.bounds.midY))
        func taker(_ view: NSView) -> NSView? {
            for one in view.subviews.reversed() { if let found = taker(one) { return found } }
            return !view.registeredDraggedTypes.isEmpty && view.bounds.contains(view.convert(drag.draggingLocation, from: nil))
                && !view.draggingEntered(drag).isEmpty ? view : nil
        }
        guard let view = taker(content) else {
            return FileHandle.standardError.write(Data("nobody takes \(files.map(\.path))\n".utf8))
        }
        _ = view.draggingUpdated(drag)
        held = (view, drag)
    }

    private static func leave() {
        guard let (view, drag) = held else { return }
        view.draggingExited(drag)
        view.draggingEnded(drag)
        held = nil
    }

    private static func letGo() {
        guard let (view, drag) = held else { return }
        if view.prepareForDragOperation(drag), view.performDragOperation(drag) { view.concludeDragOperation(drag) }
        view.draggingEnded(drag)
        held = nil
    }

    /// From the run loop, as real keys come: Command-Q waits in a loop of its own for the last labels to be saved, which
    /// would never be with the main queue held here.
    private static func send(_ code: UInt16, _ characters: String, _ flags: NSEvent.ModifierFlags) async {
        RunLoop.main.perform(inModes: [.common]) { MainActor.assumeIsolated { deliver(code, characters, flags) } }
        try? await Task.sleep(for: .milliseconds(30))
    }

    private static func deliver(_ code: UInt16, _ characters: String, _ flags: NSEvent.ModifierFlags) {
        guard let window = front, let event = NSEvent.keyEvent(
            with: .keyDown, location: .zero, modifierFlags: flags, timestamp: ProcessInfo.processInfo.systemUptime,
            windowNumber: window.windowNumber, context: nil, characters: characters, charactersIgnoringModifiers: characters,
            isARepeat: false, keyCode: code) else { return }
        pressed = (event, window)
        defer { pressed = nil }
        // A field in an alert passes Return to the default button through `NSApp.currentEvent`, which this event never is.
        if window.className.contains("Alert"), code == 36, window.performKeyEquivalent(with: event) { return }
        if !(flags.contains(.command) && (choose(characters, flags, NSApp.mainMenu, window) || window.performKeyEquivalent(with: event))) {
            window.sendEvent(event)
        }
    }

    /// Chooses the menu item with this shortcut. AppKit looks for an action's target from the key window, and this one is
    /// not key, so the standard items (Select All, Undo) are sent to the window's own responders.
    private static func choose(_ characters: String, _ flags: NSEvent.ModifierFlags, _ menu: NSMenu?, _ window: NSWindow) -> Bool {
        guard let menu else { return false }
        menu.update()
        for (n, item) in menu.items.enumerated() {
            if item.hasSubmenu, choose(characters, flags, item.submenu, window) { return true }
            // The Delete key types U+007F, and menus name it U+0008.
            guard item.keyEquivalent == (characters == "\u{7f}" ? "\u{8}" : characters), item.keyEquivalentModifierMask == flags else { continue }
            if item.target == nil, let action = item.action {
                return window.firstResponder?.tryToPerform(action, with: item) ?? false
            }
            if item.isEnabled { menu.performActionForItem(at: n) }
            return item.isEnabled
        }
        return false
    }
}

/// Files being dragged in from elsewhere.
@MainActor private final class Drag: NSObject, NSDraggingInfo {
    let draggingDestinationWindow: NSWindow?
    let draggingLocation: NSPoint
    let draggingPasteboard: NSPasteboard
    let draggingSourceOperationMask: NSDragOperation = [.copy, .generic]
    /// Xcode 16's AppKit asks for this one outside the main actor, and later ones do not mind.
    nonisolated var draggedImage: NSImage? { nil }
    let draggingSource: Any? = nil
    let draggingSequenceNumber = 1
    let springLoadingHighlight = NSSpringLoadingHighlight.none
    var draggedImageLocation: NSPoint { draggingLocation }
    var draggingFormation = NSDraggingFormation.default
    var animatesToDestination = false
    var numberOfValidItemsForDrop: Int

    init(_ files: [URL], _ window: NSWindow, _ at: NSPoint) {
        (draggingDestinationWindow, draggingLocation) = (window, at)
        // Its own: the user's clipboard is not touched.
        draggingPasteboard = NSPasteboard.withUniqueName()
        numberOfValidItemsForDrop = files.count
        super.init()
        draggingPasteboard.writeObjects(files as [NSURL])
    }

    func slideDraggedImage(to screenPoint: NSPoint) {}
    func enumerateDraggingItems(options: NSDraggingItemEnumerationOptions = [], for view: NSView?, classes: [AnyClass],
                                searchOptions: [NSPasteboard.ReadingOptionKey: Any] = [:],
                                using block: (NSDraggingItem, Int, UnsafeMutablePointer<ObjCBool>) -> Void) {}
    func resetSpringLoading() {}
}
