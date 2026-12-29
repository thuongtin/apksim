import Foundation
import ManagerCore
import Testing
@testable import ApksimManager

/// apksim is not on the PATH for every install, so the command a delete asks for must be the apksim in use.
@MainActor struct DeleteCommandTests {
    @Test(arguments: ["apksim", "My Apps' $HOME/apksim"])
    func theCommandOfARefusedDeleteRunsAsItIsShown(_ name: String) async throws {
        let folder = FileManager.default.temporaryDirectory.appending(path: "delete-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: folder) }
        let launcher = folder.appending(path: name)
        try FileManager.default.createDirectory(at: launcher.deletingLastPathComponent(), withIntermediateDirectories: true)
        try #"""
            #!/bin/sh
            case "$*" in
            *--json) cat <<'JSON'
            [{"id":"i6e93b9331c","ok":false,"error":"not all deleted. These could not be removed:\n  /x/a: it is locked\nUnlock them (Finder's Get Info > Locked), then run `apksim instance delete i6e93b9331c --yes` again."}]
            JSON
            ;;
            *) echo "ran $*" ;;
            esac
            """#.write(to: launcher, atomically: true, encoding: .utf8)
        try FileManager.default.setAttributes([.posixPermissions: 0o755], ofItemAtPath: launcher.path)

        let outcome = try #require(try await ApksimBackend(launcher: launcher.path).delete(["i6e93b9331c"]).first)
        let said = CoreWords.said(try #require(outcome.error), of: outcome.id)
        let command = try #require(said.split(separator: "`").last).description

        let shell = Process(), out = Pipe()
        shell.executableURL = URL(filePath: "/bin/zsh")
        shell.arguments = ["-f", "-c", command]
        shell.currentDirectoryURL = URL(filePath: "/")
        shell.environment = ["PATH": "/usr/bin:/bin", "HOME": folder.path]
        shell.standardOutput = out
        try shell.run()
        let ran = String(decoding: out.fileHandleForReading.readDataToEndOfFile(), as: UTF8.self)
        shell.waitUntilExit()
        #expect(ran == "ran instance delete i6e93b9331c --yes\n", "\(said)")
    }
}
