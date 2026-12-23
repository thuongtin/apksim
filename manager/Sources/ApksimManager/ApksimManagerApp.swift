import AppKit
import ManagerCore
import SwiftUI

/// Launch options:
/// `--apksim PATH` the apksim command to drive, instead of the one found, `--headless-instances` starts instances
/// without a window, `--demo` shows made-up instances and runs nothing (`--count N` of them, default 340; `--stuck`:
/// they stop only by force).
/// For checks: `--behind` opens the window under every other one, `--bench` (with `--demo`) measures filtering and
/// scrolling, prints the result and quits, `--keys PIPE` see `KeyDriver`.
@MainActor enum Options {
    static let arguments = CommandLine.arguments
    static func value(_ name: String) -> String? { arguments.firstIndex(of: name).flatMap { arguments[safe: $0 + 1] } }
    static let count = value("--count").flatMap(Int.init) ?? 340
    static let behind = arguments.contains("--behind")
    static let bench = arguments.contains("--bench")
    static let demo = arguments.contains("--demo") || bench
    static let stuck = arguments.contains("--stuck")
    static let headless = arguments.contains("--headless-instances")
    /// The demo's settings are its own: what is tried there must not show up among real instances.
    /// Everything that reads a setting comes through here, so the earlier ones are there by then. For the demo too: AppKit
    /// saves its window and columns with the app's own, which would then count as set here.
    static let defaults: UserDefaults = {
        EarlierSettings.bring(from: "dev.apksim.manager", to: .standard,
                              named: Bundle.main.bundleIdentifier ?? ProcessInfo.processInfo.processName)
        return demo ? UserDefaults(suiteName: "com.thuongtin.apksim.manager.demo")! : .standard
    }()
}

@MainActor final class AppDelegate: NSObject, NSApplicationDelegate {
    let store: Store, interface = Interface()

    override init() {
        // AppKit takes an option's value for a file to open (the 60 of `--demo --count 60`), and then shows no window.
        UserDefaults.standard.register(defaults: ["NSTreatUnknownArgumentsAsOpen": "NO"])
        store = Store(Options.demo ? DemoBackend(count: Options.count) : Self.apksim())
        super.init()
    }

    static func apksim() -> Backend? {
        Launcher.find(argument: Options.value("--apksim"), saved: Options.defaults.string(forKey: "launcher"),
                      app: Bundle.main.bundleURL).map(ApksimBackend.init(launcher:))
    }

    func applicationWillFinishLaunching(_ note: Notification) {
        // No Dock icon and no menu bar, so nothing can bring it to the front of what somebody is doing.
        if Options.behind { NSApp.setActivationPolicy(.accessory) }
    }

    func applicationDidFinishLaunching(_ note: Notification) {
        NSApp.appearance = NSAppearance(named: .darkAqua)
        if Options.behind { NSApp.windows.forEach { $0.orderBack(nil) } }
        if let pipe = Options.value("--keys") { KeyDriver.listen(pipe) }
        if Options.bench { Task { await Bench.run(store, interface) } }
    }

    func applicationShouldTerminateAfterLastWindowClosed(_ app: NSApplication) -> Bool { true }

    /// Instances go on running. A label just typed is still on its way to apksim, though: it gets there first.
    func applicationShouldTerminate(_ app: NSApplication) -> NSApplication.TerminateReply {
        // Closing the window ends the text field being typed in, which hands its words over.
        app.windows.forEach { $0.makeFirstResponder(nil) }
        Task {
            await Task.yield()
            for _ in 0..<100 where store.isSaving { try? await Task.sleep(for: .milliseconds(100)) }
            app.reply(toApplicationShouldTerminate: true)
        }
        return .terminateLater
    }
}

@main
struct ApksimManagerApp: App {
    @NSApplicationDelegateAdaptor private var delegate: AppDelegate

    private var store: Store { delegate.store }
    private var interface: Interface { delegate.interface }

    var body: some Scene {
        Window("apksim", id: "main") {
            MainView(store: store, interface: interface).frame(minWidth: 1100, minHeight: 640)
        }
        .windowResizability(.contentMinSize)
        .defaultSize(width: 1600, height: 960)
        .commands {
            SidebarCommands()
            CommandGroup(after: .appSettings) {
                Button("Chọn lệnh apksim...") { interface.chooseLauncher(store) }
            }
            CommandGroup(replacing: .newItem) {
                Button("Tạo instance") { interface.creating = true }.keyboardShortcut("n")
                Button("Category mới") { interface.newCategory(store) }.keyboardShortcut("n", modifiers: [.command, .shift])
            }
            CommandGroup(replacing: .saveItem) {}
            CommandGroup(after: .textEditing) {
                Button("Tìm instance") { store.focusSearch += 1 }.keyboardShortcut("f")
                Button("Lưu bộ lọc") { if store.canSaveFilter { interface.namingFilter = true } }.keyboardShortcut("s", modifiers: [.command, .shift])
            }
            CommandGroup(before: .sidebar) {
                Button("Bảng") { interface.viewMode = .table }.keyboardShortcut("1")
                Button("Lưới") { interface.viewMode = .grid }.keyboardShortcut("2")
                Button("Ẩn hoặc hiện chi tiết") { interface.showsDetail.toggle() }.keyboardShortcut("i", modifiers: [.command, .option])
                Divider()
            }
            CommandMenu("Instance") {
                // What is supported is never disabled: SwiftUI brings a menu up to date when it opens, so right after a selection its
                // shortcuts would still be off. `run` does nothing when an action does not apply.
                ForEach(BatchAction.allCases) { action in
                    Button(action.title) { action.run(store.selection, store, interface) }
                        .keyboardShortcut(action.shortcut.map { KeyboardShortcut(KeyEquivalent($0)) })
                        .disabled(!action.isSupported)
                }
            }
        }
    }
}
