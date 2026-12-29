import Foundation

/// Finding the `apksim` command this app drives.
public enum Launcher {
    /// Where it can be, best first. `app` is this app's bundle: one built in a checkout finds that checkout's apksim.
    public static func candidates(argument: String?, saved: String?, app: URL) -> [String] {
        let checkout = app.deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
        return [argument, saved].compactMap { $0 }
            + [checkout.appending(path: "apksim").path, "/opt/homebrew/bin/apksim", "/usr/local/bin/apksim"]
    }

    /// The first one that is an apksim; what was asked for on the command line is not passed over for another.
    public static func find(argument: String?, saved: String?, app: URL,
                            usable: (String) -> Bool = { isUsable($0) }) -> String? {
        if let argument { return usable(argument) ? argument : nil }
        return candidates(argument: nil, saved: saved, app: app).first(where: usable)
    }

    public static func isUsable(_ path: String) -> Bool {
        var folder: ObjCBool = false
        return FileManager.default.fileExists(atPath: path, isDirectory: &folder) && !folder.boolValue
            && FileManager.default.isExecutableFile(atPath: path)
    }

    /// apksim's words with the commands in them made to run in Terminal as they are: with the apksim in use, since not
    /// every install puts one on the PATH.
    public static func runnable(_ text: String, by launcher: String) -> String {
        var word = URL(filePath: launcher).path
        if word.wholeMatch(of: #/[A-Za-z0-9_.\/+@-]+/#) == nil { word = "'" + word.replacing("'", with: "'\\''") + "'" }
        return text.replacing("`apksim instance ", with: "`\(word) instance ")
    }

    /// An app started from the Finder has a short PATH, without Homebrew's java and python3.
    public static func environment(_ base: [String: String]) -> [String: String] {
        var out = base
        let path = (base["PATH"] ?? "/usr/bin:/bin:/usr/sbin:/sbin").split(separator: ":").map(String.init)
        out["PATH"] = (path + ["/opt/homebrew/bin", "/usr/local/bin"].filter { !path.contains($0) }).joined(separator: ":")
        return out
    }
}
