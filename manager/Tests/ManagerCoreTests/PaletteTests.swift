import Testing
@testable import ManagerCore

@Suite struct PaletteTests {
    private let items = [
        PaletteItem(id: "start", group: .selection, title: "Mở lại", isSuggested: true),
        PaletteItem(id: "hidden", group: .selection, title: "Mở ẩn", isSuggested: true),
        PaletteItem(id: "category", group: .selection, title: "Đổi category", isSuggested: true, also: ["chuyển nhóm"]),
        PaletteItem(id: "window", group: .selection, title: "Hiện cửa sổ", isEnabled: false, isSuggested: true),
        PaletteItem(id: "create", group: .commands, title: "Tạo instance"),
        PaletteItem(id: "running", group: .places, title: "Đang mở", isSuggested: true),
        PaletteItem(id: "regression", group: .places, title: "Hồi quy"),
        PaletteItem(id: "i1", group: .instances, title: "Clipbox 004", also: ["Clipbox", "Pixel 9"]),
        PaletteItem(id: "i2", group: .instances, title: "Quay hồi quy", also: ["Muse"]),
    ]

    private func ids(_ typed: String, most: Int = 8) -> [String] { Palette.find(items, typed, most: most).flatMap(\.items).map(\.id) }

    @Test func nothingTypedListsWhatIsSuggestedAndCanBeRun() {
        #expect(Palette.find(items, "  ").map(\.group) == [.selection, .places])
        #expect(ids("") == ["start", "hidden", "category", "running"])
    }

    @Test func vietnameseIsFoundWithoutItsMarks() {
        #expect(ids("doi cat") == ["category"])
        #expect(ids("đổi") == ["category"])
        #expect(ids("DANG MO") == ["running"])
        #expect(ids("tao") == ["create"])
    }

    @Test func theBestLineLeadsItsGroupAndItsGroupComesFirst() {
        #expect(ids("mo") == ["start", "hidden", "running"])
        // The category's whole name beats a word inside an instance's.
        #expect(ids("hoi quy") == ["regression", "i2"])
        #expect(ids("mo lai") == ["start"])
    }

    @Test func wordsAreFoundInAnyOrderAndInWhatElseIsKnown() {
        #expect(ids("004 clip") == ["i1"])
        #expect(ids("pixel") == ["i1"])
        #expect(ids("chuyen nhom") == ["category"])
        #expect(ids("khong co gi").isEmpty)
    }

    @Test func whatDoesNotApplyIsFoundLastAndNeverChosen() {
        let more = items + [PaletteItem(id: "stop", group: .selection, title: "Dừng cửa sổ")]
        let found = Palette.find(more, "cua so").flatMap(\.items)
        #expect(found.map(\.id) == ["stop", "window"])
        #expect(Palette.step(found, from: nil, by: 1) == "stop")
        #expect(Palette.step(found, from: "stop", by: 1) == "stop")
        #expect(Palette.step([items[3]], from: nil, by: 1) == nil)
    }

    @Test func aGroupHasNoMoreThanItsShare() {
        let many = (0..<40).map { PaletteItem(id: "\($0)", group: .instances, title: "Quay \($0)") }
        #expect(Palette.find(many, "quay", most: 5)[0].items.map(\.id) == ["0", "1", "2", "3", "4"])
    }

    @Test func theArrowsGoAroundTheEnds() {
        let found = Palette.find(items, "").flatMap(\.items)
        #expect(Palette.step(found, from: nil, by: 1) == "start")
        #expect(Palette.step(found, from: nil, by: -1) == "running")
        #expect(Palette.step(found, from: "running", by: 1) == "start")
        #expect(Palette.step(found, from: "start", by: -1) == "running")
        // The highlighted line went when more was typed.
        #expect(Palette.step(found, from: "gone", by: 1) == "start")
    }
}

@Suite struct CardGridTests {
    @Test func cardsFillEveryWidth() {
        for across in stride(from: 460.0, through: 5000, by: 7) {
            let grid = CardGrid(across: across, smallest: 188, spacing: 12)
            let used = Double(grid.columns) * (grid.width + 12) - 12
            #expect(grid.width >= 188 && used <= across && across - used < Double(grid.columns), "at \(across)")
        }
        #expect(CardGrid(across: 588, smallest: 188, spacing: 12).columns == 3)
        #expect(CardGrid(across: 587, smallest: 188, spacing: 12).columns == 2)
        #expect(CardGrid(across: 100, smallest: 188, spacing: 12).columns == 1)
        #expect(CardGrid(across: -40, smallest: 188, spacing: 12).width == 1)
    }
}
