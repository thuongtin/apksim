import Testing
@testable import ManagerCore

@Suite struct CompletionTests {
    let catalog = Catalog(Fixture.library)

    func titles(_ typed: String, _ query: Query = Query()) -> [String] {
        Completion.suggest(typed, query: query, catalog: catalog).map(\.title)
    }

    @Test func offersKeysThenValues() {
        #expect(titles("") == ["app:", "device:", "proxy:", "state:", "tag:", "category:"])
        #expect(titles("sen ") == titles(""))
        #expect(titles("dev").first == "device:")
        #expect(titles("-t").first == "-tag:")
        #expect(titles("app:") == ["Shop Sen", "Quick Chat", "Clipbox"])
        #expect(titles("app:cl") == ["Clipbox"])
        #expect(titles("proxy:px") == ["px-01.proxy.example:1080", "px-10.proxy.example:1080"])
        #expect(titles("chat") == ["Quick Chat"])  // a value found without its key
    }

    @Test func ranksStartsBeforeWordsBeforeTheRest() {
        let choices = ["Ban Mai", "Hai Ban", "Turban"].map { Choice(id: $0, title: $0) }
        #expect(Completion.rank(choices.reversed(), "ban").map(\.title) == ["Ban Mai", "Hai Ban", "Turban"])
    }

    @Test func busiestValuesComeFirst() {
        let s = Completion.suggest("app:", query: Query(), catalog: catalog, counts: [.app: ["com.example.clipbox": 9]])
        #expect(s.first?.title == "Clipbox")
        #expect(s.first?.count == 9)
        // What would show nothing goes last, however well it matches.
        let used = Completion.suggest("proxy:px", query: Query(), catalog: catalog,
                                      counts: [.proxy: [Fixture.proxy("px-10").id: 3]])
        #expect(used.map(\.title) == ["px-10.proxy.example:1080", "px-01.proxy.example:1080"])
    }

    @Test func leavesOutWhatIsAlreadyChosen() {
        #expect(titles("app:", Query(#"app:"Shop Sen""#)) == ["Quick Chat", "Clipbox"])
        #expect(titles(#"app:"Shop Sen","#) == ["Quick Chat", "Clipbox"])
    }

    @Test func acceptingAKeyKeepsTypingAcceptingAValueMakesAToken() {
        let key = Completion.suggest("moi de", query: Query(), catalog: catalog)[0]
        let a = Completion.accept(key, typed: "moi de", query: Query())
        #expect(a.typed == "moi device:")
        #expect(a.query.isEmpty)

        let value = Completion.suggest("moi device:pix", query: Query(), catalog: catalog)[0]
        let b = Completion.accept(value, typed: "moi device:pix", query: Query("state:running"))
        #expect(b.typed == "moi ")
        #expect(b.query.raw == #"state:running device:"Pixel 10 Pro Fold""#)
    }

    @Test func acceptingAfterACommaKeepsTheEarlierValues() {
        let typed = #"-app:"Shop Sen",cl"#
        let s = Completion.suggest(typed, query: Query(), catalog: catalog)[0]
        let r = Completion.accept(s, typed: typed, query: Query())
        #expect(r.query.tokens == [Token(.app, ["Shop Sen", "Clipbox"], negated: true)])
        #expect(r.typed == "")
    }
}
