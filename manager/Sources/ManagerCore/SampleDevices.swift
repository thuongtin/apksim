import Foundation

/// The demo's catalogue of invented devices, answering the way `apksim devices` does.
public struct SampleDevices: Sendable {
    /// Google's list of model codes has been "fetched".
    public private(set) var models: String?
    private let rows: [DeviceRow]

    public init(count: Int = 420, seed: UInt64 = 21) {
        var rng = SeededGenerator(seed: seed)
        rows = DeviceProfile.all.filter { p in !DeviceProfile.own.contains(p) }.map { p in
            DeviceRow(key: p.id, brand: p.id.hasPrefix("pixel") ? "google" : "samsung",
                      manufacturer: p.id.hasPrefix("pixel") ? "Google" : "Samsung", name: p.name, codename: "demo-\(p.id)",
                      models: ["DEMO-\(p.id.uppercased())"], form: p.form == .fold ? "foldable" : "phone", runnable: true,
                      data: "preset", screen: .init(width: p.width, height: p.height, dpi: Int(p.density * 160)),
                      android17: "reported", fingerprint: false, preset: p.id)
        } + (0..<count).map { n in
            func roll(_ size: Int) -> Int { Int.random(in: 0..<size, using: &rng) }
            let maker = ["Sen", "Lotus", "Acme", "Initech", "Globex", "Umbra", "Hooli", "Vandelay"][roll(8)]
            let form = ["phone", "phone", "phone", "phone", "tablet", "tv", "car"][roll(7)], codename = "\(maker.lowercased())\(n)"
            let screens = form == "phone" ? [(1080, 2400, 420), (1440, 3120, 560), (720, 1600, 280)]
                : form == "tablet" ? [(1600, 2560, 320), (1200, 1920, 240)] : [(1920, 1080, 320)]
            let screen = screens[roll(screens.count)], old = roll(9) == 0
            return DeviceRow(key: "\(maker.lowercased())/\(codename)", brand: maker.lowercased(), manufacturer: maker,
                             name: "\(maker) \(["One", "Note", "Mini", "Pro"][roll(4)]) \(n + 1)", codename: codename,
                             models: (0..<[1, 1, 2, 4][roll(4)]).map { "\(maker.prefix(2).uppercased())-\(1000 + n)\($0 == 0 ? "" : " V\($0)")" },
                             form: form, runnable: !old && (form == "phone" || form == "tablet"),
                             reason: old ? "no arm64-v8a" : form == "tv" ? "a TV" : form == "car" ? "a car's screen" : nil,
                             data: roll(30) == 0 ? "measured" : "catalogue",
                             screen: .init(width: screen.0, height: screen.1, dpi: screen.2),
                             android17: roll(5) == 0 ? "reported" : "assumed", fingerprint: false)
        }
    }

    /// `arguments` are the words after `apksim devices`.
    public mutating func answer(_ arguments: [String]) -> CommandOutput {
        switch arguments.first {
        case "search": return search(Array(arguments.dropFirst()))
        case "stats":
            let brands = Dictionary(grouping: rows, by: \.brand).map { DeviceBrand(brand: $0, devices: $1.count) }
            return Self.json(DeviceStats(format: 1, brands: brands.sorted { $0.brand < $1.brand }))
        case "show":
            guard arguments.count > 1, var row = rows.first(where: { arguments[1] == $0.key || arguments[1].hasPrefix($0.key + "/") }) else {
                return CommandOutput(out: Data(), error: "apksim devices: no such device", status: 1)
            }
            row.device = arguments[1]
            var out = (try? JSONSerialization.jsonObject(with: Self.json(shown(row)).out)) as? [String: Any] ?? [:]
            out["format"] = 1
            return CommandOutput(out: (try? JSONSerialization.data(withJSONObject: out)) ?? Data())
        case "update":
            models = "2026-01-01"
            return CommandOutput(out: Data())
        default: return CommandOutput(out: Data(), error: "apksim devices: usage", status: 2)
        }
    }

    private func search(_ arguments: [String]) -> CommandOutput {
        var words: [String] = [], options: [String: String] = [:], n = 0
        while n < arguments.count {
            let word = arguments[n]
            if ["--runnable", "--json"].contains(word) {
                options[word] = ""
            } else if word.hasPrefix("--") {
                n += 1
                options[word] = arguments[safe: n]
            } else {
                words.append(word.folded)
            }
            n += 1
        }
        let found = rows.map(shown).filter { row in
            let said = ([row.key, row.manufacturer, row.name].compactMap { $0 } + row.models).joined(separator: " ").folded
            return words.allSatisfy(said.contains) && (options["--runnable"] == nil || row.runnable)
                && options["--brand"].map { $0 == row.brand } ?? true && options["--form"].map { $0 == row.form } ?? true
                && options["--data"].map { $0 == row.data } ?? true
        }
        let from = Int(options["--offset"] ?? "") ?? 0, limit = Int(options["--limit"] ?? "") ?? 50
        return Self.json(DevicePage(format: 1, models: models, total: found.count, devices: Array(found.dropFirst(from).prefix(limit))))
    }

    /// Without Google's list only a preset's model code is known.
    private func shown(_ row: DeviceRow) -> DeviceRow {
        var row = row
        if models == nil, row.preset == nil { row.models = [] }
        return row
    }

    private static func json(_ value: some Encodable) -> CommandOutput {
        CommandOutput(out: (try? JSONEncoder().encode(value)) ?? Data())
    }
}
