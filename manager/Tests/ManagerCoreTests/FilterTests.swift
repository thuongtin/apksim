import Foundation
import Testing
@testable import ManagerCore

/// A small library written out by hand, so every expected result can be read off it.
enum Fixture {
    static let identity = Identity(serial: "RSERIAL1", androidID: "0", locale: "vi-VN", timezone: "Asia/Ho_Chi_Minh")
    static let library = Library(
        apps: Array(SampleData.apps.prefix(3)), categories: [Category(name: "Bản thử"), Category(name: "Đào tạo")],
        instances: [
            one("1", "Sen một", "com.example.lotusshop", "galaxy-s25", "px-01", "Bản thử", ["Smoke", "mới"], .stopped),
            one("2", "Sen hai", "com.example.lotusshop", "pixel-10-pro-fold", "px-01", "Bản thử", ["Smoke"], .stopped),
            one("3", "Chat", "com.example.quickchat", "galaxy-a56", "px-10", "Đào tạo", ["mới"], .failed),
            one("4", "Clip", "com.example.clipbox", "tablet", nil, nil, [], .running),
        ])

    /// Documentation names only (RFC 2606).
    static func proxy(_ name: String) -> Proxy { Proxy(scheme: "socks5", host: "\(name).proxy.example", port: 1080) }

    static func one(_ id: String, _ name: String, _ app: String, _ device: String, _ px: String?, _ category: String?,
                    _ tags: [String], _ state: RunState) -> Instance {
        Instance(id: id, name: name, appID: app, deviceID: device, proxy: px.map(proxy), categoryID: category, tags: tags,
                 identity: identity, slot: id, state: state,
                 fault: state == .failed ? Fault(exitCode: 10, reason: nil) : nil)
    }

    static func ids(_ raw: String) -> String {
        let catalog = Catalog(library), filter = Filter(Query(raw), catalog)
        var index = SearchIndex()
        return library.instances.filter { filter.matches($0, catalog, &index) }.map(\.id).joined()
    }
}

@Suite struct FilterTests {
    @Test(arguments: [
        ("", "1234"),
        ("app:sen", "12"),                       // part of a name, no diacritics needed
        ("app:com.example.clipbox", "4"),        // a package name
        ("device:galaxy", "13"),                 // every Galaxy
        (#"device:"Galaxy S25""#, "1"),          // exact, not S25+ or S25 Ultra
        ("proxy:px", "123"),
        (#"proxy:"px-01.proxy.example:1080""#, "12"),
        ("proxy:none", "4"),
        ("category:none", "4"),
        ("category:dao", "3"),                   // đ folds to d
        ("state:running", "4"),
        (#"state:"đang chạy",failed"#, "34"),
        ("app:sen app:clip", "124"),             // one key twice widens
        ("tag:smoke,moi", "123"),                  // a list of tags: either
        ("tag:smoke tag:moi", "1"),                // two tag tokens: both
        ("-tag:smoke", "34"),
        ("app:clip -state:running", ""),
        ("app:sen device:pixel proxy:px category:ban", "2"),
        ("app:unknown", ""),
        ("-app:unknown", "1234"),
        ("chat", "3"),
        ("sen hai", "2"),
        ("rserial1 px-99", ""),
    ])
    func matches(_ raw: String, _ expected: String) {
        #expect(Fixture.ids(raw) == expected)
    }

    @Test func smartLists() {
        let all = Fixture.library.instances, context = ScopeContext(all)
        func ids(_ s: Scope) -> String { all.filter { s.contains($0, context) }.map(\.id).joined() }
        #expect(ids(.all) == "1234")
        #expect(ids(.running) == "4")
        #expect(ids(.failed) == "3")
        #expect(ids(.noProxy) == "4")
        #expect(ids(.sharedProxy) == "12")
        #expect(ids(.category("Bản thử")) == "12")
        #expect(ids(.category(nil)) == "4")
    }

    /// An Android emulator goes on running without the app.
    @Test(arguments: [Stage.refused, .unopened]) func anEmulatorWithoutTheAppNeedsSomebody(_ stage: Stage) {
        var one = Fixture.one("1", "Máy ảo", "a", "medium_phone", nil, nil, [], .running)
        let context = ScopeContext([one])
        #expect(!Scope.failed.contains(one, context))
        one.stage = stage
        #expect(Scope.failed.contains(one, context) && Scope.running.contains(one, context))
        // Filtering, sorting and counting by state go by what is shown of it.
        let library = Library(apps: [], instances: [one, Fixture.one("2", "Máy khác", "a", "medium_phone", nil, nil, [], .running)])
        let catalog = Catalog(library)
        var index = SearchIndex()
        #expect(Filter(Query("state:failed"), catalog).matches(one, catalog, &index))
        #expect(!Filter(Query("state:running"), catalog).matches(one, catalog, &index))
        #expect(Facets(library.instances, Query(""), catalog, &index).counts[.state] == ["failed": 1, "running": 1])
        #expect(ListOrder(.state).sorted(library.instances, catalog).map(\.id) == RunState.allCases.filter { [.failed, .running].contains($0) }.map { $0 == .failed ? "1" : "2" })
    }

    @Test func sortingIsNaturalAndKeepsMissingValuesLast() {
        let catalog = Catalog(Fixture.library)
        var list = Fixture.library.instances
        #expect(ListOrder(.proxy).sorted(list, catalog).map(\.id).joined() == "2134")
        list[0].name = "Sen 10"
        list[1].name = "Sen 9"
        #expect(ListOrder(.name).sorted(list, catalog).map(\.name) == ["Chat", "Clip", "Sen 9", "Sen 10"])
        #expect(ListOrder(.name, ascending: false).sorted(list, catalog).first?.name == "Sen 10")
    }

    @Test func editedTextIsFoundAfterForget() {
        let catalog = Catalog(Fixture.library)
        var index = SearchIndex(), i = Fixture.library.instances[0]
        let filter = Filter(Query("moc"), catalog)
        #expect(!filter.matches(i, catalog, &index))
        i.name = "Mộc"
        index.forget([i.id])
        #expect(filter.matches(i, catalog, &index))
    }

    /// One keystroke on 1,000 rows has to fit in a frame of a 120 Hz display (8.3 ms). Debug builds are several times
    /// slower than the app's release build, so the limit here only catches an accidental quadratic.
    @Test func thousandRowsPerKeystroke() {
        let library = SampleData.library(count: 1000), catalog = Catalog(library)
        var index = SearchIndex(), worst = Duration.zero
        for typed in ["s", "se", "sen", "sen ", "sen t", "sen tag:s", "sen tag:smoke", "device:galaxy -tag:smoke proxy:px"] {
            worst = max(worst, ContinuousClock().measure {
                let filter = Filter(Query(typed), catalog)
                _ = ListOrder(.device).sorted(library.instances.filter { filter.matches($0, catalog, &index) }, catalog)
            })
        }
        #expect(worst < .milliseconds(400))
    }

    @Test func facetsCountWhatEachValueWouldShow() {
        let catalog = Catalog(Fixture.library)
        var index = SearchIndex()
        let f = Facets(Fixture.library.instances, Query("app:sen tag:smoke"), catalog, &index)
        #expect(f.counts[.device] == ["galaxy-s25": 1, "pixel-10-pro-fold": 1])  // narrowed by both tokens
        #expect(f.counts[.app] == ["com.example.lotusshop": 2])         // by the tag, not by the app
        #expect(f.counts[.tag] == ["Smoke": 2, "mới": 1])                 // another tag narrows further
        #expect(f.counts[.proxy] == [Fixture.proxy("px-01").id: 2])
    }
}
