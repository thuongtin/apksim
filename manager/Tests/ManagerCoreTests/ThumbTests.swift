import Foundation
import Testing
@testable import ManagerCore

@Suite struct ThumbTests {
    private let pixels = Data([1, 2, 3, 4, 5, 6, 7, 8])

    @Test func aPictureIsReadWithItsSizeAndHash() {
        let line = "thumb 2 1 1a2b-2x1 \(pixels.base64EncodedString())"
        #expect(Thumb.parse(Data(line.utf8)) == .new(Thumb(width: 2, height: 1, hash: "1a2b-2x1", pixels: pixels)))
    }

    @Test func anythingElseLeavesThePictureAlone() {
        for line in ["same", "busy", "error: write lease held by another client (claim --force to take over)", "",
                     "thumb 2 2 h \(pixels.base64EncodedString())", "thumb 0 1 h AA==", "thumb 2 1 h not-base64",
                     "thumb 2 1 h \(pixels.base64EncodedString()) more"] {
            #expect(Thumb.parse(Data(line.utf8)) == .same, "\(line)")
        }
    }

    @Test func noPictureTakesTheLastOneDown() {
        #expect(Thumb.parse(Data("none".utf8)) == .withheld)
    }

    @Test func anOlderApksimIsNotAskedAgain() {
        #expect(Thumb.parse(Data("unknown command: thumb".utf8)) == .unsupported)
    }

    @Test func nothingListeningIsNotAnError() {
        // Port 1 is privileged: nothing of ours can be there.
        #expect(Thumb.fetch(port: 1, max: 100, shown: nil) == .same)
        #expect(Thumb.fetch(port: 70_000, max: 100, shown: nil) == .same)
    }
}
