import Testing
@testable import ManagerCore

@Suite struct QueryTests {
    @Test func readsTokensQuotesListsAndNegation() {
        let q = Query(#"sen device:"Galaxy S25",Pixel -tag:cũ  ca"#)
        #expect(q.tokens == [Token(.device, ["Galaxy S25", "Pixel"]), Token(.tag, ["cũ"], negated: true)])
        #expect(q.text == "sen ca")
    }

    @Test(arguments: [#"app:"Shop Sen" ca sáng"#, #"-tag:a,b proxy:"px 01" x"#, "state:running", "plain words"])
    func survivesARoundTrip(_ raw: String) {
        let q = Query(raw)
        #expect(Query(q.raw) == q)
    }

    @Test func unfinishedOrUnknownKeysDoNotBecomeTokens() {
        #expect(Query("app:").isEmpty)
        #expect(Query("http://x foo:bar").text == "http://x foo:bar")
        #expect(Query(#"app:"Shop S"#).tokens == [Token(.app, ["Shop S"])])  // quote still open while typing
        #expect(Query(" , : \" -").tokens.isEmpty)
    }

    @Test func togglingAValueAddsThenRemovesIt() {
        var q = Query()
        q.toggle(.app, "Shop Sen")
        q.toggle(.app, "Clipbox")
        #expect(q.tokens == [Token(.app, ["Shop Sen", "Clipbox"])])
        q.toggle(.app, "Shop Sen")
        q.toggle(.app, "Clipbox")
        #expect(q.isEmpty)
    }
}
