import Foundation
import Testing
@testable import ManagerCore

@Suite struct PlanTests {
    func spec(_ change: (inout BatchSpec) -> Void = { _ in }) -> BatchSpec {
        var s = BatchSpec()
        s.appIDs = ["com.example.lotusshop"]
        s.deviceIDs = ["galaxy-s25", "galaxy-a56"]
        s.count = 3
        change(&s)
        return s
    }

    func codes(_ plan: BatchPlan) -> Set<String> { Set((plan.issues + plan.rows.flatMap(\.issues)).map(\.code)) }

    func requests(_ spec: BatchSpec, _ library: Library = Fixture.library) -> [NewInstance] {
        BatchPlan(spec, library).batches(spec, library).flatMap(\.instances)
    }

    @Test func dealsOutDevicesAndNames() {
        let plan = BatchPlan(spec { $0.pattern = "{app} {device} {n:03}" }, Fixture.library)
        #expect(plan.rows.map(\.name) == ["Shop Sen Galaxy S25 001", "Shop Sen Galaxy A56 002", "Shop Sen Galaxy S25 003"])
        #expect(plan.rows.map(\.deviceID) == ["galaxy-s25", "galaxy-a56", "galaxy-s25"])
        #expect(plan.canCreate)
    }

    @Test func requestsAreWhatCreateTakes() throws {
        let s = spec { ($0.count, $0.region, $0.category, $0.tags) = (2, .of("JP"), "Đào tạo", ["mới"]) }
        let requests = self.requests(s)
        #expect(requests.count == 2)
        let json = try #require(JSONSerialization.jsonObject(with: JSONEncoder().encode(requests[0])) as? [String: Any])
        #expect(Set(json.keys) == ["apk", "name", "device", "locale", "timezone", "category", "tags"])
        #expect(json["apk"] as? String == "/Demo/lotusshop.apk")
        #expect(json["locale"] as? String == "ja-JP")
        let quiet = spec { $0.adb = false }
        #expect(self.requests(quiet).allSatisfy { $0.adb == false })
        let plain = spec { $0.region = .of("") }
        let bare = try JSONEncoder().encode(self.requests(plain)[0])
        #expect(!String(decoding: bare, as: UTF8.self).contains("locale"))  // apksim's own default
    }

    @Test func androidEmulatorsHaveNoDeviceRegionOrAdbToChoose() throws {
        let s = spec { ($0.emulator, $0.adb, $0.region, $0.pattern) = (true, false, .of("JP"), "{app} {device} {n}") }
        let plan = BatchPlan(s, Fixture.library), requests = self.requests(s)
        #expect(plan.canCreate)
        #expect(plan.rows.map(\.name).last == "Shop Sen Máy ảo Android 3")
        #expect(requests.count == 3)
        let json = try #require(JSONSerialization.jsonObject(with: JSONEncoder().encode(requests[0])) as? [String: Any])
        #expect(Set(json.keys) == ["apk", "name", "device", "tags", "kind"])
        #expect(json["kind"] as? String == "emulator")
        #expect(json["device"] as? String == "galaxy-a56")
    }

    @Test func whatIsPastedIsMadePrintable() {
        let s = spec { ($0.count, $0.pattern, $0.category, $0.tags) = (1, "a\u{A0}\u{FEFF}b", "\u{200B}", ["x\u{2028}y", "\u{200B}"]) }
        let made = requests(s)[0]
        #expect((made.name, made.category, made.tags) == ("a b", nil, ["x y"]))
    }

    /// Names that differ only in case, in how Unicode spells a letter or in the spaces around them are one name.
    @Test func namesTakenAreUsedAsTheyAre() {
        var library = Fixture.library
        library.categories = ["Bản thử", "Ma"].map(ManagerCore.Category.init)
        let made = requests(spec { ($0.count, $0.category, $0.tags) = (1, " bản THỬ ", ["smoke", "SMOKE", "Mới tinh", "mới tinh"]) }, library)[0]
        #expect((made.category, made.tags) == ("Bản thử", ["Smoke", "Mới tinh"]))
        // Another accent is another name.
        #expect(requests(spec { ($0.count, $0.category) = (1, "Mã") }, library)[0].category == "Mã")
    }

    @Test func whatIsTypedIsNewUnlessItIsThere() {
        let there = ["Hồi quy", "Ma"]
        #expect("hồi QUY".name(in: there) == "Hồi quy")
        #expect("Hồi quy".decomposedStringWithCanonicalMapping.name(in: there).map { Array($0.unicodeScalars) } == Array("Hồi quy".unicodeScalars))
        for new in ["Mã", "Hoi quy", "Hồi quy 2", "Hồi  quy"] { #expect(new.name(in: there) == nil, "\(new)") }
        // Two that are there already stay two.
        #expect("ma".name(in: ["Ma", "ma"]) == "ma" && "MA".name(in: ["Ma", "ma"]) == "Ma")
    }

    @Test func namePatterns() {
        func fill(_ p: String) -> String { NamePattern.fill(p, app: "A", device: "D", number: 7) }
        #expect(fill("{app}-{n:03} {device}") == "A-007 D")
        #expect(fill(" {n}  {other}") == "7 {other}")
        #expect(!NamePattern.isNumbered("{app}"))
    }

    @Test func continuesAfterNamesAlreadyTaken() {
        var library = Fixture.library
        library.instances[0].name = "shop sen 1"
        let plan = BatchPlan(spec { $0.pattern = "{app} {n}" }, library)
        #expect(plan.rows.map(\.name) == ["Shop Sen 2", "Shop Sen 3", "Shop Sen 4"])
    }

    @Test func severalAppsHaveTheirOwnNumbersDevicesAndCommands() {
        let s = spec { ($0.appIDs, $0.count, $0.pattern) = (["com.example.lotusshop", "com.example.quickchat"], 2, "{app} {n}") }
        let plan = BatchPlan(s, Fixture.library), batches = plan.batches(s, Fixture.library)
        #expect(plan.rows.map(\.name) == ["Shop Sen 1", "Shop Sen 2", "Quick Chat 1", "Quick Chat 2"])
        #expect(plan.rows.map(\.deviceID) == ["galaxy-s25", "galaxy-a56", "galaxy-s25", "galaxy-a56"])
        #expect(plan.canCreate && plan.rows.map(\.id) == [0, 1, 2, 3])
        #expect(batches.map(\.app.id) == s.appIDs)
        #expect(batches.map { Set($0.instances.map(\.apk)) } == [["/Demo/lotusshop.apk"], ["/Demo/quickchat.apk"]])
        #expect(batches.map { $0.instances.map(\.name) } == [["Shop Sen 1", "Shop Sen 2"], ["Quick Chat 1", "Quick Chat 2"]])

        // One name for all: which field makes them different depends on how many of each there are.
        func advice(_ count: Int) -> String? {
            let same = spec { ($0.appIDs, $0.count, $0.pattern) = (s.appIDs, count, "x") }
            return BatchPlan(same, Fixture.library).issues.first { $0.code == "pattern" }?.message
        }
        #expect(advice(1)?.contains("{app}") == true && advice(2)?.contains("{app}") == false)
        // What apksim takes at once is shared among them.
        let most = spec { ($0.appIDs, $0.count) = (s.appIDs, 100) }, more = spec { ($0.appIDs, $0.count) = (s.appIDs, 101) }
        #expect(BatchPlan(most, Fixture.library).canCreate && BatchPlan(more, Fixture.library).issues.map(\.code) == ["count"])
    }

    @Test func oneAppThatCannotBeReadLeavesTheOthers() {
        var library = Fixture.library
        library.apps.append(AppInfo(file: "/a/bad.apk").described(by: AppFile(apk: "/a/bad.apk", error: "no base APK in it"), icon: nil))
        let s = spec { ($0.appIDs, $0.count, $0.pattern) = (["com.example.lotusshop", library.apps.last!.id], 1, "{app}") }
        let plan = BatchPlan(s, library)
        #expect(plan.canCreate && plan.issues.count == 1 && plan.issues[0].message.contains("bad"))
        #expect(plan.rows.map { $0.issues.map(\.severity) } == [[], [.warning]] && plan.blockingRows == 0)
        // With none that can be read there is nothing to make, and one app's reason is said once.
        let bad = spec { ($0.appIDs, $0.count, $0.pattern) = ([library.apps.last!.id], 1, "{app}") }, none = BatchPlan(bad, library)
        #expect(!none.canCreate && none.issues.map(\.severity) == [.blocking] && none.rows.map(\.issues) == [[]])
        library.apps.append(AppInfo(file: "/a/worse.apk").described(by: AppFile(apk: "/a/worse.apk", error: "no base APK in it"), icon: nil))
        let both = spec { ($0.appIDs, $0.count, $0.pattern) = (library.apps.suffix(2).map(\.id), 1, "{app}") }
        #expect(!BatchPlan(both, library).canCreate && BatchPlan(both, library).blockingRows == 2)
    }

    @Test func tooManyAppsAreRefusedAndNoneIsLeftOutUnsaid() {
        var library = Fixture.library
        library.apps = (0...BatchPlan.most).map { AppInfo(file: "/a/\($0).apk") }
        let all = spec { ($0.appIDs, $0.count) = (library.apps.map(\.id), 1) }
        let plan = BatchPlan(all, library)
        #expect(!plan.canCreate && plan.rows.isEmpty && plan.issues.map(\.code) == ["apps"])
        library.apps.removeLast()
        #expect(BatchPlan(all, library).canCreate)
    }

    @Test func namesOfInstancesAboutToBeMadeAreTaken() {
        let plan = BatchPlan(spec { ($0.count, $0.pattern) = (1, "{app} {n}") }, Fixture.library, reserved: ["shop sen 1"])
        #expect(plan.rows.map(\.name) == ["Shop Sen 2"])
    }

    @Test func whatApksimWouldRefuseBlocks() {
        let same = BatchPlan(spec { $0.pattern = "{app}" }, Fixture.library)
        #expect(!same.canCreate)
        #expect(codes(same).isSuperset(of: ["name-taken", "pattern"]))
        #expect(codes(BatchPlan(spec { $0.count = 201 }, Fixture.library)) == ["count"])
        #expect(codes(BatchPlan(spec { $0.pattern = String(repeating: "x", count: 121) + "{n}" }, Fixture.library)) == ["name-long"])
        #expect(codes(BatchPlan(spec { $0.tags = (0..<33).map(String.init) }, Fixture.library)) == ["tags"])
        #expect(codes(BatchPlan(spec { $0.category = String(repeating: "x", count: 61) }, Fixture.library)) == ["category-long"])
        #expect(codes(BatchPlan(spec { $0.tags = [String(repeating: "x", count: 41)] }, Fixture.library)) == ["tag-long"])
        #expect(BatchPlan(BatchSpec(), Fixture.library).rows.isEmpty)
        let none = BatchPlan(spec { $0.count = 0 }, Fixture.library)  // an empty number
        #expect(none.rows.isEmpty && !none.canCreate && codes(none) == ["count"])
    }
}

@Suite struct QueueTests {
    @Test func startsAFewAtATimeInOrder() {
        var q = LaunchQueue()
        q.enqueue(["a", "b", "c", "d", "e", "f", "a"])
        #expect(q.next(freeMB: 90_000) == ["a", "b", "c", "d"])
        #expect(q.next(freeMB: 90_000) == [])
        q.started("b")
        #expect(q.next(freeMB: 90_000) == ["e"])
        q.ended("a")
        q.ended("f")  // taken out while waiting
        #expect(q.next(freeMB: 90_000) == [])
        #expect(q.waiting.isEmpty)
        #expect(q.running == ["b"])
    }

    @Test func stopsAtTheRunningLimitAndTheMemoryReserve() {
        var q = LaunchQueue(running: Set((0..<39).map(String.init)))
        q.enqueue(["a", "b"])
        #expect(q.next(freeMB: 90_000) == ["a"])
        var low = LaunchQueue()
        low.enqueue(["a", "b", "c"])
        #expect(low.next(freeMB: 16_900) == ["a", "b"])
        #expect(low.next(freeMB: 16_900) == [])  // the two starting ones have that memory
        #expect(low.next(freeMB: 1_000) == [])
    }

    @Test func anEmulatorWaitsForItsOwnMemoryAndLetsSmallerOnesPass() {
        var q = LaunchQueue()
        q.emulators = ["E", "F"]
        q.enqueue(["E", "a", "F", "b"])
        #expect(q.next(freeMB: 20_000) == ["a", "b"])
        #expect(q.waiting == ["E", "F"])
        q.started("a")
        q.started("b")
        #expect(q.next(freeMB: 21_000) == ["E"])
        #expect(q.next(freeMB: 21_000) == [])  // E is starting and has that memory
        #expect(q.next(freeMB: 25_000) == ["F"])
    }

    @Test func adoptsWhatIsAlreadyOpen() {
        var q = LaunchQueue()
        q.enqueue(["a", "b", "c"])
        #expect(q.next(freeMB: 17_200) == ["a", "b", "c"])
        q.enqueue(["d", "e"])
        // "a" is asked for and not shown yet, "b" has drawn, "c" ended unseen, "d" was opened by somebody else.
        q.adopt(starting: [], running: ["b", "d", "z"], launching: ["a"])
        #expect(q.starting == ["a"])
        #expect(q.running == ["b", "d", "z"])
        #expect(q.waiting == ["e"])
    }
}

@Suite struct SampleTests {
    @Test func isLargeRepeatableAndConsistent() {
        let now = Date(timeIntervalSince1970: 1_800_000_000)
        let a = SampleData.library(now: now), b = SampleData.library(now: now)
        #expect(a.instances == b.instances)
        #expect(a.instances.count >= 300)
        let catalog = Catalog(a)
        #expect(a.instances.allSatisfy { catalog.apps[$0.appID] != nil && catalog.devices[$0.deviceID] != nil })
        #expect(a.instances.allSatisfy { ($0.state == .failed) == ($0.fault != nil) })
        #expect(Set(a.instances.map(\.name)).count == a.instances.count)
        #expect(Set(a.instances.map(\.identity.androidID)).count == a.instances.count)
        // One with a proxy is never open, in the demo either.
        #expect(a.instances.contains { $0.blocked })
        #expect(a.instances.allSatisfy { $0.proxy == nil || ($0.blocked && $0.state == .stopped) })
        #expect(catalog.proxies.values.allSatisfy { $0.host.hasSuffix(".example") })
    }
}

@Suite struct DeviceTests {
    /// The sizes are Device.java's and Fold.java's; the names are held to what `apksim instance` takes.
    @Test func devicesAreTheOnesApksimTakes() throws {
        var root = URL(filePath: #filePath)
        for _ in 0..<4 { root.deleteLastPathComponent() }
        let script = try String(contentsOf: root.appending(path: "scripts/instance.py"), encoding: .utf8)
        let list = try #require(script.firstMatch(of: /(?s)\nDEVICES = \((.*?)\)/)).1
        let names = list.matches(of: /"([^"]+)"/).map { String($0.1) }
        #expect(names.count > 10)
        #expect(Set(names) == Set(DeviceProfile.all.map(\.id)))
        #expect(DeviceProfile.all.count == names.count)
        let most = try #require(script.firstMatch(of: /\nMAX_BATCH = (\d+)/)).1
        #expect(Int(most) == BatchPlan.most)
    }

    @Test func androidEmulatorsAreTheOnesApksimMakes() throws {
        var root = URL(filePath: #filePath)
        for _ in 0..<4 { root.deleteLastPathComponent() }
        let script = try String(contentsOf: root.appending(path: "scripts/android_emulator.py"), encoding: .utf8)
        let size = try #require(script.firstMatch(of: /\nWIDTH, HEIGHT, DENSITY = (\d+), (\d+), (\d+)/))
        let d = DeviceProfile.emulator
        #expect((Int(size.1), Int(size.2), Double(size.3)) == (d.width, d.height, d.density * 160))
        #expect(try #require(script.firstMatch(of: /\nDEVICE = "([^"]+)"/)).1 == BatchPlan.emulatorDisplay)
        #expect(Int(try #require(script.firstMatch(of: /\nLIMIT = (\d+)/)).1) == Fault.mostEmulators)
        #expect(Int(try #require(script.firstMatch(of: /\nMEMORY_MB = (\d+)/)).1) == LaunchQueue.Limits().perEmulatorMB)
        // Every reason with a name there has its words here.
        let codes = Set(script.matches(of: /Unusable\([^\n]*(?:\n[^\n]*)??, "([a-z-]+)"\)\n/).map { String($0.1) })
        #expect(codes == ["no-sdk", "no-image", "limit", "no-port", "no-backup"])
        #expect(codes.subtracting(["no-backup"]).allSatisfy { Fault(code: $0, why: "") != nil })  // there Restore is off
        let stages = Set(script.matches(of: /"stage"\)\.write_text\("(\w+)"\)/).map { String($0.1) })
        #expect(stages.count == 7 && stages.allSatisfy { Stage(rawValue: $0) != nil })
        let core = try String(contentsOf: root.appending(path: "scripts/instance.py"), encoding: .utf8)
        #expect(core.contains("\"stage\").write_text(\"\(Stage.copying)\")"))
    }
}

@Suite struct LauncherTests {
    let app = URL(filePath: "/src/apksim/manager/.build/ApksimManager.app")

    @Test func looksInTheOrderSomebodyWouldExpect() {
        func find(_ argument: String?, _ saved: String?, _ there: Set<String>) -> String? {
            Launcher.find(argument: argument, saved: saved, app: app) { there.contains($0) }
        }
        let checkout = "/src/apksim/apksim", brew = "/opt/homebrew/bin/apksim"
        #expect(find(nil, nil, [checkout, brew]) == checkout)
        #expect(find(nil, "/other/apksim", ["/other/apksim", checkout]) == "/other/apksim")
        #expect(find(nil, "/gone/apksim", [brew]) == brew)
        #expect(find("/wrong", nil, [checkout]) == nil)  // asked for by name: no other instead
    }

    @Test func childrenFindHomebrew() {
        #expect(Launcher.environment(["PATH": "/usr/bin:/usr/local/bin", "APKSIM_HOME": "/x"])
                == ["PATH": "/usr/bin:/usr/local/bin:/opt/homebrew/bin", "APKSIM_HOME": "/x"])
    }
}
