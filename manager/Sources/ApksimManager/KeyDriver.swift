import AppKit

/// `--keys PATH`: works the app from the keyboard without giving it the user's focus, for checks and screenshots.
/// PATH is a named pipe; each line is `type TEXT` or `key NAME` (`down`, `return`, `cmd+shift+n`, ...). The events go
/// straight to this app's own window, so they take the same path as real keys and no other app sees them.
@MainActor enum KeyDriver {
    private static let named: [String: (UInt16, String)] = [
        "return": (36, "\r"), "tab": (48, "\t"), "space": (49, " "), "delete": (51, "\u{7f}"), "escape": (53, "\u{1b}"),
        "left": (123, "\u{f702}"), "right": (124, "\u{f703}"), "down": (125, "\u{f701}"), "up": (126, "\u{f700}"),
    ]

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
        guard parts.count == 2 else { return }
        if parts[0] == "type" {
            for character in parts[1] { await send(0, String(character), []) }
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

    private static func send(_ code: UInt16, _ characters: String, _ flags: NSEvent.ModifierFlags) async {
        guard let main = NSApp.windows.first(where: { $0.isVisible && $0.sheetParent == nil && $0.contentView != nil }) else { return }
        let window = main.attachedSheet ?? main
        guard let event = NSEvent.keyEvent(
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
        try? await Task.sleep(for: .milliseconds(30))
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
