import Testing
import ManagerCore

@Suite struct ColumnFitTests {
    private let columns: [ColumnFit.Column] = [
        .init(min: 100, ideal: 150, max: 200), .init(min: 60, ideal: 80, max: 90), .init(min: 50, ideal: 70, max: 300),
    ]

    private func widths(_ room: Double, _ columns: [ColumnFit.Column]? = nil) -> [Double] {
        ColumnFit.widths(columns ?? self.columns, spacing: 10, room: room)
    }

    @Test func theColumnsThatFitFillTheListAndTheNextOneIsWholeAScrollAway() {
        // 100 + 60 and their spacing are 180: 50 more would not fit, so the 40 left over go to the two.
        let fitted = widths(220)
        #expect(fitted[0] + fitted[1] + 20 == 220)
        #expect(fitted[0] > 100 && fitted[1] > 60)
        #expect(fitted[2] == 70)
    }

    @Test func allAreWholeAsSoonAsTheirSmallestWidthsFit() {
        #expect(widths(240) == [100, 60, 50])
    }

    @Test func roomGoesToWhatIsWantedBeforeWhatIsAllowed() {
        #expect(widths(330) == [150, 80, 70])
        let wide = widths(430)
        #expect(wide.reduce(0, +) + 30 == 430)
        #expect(wide[0] >= 150 && wide[1] >= 80 && wide[2] >= 70)
        #expect(widths(5000) == [200, 90, 300])
    }

    @Test func aWidthTheUserGaveStays() {
        var own = columns
        own[0] = .init(min: 100, ideal: 150, max: 200, own: 190)
        for room in [150.0, 250, 330, 430, 5000] { #expect(widths(room, own)[0] == 190) }
        // The others make the best of the rest.
        #expect(widths(330, own).reduce(0, +) + 30 == 330)
    }

    @Test func widthsAreWholePointsInEveryRoom() {
        for room in stride(from: 0.0, through: 700, by: 7) {
            let fitted = widths(room)
            #expect(fitted.allSatisfy { $0 == $0.rounded() })
            #expect(fitted[0] >= 100 && fitted[1] >= 60 && fitted[2] >= 50)
        }
        #expect(widths(0, []).isEmpty)
    }
}
