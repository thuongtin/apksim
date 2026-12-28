import Foundation
import Testing
@testable import ManagerCore

@Suite struct RowsTests {
    /// As `apksim instance list --json` answered.
    static func row(_ state: String, _ more: String = "") -> String {
        #"""
        {"tags": ["a"], "note": "x\ny", "name": "Mau 1", "identity": {"androidID": "08212b8185048c32", "locale": "vi-VN",
        "serial": "P58CF1T60I7", "timezone": null}, "created": 1797919583, "proxy": {"host": "px.example", "port": 1080,
        "scheme": "socks5"}, "app": {"apk": "/a/app-debug.apk", "package": "dev.example.shop"}, "device": "galaxy-a56",
        "category": null, "id": "i6e93b9331c", "slot": "i6e93b9331c", "state": "\#(state)", "pid": 71, "port": 7001,
        "firstFrameMs": 357, "exit": null, "log": "/h/log", "data": "/h/data", "blocked": "proxy", "opened": 1797919590\#(more)}
        """#
    }

    func row(_ json: String) throws -> Row { try JSONDecoder().decode(Row.self, from: Data(json.utf8)) }

    @Test func aRowIsAnInstance() throws {
        let i = Instance(try row(Self.row("running", #", "new": 1"#)))
        #expect(i.id == "i6e93b9331c")
        #expect(i.state == .running)
        #expect(i.appID == "dev.example.shop")
        #expect(i.identity == Identity(serial: "P58CF1T60I7", androidID: "08212b8185048c32", locale: "vi-VN"))
        #expect(i.proxy?.name == "px.example:1080")
        #expect(i.blocked && !i.canOpen)
        #expect((i.pid, i.controlPort, i.firstFrameMs) == (71, 7001, 357))
        #expect(i.created == Date(timeIntervalSince1970: 1_797_919_583))
        #expect(i.categoryID == nil)
        #expect(i.fault == nil)
    }

    /// The path is that of a copy which others with the same APK share, so its name may be another's.
    @Test func theAPKHasTheNameItsOwnFileHad() throws {
        let kept = #""app": {"apk": "/h/.apks/0/one.apk", "file": "bản của tôi.apk", "package": "dev.example.shop"}"#
        let i = Instance(try row(Self.row("stopped").replacing(#""app": {"apk": "/a/app-debug.apk", "package": "dev.example.shop"}"#, with: kept)))
        #expect((i.apk, i.apkName) == ("/h/.apks/0/one.apk", "bản của tôi.apk"))
        #expect(Instance(try row(Self.row("stopped"))).apkName == "app-debug.apk")  // an apksim that does not say
        let none = kept.replacing(#""bản của tôi.apk""#, with: "null")
        #expect(Instance(try row(Self.row("stopped").replacing(#""app": {"apk": "/a/app-debug.apk", "package": "dev.example.shop"}"#, with: none))).apkName == "one.apk")
    }

    @Test func adbIsAsApksimSays() throws {
        var i = Instance(try row(Self.row("running", #", "adb": true, "adbSerial": "emulator-5584""#)))
        #expect((i.adb, i.adbSerial, i.needsConnect) == (true, "emulator-5584", false))
        i.labels = Labels(name: "b")
        #expect(i.adb == true)
        i.labels.adb = false
        #expect(i.adb == false)
        #expect(Instance(try row(Self.row("running", #", "adb": true, "adbSerial": "localhost:50123""#))).needsConnect)
        // An apksim from before the switch says neither, and is not sent an option it does not know.
        i = Instance(try row(Self.row("running")))
        #expect((i.adb, i.adbSerial) == (nil, nil))
        #expect(!i.labels.arguments.contains { $0.hasPrefix("--adb") })
    }

    /// As `apksim instance list --json` answered for an Android emulator.
    static func emulator(_ state: String, stage: String = "null", exit: String = "null", backup: String = "null",
                         refusal: String = "null") -> String {
        #"""
        {"tags": [], "note": "", "name": "E", "identity": {"androidID": null, "locale": null, "serial": null, "timezone": null},
        "created": 1797919583, "proxy": null, "app": {"apk": "/a/a.apk", "package": "dev.example.shop"}, "device": "galaxy-a56",
        "category": null, "id": "i6e93b9331c", "slot": "i6e93b9331c", "kind": "emulator", "adb": true, "state": "\#(state)",
        "stage": \#(stage), "refusal": \#(refusal), "pid": 71, "port": null, "adbSerial": "emulator-5680", "firstFrameMs": null, "exit": \#(exit),
        "log": "/h/log", "data": "/h/avd", "blocked": null, "windowed": false, "backup": \#(backup), "opened": null}
        """#
    }

    @Test func anAndroidEmulator() throws {
        var i = Instance(try row(Self.emulator("opening", stage: #""booting""#)))
        #expect((i.isEmulator, i.state, i.stage, i.windowed) == (true, .starting, .booting, false))
        #expect((i.deviceID, i.adbSerial, i.controlPort) == (DeviceProfile.emulator.id, "emulator-5680", nil))
        #expect(!i.canBackUp && i.canStop)
        i = Instance(try row(Self.emulator("stopped", backup: "1797919600")))
        #expect(i.canBackUp && i.canRestore && i.canOpen)
        i = Instance(try row(Self.emulator("stopped")))
        #expect(i.canBackUp && !i.canRestore)
        // Android is on and the app is not: it can be stopped, not opened again.
        i = Instance(try row(Self.emulator("running", stage: #""unopened""#)))
        #expect((i.state, i.stage, i.canStop, i.canOpen) == (.running, .unopened, true, false))
        #expect(i.fault == nil)
        // So it is when Android did not take the APK, and the row says why.
        for (why, words) in [("INSTALL_FAILED_UPDATE_INCOMPATIBLE: x", "khóa khác"), ("INSTALL_FAILED_VERSION_DOWNGRADE", "mới hơn"),
                             ("INSTALL_FAILED_TEST_ONLY", "testOnly"), ("no answer", "chưa được cài")] {
            i = Instance(try row(Self.emulator("running", stage: #""refused""#, refusal: "\"\(why)\"")))
            #expect((i.state, i.stage, i.canStop, i.canOpen) == (.running, .refused, true, false))
            #expect(i.fault?.detail == why && i.fault?.explanation.contains(words) == true)
        }
        // One whose APK is lost opens again with another, whoever says so.
        for code in ["no-apk", "other-app"] { #expect(Fault(code: code, why: "x")?.needsAPK == true) }
        #expect(Fault(code: "no-image", why: "x")?.needsAPK == false && Fault(code: "no-space", why: "x") == nil)
        // While its device is copied nothing else may touch it.
        i = Instance(try row(Self.emulator("stopped", stage: #""backup""#, backup: "1797919600")))
        #expect(!i.canOpen && !i.canDelete && !i.canBackUp && !i.canRestore)
        i = Instance(try row(Self.emulator("failed", exit: #"{"code": 1, "reason": "no disk"}"#)))
        #expect((i.fault?.title, i.fault?.detail) == ("Máy ảo Android dừng vì lỗi", "no disk"))
        // The others are as they were.
        i = Instance(try row(Self.row("stopped")))
        i.blocked = false   // the fixture row has a proxy
        #expect(!i.isEmulator && i.canBackUp && !i.canRestore && i.deviceID == "galaxy-a56")
        // An app's data in apksim is backed up as well.
        i = Instance(try row(Self.row("stopped", #", "backup": 1797919600"#)))
        i.blocked = false
        #expect(!i.isEmulator && i.canBackUp && i.canRestore && i.backup == Date(timeIntervalSince1970: 1_797_919_600))
        #expect(!Instance(try row(Self.row("running"))).canBackUp)
        #expect(i.backupNote.contains("instance") && !i.backupNote.contains("máy ảo"))
        #expect(Instance(try row(Self.row("running"))).backupNote == "Dừng instance trước khi sao lưu hoặc khôi phục.")
        // While its data is copied the row says so, and nothing may be done with it.
        for (word, title) in [("backup", "Đang sao lưu"), ("restore", "Đang khôi phục")] {
            var copy = Instance(try row(Self.row("stopped", #", "backup": 1797919600, "stage": "\#(word)""#)))
            copy.blocked = false
            #expect(!copy.isEmulator && copy.state == .stopped && copy.stage?.title == title)
            #expect(!copy.canOpen && !copy.canStop && !copy.canDelete && !copy.canBackUp && !copy.canRestore)
        }
        // One with a proxy is not opened or backed up, and a backup it has can be put back.
        i.blocked = true
        #expect(!i.canBackUp && i.canRestore && i.backupNote.contains("proxy"))
        i.broken = true
        #expect(!i.canBackUp && !i.canRestore && i.backupNote.hasPrefix("Không đọc được"))
    }

    @Test func aRefusalWithANameHasItsOwnWords() throws {
        let said = #"[{"id": "i1", "ok": false, "error": "2 are open", "code": "limit"}, {"id": "i2", "ok": false, "error": "x", "code": "new"}]"#
        let outcomes = try JSONDecoder().decode([Outcome].self, from: Data(said.utf8))
        let proxied = try JSONDecoder().decode([Outcome].self, from: Data(#"[{"id": "i1", "ok": true, "error": null, "browserProxy": true}]"#.utf8))
        #expect(proxied.map(\.browserProxy) == [true] && outcomes.map(\.browserProxy) == [nil, nil])
        let faults = outcomes.map { Refusal($0.error!, code: $0.code, opened: nil).fault }
        #expect(faults.map(\.title) == ["Đã đủ 2 máy ảo Android", "Không mở được"])
        #expect(faults.map(\.detail) == ["2 are open", "x"])
    }

    @Test func everyStateIsKnown() throws {
        for (theirs, ours) in [("opening", RunState.starting), ("running", .running), ("stopping", .stopping),
                               ("stopped", .stopped), ("failed", .failed)] {
            #expect(Instance(try row(Self.row(theirs))).state == ours)
        }
    }

    @Test func aFailureSaysWhy() throws {
        let text = Self.row("failed").replacingOccurrences(of: #""exit": null"#, with: #""exit": {"code": 10, "reason": "boom"}"#)
        let fault = try #require(Instance(try row(text)).fault)
        #expect(fault.title == "App dừng đột ngột")
        #expect(fault.detail == "boom")
        let titles = [1, 2, 10, 11, 12, 124, 137, 143, 7].map { Fault(exitCode: $0, reason: nil).title } + [Fault(exitCode: nil, reason: "").title]
        #expect(Set(titles).count == titles.count)
        // 134 is a native crash when apksim says so, and else what a warm launch's client says of a killed process.
        #expect(Fault(exitCode: 134, reason: "native crash: SIGSEGV in libx.so").title == "Lỗi thư viện native")
        #expect(Fault(exitCode: 134, reason: "").title == Fault(exitCode: 137, reason: nil).title)
    }

    @Test func aBrokenOneIsShownAndCannotBeUsed() throws {
        let i = Instance(try row(#"{"id": "i00000000ff", "state": "broken", "error": "instance.json cannot be read"}"#))
        #expect(i.broken && i.state == .failed && i.fault?.detail == "instance.json cannot be read")
        #expect(!i.canOpen && !i.canStop && !i.canDelete)
    }

    @Test func aRowThatCannotBeReadLeavesTheOthers() throws {
        let odd = Self.row("running").replacingOccurrences(of: #""pid": 71"#, with: #""pid": "x""#)
        let json = #"{"event": "snapshot", "at": 1, "instances": [\#(odd), \#(Self.row("stopped"))]}"#
        guard case .snapshot(let rows) = try JSONDecoder().decode(Event.self, from: Data(json.utf8))
        else { Testing.Issue.record("not a snapshot"); return }
        #expect(rows.map(\.state) == ["broken", "stopped"])
        #expect(Instance(rows[0]).broken && rows[0].error?.isEmpty == false)
    }

    @Test func aRefusalIsShownUntilTheInstanceOpens() throws {
        var i = Instance(try row(Self.row("failed")))
        let refusal = Refusal("its APK is gone", opened: i.lastOpened)
        #expect(refusal.fault.detail == "its APK is gone")
        #expect(refusal.covers(i))  // it had failed before, and was refused now
        i.lastOpened = i.lastOpened?.addingTimeInterval(60)
        #expect(!refusal.covers(i))  // it opened after all, and has a reason of its own
        i.state = .stopped
        #expect(refusal.covers(i))
        i.state = .running
        #expect(!refusal.covers(i))
    }

    @Test func rowsSurviveARoundTrip() throws {
        for r in SampleData.rows(count: 40) + [Row(id: "i1", state: "broken", error: "x")] {
            #expect(try JSONDecoder().decode(Row.self, from: JSONEncoder().encode(r)) == r)
        }
    }

    @Test func events() throws {
        func event(_ json: String) throws -> Event { try JSONDecoder().decode(Event.self, from: Data(json.utf8)) }
        guard case .snapshot(let rows) = try event(#"{"event": "snapshot", "at": 1, "instances": [\#(Self.row("stopped"))]}"#)
        else { Testing.Issue.record("not a snapshot"); return }
        #expect(rows.count == 1)
        guard case .changed(let r) = try event(#"{"event": "changed", "at": 1, "instance": \#(Self.row("opening"))}"#)
        else { Testing.Issue.record("not a change"); return }
        #expect(r.state == "opening")
        guard case .stats(let s) = try event(#"{"event": "stats", "at": 1, "instances": {"i1": {"memoryMB": 123, "cpuMs": 9}}}"#)
        else { Testing.Issue.record("not stats"); return }
        #expect(s["i1"]?.memoryMB == 123)
        guard case .deleted("i1") = try event(#"{"event": "deleted", "at": 1, "id": "i1"}"#) else { Testing.Issue.record("not a delete"); return }
        guard case .other = try event(#"{"event": "later", "at": 1}"#) else { Testing.Issue.record("a new kind must not fail"); return }
    }

    @Test func labelsAsOptions() {
        #expect(Labels(name: "-a", category: nil, tags: ["x", "-y"], note: "").arguments
                == ["--name=-a", "--category=", "--note=", "--tag=x", "--tag=-y"])
        #expect(Labels(name: "a", category: "c", note: "n").arguments.last == "--no-tags")
        #expect(Labels(name: "a", adb: false).arguments.last == "--adb=off")
        #expect(Labels(name: "a", adb: true).arguments.last == "--adb=on")
        #expect("  a\nb\t ".label(40) == "a b")
        #expect("\u{A0}a\u{2009}b\u{200B}\u{FEFF}\u{E000}\u{AD}".label(40) == "a b")
        #expect("👩\u{200D}💻".label(40) == "👩\u{200D}💻")
        #expect("a\r\n\tb\u{2029}c\u{7}\u{A0}d".printable(lines: true) == "a\n\tb\nc d")
        #expect(String(repeating: "x", count: 50).label(40).count == 40)
        #expect("ab cd".label(3) == "ab")  // no space where it is cut

    }
}
