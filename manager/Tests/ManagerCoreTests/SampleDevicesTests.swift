import Testing
@testable import ManagerCore

/// The demo's catalogue answers like the real command, so the window can be tried on it.
@Suite struct SampleDevicesTests {
    private func page(_ devices: inout SampleDevices, _ search: DeviceSearch, offset: Int = 0) throws -> DevicePage {
        try DeviceAnswer.page(devices.answer(search.arguments(offset: offset)))
    }

    @Test func pagesHoldEveryDeviceOnce() throws {
        var devices = SampleDevices(count: 130), search = DeviceSearch(), results = DeviceResults()
        search.runnable = false
        while let offset = results.next { results.add(try page(&devices, search, offset: offset)) }
        #expect(results.items.count == 138)
        #expect(results.total == 138)
        #expect(Set(results.items.map(\.id)).count == 138)
    }

    @Test func filtersAreApksims() throws {
        var devices = SampleDevices(), search = DeviceSearch()
        #expect(try page(&devices, search).devices.allSatisfy(\.runnable))
        (search.text, search.brand, search.form) = ("lotus PRO", "lotus", "phone")
        let found = try page(&devices, search)
        #expect(found.total > 0)
        #expect(found.devices.allSatisfy { $0.brand == "lotus" && $0.form == "phone" && $0.name?.contains("Pro") == true })
        (search, search.form, search.runnable) = (DeviceSearch(), "tv", false)
        #expect(try page(&devices, search).devices.allSatisfy { !$0.runnable && $0.reason != nil })
        let brands = try DeviceAnswer.brands(devices.answer(["stats", "--json"]))
        #expect(brands.map(\.devices).reduce(0, +) == 428)
    }

    @Test func modelCodesComeWithTheList() throws {
        var devices = SampleDevices(), search = DeviceSearch()
        search.brand = "acme"
        #expect(try page(&devices, search).devices.allSatisfy(\.models.isEmpty))
        try DeviceAnswer.done(devices.answer(["update"]))
        let row = try #require(try page(&devices, search).devices.first { $0.models.count > 1 })
        search.text = row.models[1]
        #expect(try page(&devices, search).devices.map(\.key) == [row.key])
        let saved = "\(row.key)/\(row.models[1])"
        let shown = try DeviceAnswer.profile(devices.answer(["show", saved, "--json"]), id: saved)
        #expect(shown.name.hasSuffix("(\(row.models[1]))"))
        #expect(shown.real?.model == row.models[1])
        #expect(throws: DeviceSearchError.refused("no such device")) {
            try DeviceAnswer.profile(devices.answer(["show", "nobody/nothing", "--json"]), id: "nobody/nothing")
        }
    }
}
