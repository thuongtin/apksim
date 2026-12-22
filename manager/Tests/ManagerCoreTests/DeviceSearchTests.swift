import Foundation
import Testing
@testable import ManagerCore

/// Against what `apksim devices` really answered (Samples).
@Suite struct DeviceSearchTests {
    static func sample(_ name: String) throws -> CommandOutput {
        CommandOutput(out: try Data(contentsOf: #require(Bundle.module.url(forResource: "Samples/\(name)", withExtension: "json"))))
    }

    func results(_ name: String, own: [DeviceProfile] = []) throws -> DeviceResults {
        var results = DeviceResults(own: own)
        results.add(try DeviceAnswer.page(Self.sample(name)))
        return results
    }

    @Test func theCommandLine() {
        var search = DeviceSearch()
        #expect(search.arguments() == ["search", "--runnable", "--limit", "50", "--offset", "0", "--json"])
        (search.text, search.brand, search.form, search.data) = (" show  --json SM-S931B -", "Acme Phones", "tablet", .measured)
        search.runnable = false
        #expect(search.arguments(offset: 100) == ["search", "show", "json", "SM-S931B", "--brand", "Acme Phones", "--form", "tablet",
                                                  "--data", "measured", "--limit", "50", "--offset", "100", "--json"])
    }

    @Test func presetsAreRunByTheirNames() throws {
        let items = try results("presets").items
        #expect(items.count == 8)
        #expect(items.allSatisfy { item in item.data == .preset && item.refusal == nil && DeviceProfile.all.contains { $0.id == item.id } })
        #expect(items.contains { $0.form == .fold })
    }

    @Test func aPresetAndItsDeviceAreOneLine() throws {
        let results = try results("twins"), item = try #require(results.items.first)
        #expect((results.items.count, results.total, results.next) == (1, 1, nil))
        #expect(item.id == "galaxy-a56")
        #expect(item.models.map(\.id) == ["galaxy-a56", "samsung/a56x/SM-A566U1"])
        #expect(item.ids == ["galaxy-a56", "samsung/a56x/SM-A566U1"])
        // Each model is as well known, and as dense, as where it was read.
        let own = try #require(item.profile("galaxy-a56")), other = try #require(item.profile("samsung/a56x/SM-A566U1"))
        #expect((own.real?.model, own.real?.data, own.density) == ("SM-A566B", .preset, 2.8125))
        #expect((other.real?.model, other.real?.data, other.density) == ("SM-A566U1", .measured, 2.8125))
        #expect(other.name == "Galaxy A56 5G (SM-A566U1)")
        #expect(item.known(["samsung/a56x/SM-A566U1"]).data == .measured)
        #expect(item.known(["samsung/a56x/SM-A566U1", "galaxy-a56"]).data == .preset)
        #expect(item.known([]).data == .preset)
    }

    /// Looked for by a model code or a level that the preset does not have.
    @Test func thePresetsDeviceAlone() throws {
        var page = try DeviceAnswer.page(Self.sample("twins"))
        page.devices.removeFirst()
        page.total = 1
        var results = DeviceResults()
        results.add(page)
        let item = try #require(results.items.first)
        #expect(item.id(typed: "SM-A566U1") == "samsung/a56x")
        let profile = try #require(item.profile(item.id))
        #expect((profile.id, profile.real?.model, profile.real?.data) == ("samsung/a56x", "SM-A566U1", .measured))
    }

    /// apksim runs one only as its preset, and refuses the catalogue's other models of it.
    @Test func aFoldingDeviceIsItsPreset() throws {
        let fold = try #require(results("presets").items.first { $0.id == "galaxy-z-fold7" })
        var row = try DeviceAnswer.page(Self.sample("twins")).devices[1]
        (row.key, row.preset, row.models, row.form) = ("samsung/q7q", "galaxy-z-fold7", ["SM-F966B", "SM-F966U"], "tablet")
        let item = DeviceItem(row)
        #expect(item.refusal == "Máy gập: hãy dùng dòng Galaxy Z Fold7 mức Đủ nhất")
        #expect(item.form == .fold)
        var line = fold
        line.take(item)
        #expect(line == fold)
        #expect(line.models.map(\.id) == ["galaxy-z-fold7"])
    }

    @Test func whatCannotRunSaysWhy() throws {
        let items = try results("tv").items
        #expect(items.allSatisfy { $0.refusal == "TV: hãy dùng máy TV của apksim" })
        var row = try DeviceAnswer.page(Self.sample("presets")).devices[0]
        row.screen = nil
        #expect(DeviceItem(row).refusal == "Không rõ kích thước màn hình")
        #expect(DeviceItem(row).profile(DeviceItem(row).id) == nil)
        (row.runnable, row.reason) = (false, "something new")
        #expect(DeviceItem(row).refusal == "something new")
    }

    @Test func pagesFollowEachOther() throws {
        var page = try DeviceAnswer.page(Self.sample("page2"))
        page.total = page.devices.count + 1
        var results = DeviceResults(own: DeviceProfile.own)
        results.add(page)
        #expect(results.total == DeviceProfile.own.count + page.total)
        #expect(results.next == page.devices.count)
        #expect(!results.hasModels)
        page.devices = Array(page.devices.prefix(1))
        (page.devices[0].key, page.devices[0].preset) = ("acme/one", nil)
        results.add(page)
        #expect(results.next == nil)
        #expect(results.items.last?.id == "acme/one")
        // One page short of what was promised must not be asked for again and again.
        var short = DeviceResults()
        page.devices = []
        short.add(page)
        #expect(short.next == nil)
    }

    @Test func apksimsOwnShapesComeAfterThePresets() throws {
        let items = try results("presets", own: DeviceProfile.own).items
        #expect(items.prefix(8).allSatisfy { $0.data == .preset })
        #expect(items[8].id == "phone")
        var search = DeviceSearch()
        search.text = "dien thoai"
        #expect(search.own(DeviceProfile.own).map(\.id) == ["phone"])
        (search.text, search.form) = ("", "foldable")
        #expect(search.own(DeviceProfile.own).map(\.id) == ["foldable"])
        search.brand = "samsung"
        #expect(search.own(DeviceProfile.own).isEmpty)
    }

    @Test func aShownDeviceIsWhatAnInstanceKeeps() throws {
        // The answer's own name leaves out the code when it is the usual one; an instance keeps it.
        let saved = "google/husky/Pixel 8 Pro"
        let pixel = try DeviceAnswer.profile(Self.sample("show-husky-model"), id: saved)
        #expect((pixel.id, pixel.name, pixel.width, pixel.height, pixel.density) == (saved, "Pixel 8 Pro", 1344, 2992, 3))
        #expect(pixel.real?.model == "Pixel 8 Pro")
        #expect(pixel.real?.data == .measured)
        let preset = try DeviceAnswer.profile(Self.sample("show-preset"), id: "galaxy-a56")
        #expect((preset.id, preset.name, preset.real?.model) == ("galaxy-a56", "Galaxy A56 5G", "SM-A566B"))
        // One saved before this was known of devices.
        let old = #"{"id":"phone","name":"P","width":1,"height":2,"density":2,"form":"phone"}"#
        #expect(try JSONDecoder().decode(DeviceProfile.self, from: Data(old.utf8)).real == nil)
    }

    @Test func modelCodesMayHaveSpacesAndSlashes() throws {
        var row = try DeviceAnswer.page(Self.sample("presets")).devices[0]
        (row.key, row.preset, row.name, row.models) = ("google/husky", nil, "Pixel 8 Pro", ["Pixel 8 Pro", "A/B C"])
        let item = DeviceItem(row)
        #expect(item.ids == ["google/husky", "google/husky/Pixel 8 Pro", "google/husky/A/B C"])
        #expect(item.profile("google/husky/A/B C")?.real?.model == "A/B C")
        #expect(item.profile("google/husky")?.real?.model == nil)
        // The name is not said twice.
        #expect(item.profile("google/husky/Pixel 8 Pro")?.name == "Pixel 8 Pro")
        #expect(item.profile("google/husky/A/B C")?.name == "Pixel 8 Pro (A/B C)")
    }

    @Test func choosingAModel() throws {
        var row = try DeviceAnswer.page(Self.sample("presets")).devices[0]
        (row.key, row.preset, row.models) = ("google/husky", nil, ["Pixel 8 Pro", "G1MNW"])
        let plain = DeviceItem(row), pro = "google/husky/Pixel 8 Pro", code = "google/husky/G1MNW"
        #expect(plain.id(typed: " pixel 8 pro ") == pro)
        #expect(plain.id(typed: "pixel 8") == "google/husky")
        row.models = ["Pixel 8 Pro"]
        #expect(DeviceItem(row).id(typed: "pixel 8 pro") == "google/husky")
        #expect(plain.toggled("google/husky", in: ["phone"]) == ["phone", "google/husky"])
        #expect(plain.toggled(code, in: ["google/husky", "phone"]) == ["phone", code])
        #expect(plain.toggled(pro, in: [code]) == [code, pro])
        #expect(plain.toggled("google/husky", in: [code, "phone", pro]) == ["phone"])
        // A preset is one of the models itself, so it stays beside the others.
        let preset = try #require(results("twins").items.first), other = "samsung/a56x/SM-A566U1"
        #expect(preset.toggled(other, in: ["galaxy-a56"]) == ["galaxy-a56", other])
    }

    @Test func answersThatCannotBeRead() throws {
        func error(_ output: CommandOutput) -> DeviceSearchError? {
            do { _ = try DeviceAnswer.page(output) } catch { return error as? DeviceSearchError }
            return nil
        }
        #expect(error(.init(out: Data(), error: "apksim: unknown option devices\n", status: 2)) == .unsupported)
        #expect(error(.init(out: Data(#"{"format":2,"models":null,"total":0,"devices":[]}"#.utf8))) == .unsupported)
        #expect(error(.init(out: Data("hello".utf8))) == .unsupported)
        #expect(error(.init(out: Data(), error: "apksim devices: no device is called nokia: apksim devices search nokia\n", status: 1))
            == .refused("no device is called nokia: apksim devices search nokia"))
        #expect(try DeviceAnswer.brands(Self.sample("stats")).first == DeviceBrand(brand: "10or", devices: 4))
    }
}
