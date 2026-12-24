import AppKit
import ManagerCore

/// Quitting, which is asked about while others are still being added: what has not begun would be lost without a word. The
/// adding goes on behind the box, which counts down with it (a SwiftUI alert keeps the number it was made with) and goes
/// when nothing is left. Staying changes nothing.
@MainActor final class Leaving: NSObject {
    private let store: Store, interface: Interface
    /// Somebody has said to quit all the same, or the system has.
    private var isSure = false
    private var box: NSAlert?
    private weak var window: NSWindow?
    /// What the window's close button does by itself.
    private var closing: (target: AnyObject?, action: Selector?)

    init(_ store: Store, _ interface: Interface) {
        (self.store, self.interface) = (store, interface)
    }

    /// Closing the window quits the app. Its button is the one way to: there is no menu item for it.
    func watch(_ windows: [NSWindow]) {
        NSAppleEventManager.shared().setEventHandler(self, andSelector: #selector(quitEvent), forEventClass: kCoreEventClass,
                                                     andEventID: kAEQuitApplication)
        guard let button = windows.lazy.compactMap({ $0.standardWindowButton(.closeButton) }).first else { return }
        window = button.window
        closing = (button.target, button.action)
        (button.target, button.action) = (self, #selector(close))
    }

    /// Quitting now would lose something nobody has been asked about.
    var loses: Bool { store.adder.left > 0 && !isSure }

    /// Whether quitting has to wait for an answer, which this asks for.
    func asks() -> Bool {
        guard loses, let window else { return false }
        if box == nil { ask(over: window) }
        return true
    }

    /// Without asking, and whatever is open: AppKit does not quit an app that shows a sheet unless the sheet lets it.
    private func quit() {
        isSure = true
        NSApp.windows.forEach { $0.preventsApplicationTerminationWhenModal = false }
        NSApp.terminate(nil)
    }

    // MARK: Ways to quit

    @objc private func close(_ button: NSButton) {
        guard !asks(), let action = closing.action else { return }
        NSApp.sendAction(action, to: closing.target, from: button)
    }

    /// What the Dock, a script, or a log out sends.
    @objc private func quitEvent(_ event: NSAppleEventDescriptor, _ reply: NSAppleEventDescriptor) {
        if Self.isBySystem(event) { quit() } else { NSApp.terminate(nil) }
        // Still here, so it was not to be.
        if reply.descriptorType != typeNull {
            reply.setParam(NSAppleEventDescriptor(int32: Int32(userCanceledErr)), forKeyword: keyErrorNumber)
        }
    }

    /// Logging out, restarting and shutting down say why they quit an app. They are not asked back: a box nobody answers
    /// would hold them up until they give up.
    static func isBySystem(_ event: NSAppleEventDescriptor) -> Bool {
        (event.attributeDescriptor(forKeyword: kAEQuitReason) ?? event.paramDescriptor(forKeyword: kAEQuitReason)) != nil
    }

    // MARK: The box

    private func ask(over window: NSWindow) {
        let box = NSAlert()
        box.informativeText = "Những app đã thêm được giữ lại. Những app còn lại phải thêm lại từ đầu."
        let quits = box.addButton(withTitle: "Thoát")
        quits.hasDestructiveAction = true
        quits.keyEquivalent = ""  // Return does not lose anything
        box.addButton(withTitle: "Ở lại").keyEquivalent = "\u{1b}"
        self.box = box
        interface.isLeaving = true
        count()
        window.deminiaturize(nil)
        if !Options.behind { NSApp.activate() }
        box.beginSheetModal(for: window) { [self] answer in
            self.box = nil
            interface.isLeaving = false
            if answer == .alertFirstButtonReturn { quit() }
        }
    }

    private func count() {
        guard let box else { return }
        let left = withObservationTracking { store.adder.left } onChange: { Task { @MainActor in self.count() } }
        if left > 0 {
            box.messageText = "Thoát khi còn \(left) app chưa thêm?"
        } else {
            window?.endSheet(box.window)
        }
    }
}
