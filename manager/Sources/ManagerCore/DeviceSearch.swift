import Foundation

/// How much is known of a real device, best first. The words claim no more than that: none is the real one.
public enum DeviceData: String, CaseIterable, Codable, Sendable {
    case preset, measured, catalogue, name

    public var title: String {
        switch self {
        case .preset: "Đủ nhất"
        case .measured: "Đo từ máy thật"
        case .catalogue: "Google Play công bố"
        case .name: "Chỉ có tên"
        }
    }
}

/// One device as `apksim devices search --json` and `show --json` give it.
public struct DeviceRow: Codable, Hashable, Sendable {
    public struct Screen: Codable, Hashable, Sendable { public var width, height, dpi: Int }

    public var key: String
    public var brand: String
    public var manufacturer: String?
    public var name: String?
    public var codename: String?
    public var models: [String]
    public var form: String
    public var runnable: Bool
    /// Why it does not run.
    public var reason: String?
    public var data: String
    public var screen: Screen?
    /// "reported" when it was seen on Android 17, which apksim runs; else that is assumed.
    public var android17: String?
    /// Whether a whole one from the real device is known.
    public var fingerprint: Bool?
    /// The name it is best run by.
    public var preset: String?
    /// Only from `show`: the name as apksim keeps it, with the model code when that is not the usual one.
    public var device: String?
}

public struct DevicePage: Codable, Sendable {
    public var format: Int
    /// When Google's list of model codes was fetched; nil before that.
    public var models: String?
    public var total: Int
    public var devices: [DeviceRow]
}

public struct DeviceBrand: Codable, Hashable, Sendable {
    public var brand: String
    public var devices: Int
}

struct DeviceStats: Codable { var format: Int, brands: [DeviceBrand] }

/// What a command wrote, and how it ended.
public struct CommandOutput: Sendable {
    public var out: Data
    public var error: String
    public var status: Int32

    public init(out: Data, error: String = "", status: Int32 = 0) { (self.out, self.error, self.status) = (out, error, status) }
}

public enum DeviceSearchError: Error, Hashable, LocalizedError {
    /// This apksim has no catalogue, or one whose answers this app cannot read.
    case unsupported
    case refused(String)

    public var errorDescription: String? {
        switch self {
        case .unsupported: "Bản apksim này chưa có danh mục máy thật"
        case .refused(let why): why
        }
    }
}

/// Reads the answers of `apksim devices`.
public enum DeviceAnswer {
    static let format = 1

    public static func page(_ output: CommandOutput) throws -> DevicePage { try read(output, \.format) }
    public static func brands(_ output: CommandOutput) throws -> [DeviceBrand] { try (read(output, \.format) as DeviceStats).brands }

    /// The device `show` was asked for, as an instance keeps it.
    public static func profile(_ output: CommandOutput) throws -> DeviceProfile {
        struct Format: Decodable { var format: Int }
        let _: Format = try read(output, \.format)
        let row: DeviceRow = try read(output, { _ in format }), id = row.device ?? row.key
        guard let profile = DeviceItem(row).profile(id) else { throw DeviceSearchError.refused("Không rõ kích thước màn hình") }
        return profile
    }

    /// Nothing on success but the end of the command: `update` answers for a person.
    public static func done(_ output: CommandOutput) throws { if output.status != 0 { throw failure(output) } }

    private static func read<T: Decodable>(_ output: CommandOutput, _ version: (T) -> Int) throws -> T {
        try done(output)
        guard let value = try? JSONDecoder().decode(T.self, from: output.out), version(value) == format else {
            throw DeviceSearchError.unsupported
        }
        return value
    }

    private static func failure(_ output: CommandOutput) -> DeviceSearchError {
        // An apksim from before the catalogue takes the word for an option of a launch, or for an APK.
        if output.error.contains("unknown option devices") || output.error.contains("'devices' is not a command") { return .unsupported }
        let line = output.error.split(separator: "\n").last.map(String.init) ?? "apksim không trả lời (mã \(output.status))"
        return .refused(line.replacing(#/^apksim devices: /#, with: ""))
    }
}

/// What is looked for in the catalogue of real devices.
public struct DeviceSearch: Hashable, Sendable {
    public static let page = 50
    /// The forms the filter offers; the catalogue's "foldable" is only among the presets.
    public static let forms = [("phone", "Điện thoại"), ("foldable", "Máy gập"), ("tablet", "Tablet"), ("tv", "TV"),
                               ("watch", "Đồng hồ"), ("car", "Ô tô"), ("desktop", "Máy tính")]

    public var text = ""
    public var brand: String?
    public var form: String?
    public var data: DeviceData?
    public var runnable = true

    public init() {}

    /// The words after `apksim devices`. "search" is always said, since a first word like "show" or "update" would be a
    /// command, and no word may look like an option.
    public func arguments(offset: Int = 0) -> [String] {
        let words = text.printable().split(separator: " ").map { String($0.drop { $0 == "-" }) }.filter { !$0.isEmpty }
        var out = ["search"] + words
        if let brand { out += ["--brand", brand] }
        if let form { out += ["--form", form] }
        if let data { out += ["--data", data.rawValue] }
        if runnable { out.append("--runnable") }
        return out + ["--limit", "\(Self.page)", "--offset", "\(offset)", "--json"]
    }

    /// apksim's own shapes, and all it had before the catalogue, that are looked for too.
    public func own(_ profiles: [DeviceProfile]) -> [DeviceProfile] {
        guard brand == nil, data == nil else { return [] }
        let form = form == "foldable" ? "fold" : form
        let open = profiles.filter { form == nil || $0.form.rawValue == form }
        let choices = open.map { Choice(id: $0.id, title: $0.name, aliases: [$0.id]) }
        let ids = Completion.rank(choices, text.trimmingCharacters(in: .whitespaces)).map(\.id)
        return ids.compactMap { id in open.first { $0.id == id } }
    }
}

/// One line of the list: a device of the catalogue, or one of apksim's own shapes.
public struct DeviceItem: Identifiable, Hashable, Sendable {
    public struct Model: Identifiable, Hashable, Sendable {
        public var name: String
        /// What `--device` takes for it.
        public var id: String
    }

    /// What `--device` takes: the name of a preset, or the catalogue's of the device this line is about.
    public let id: String
    public let title: String
    public let maker: String
    public let codename: String
    public let form: DeviceProfile.Form
    public let screen: DeviceRow.Screen?
    /// nil for apksim's own.
    public let data: DeviceData?
    public let android17Assumed: Bool
    /// Why it cannot be chosen.
    public let refusal: String?
    public private(set) var models: [Model]
    private let fingerprint: Bool
    /// The preset that is this device, on the catalogue's own line of it.
    let preset: String?
    /// On a preset's line, the catalogue's (at most one): its other models are known from there, not from the preset.
    private var catalogue: [DeviceItem] = []

    public init(_ row: DeviceRow) {
        id = row.key
        preset = row.preset == row.key ? nil : row.preset
        // Whichever of its names it is run by, a folding device is the preset, with the preset's model.
        let folding = DeviceProfile.all.first { $0.id == row.preset && $0.form == .fold && $0.id != row.key }
        codename = row.codename ?? ""
        title = row.name ?? (codename.isEmpty ? row.key : codename)
        maker = row.manufacturer ?? row.brand
        form = switch row.form {
        case _ where folding != nil: .fold
        case "foldable": .fold
        case "pc": .desktop
        default: DeviceProfile.Form(rawValue: row.form) ?? .phone
        }
        screen = row.screen
        data = DeviceData(rawValue: row.data)
        android17Assumed = row.android17 == "assumed"
        fingerprint = row.fingerprint ?? false
        refusal = !row.runnable ? Self.words(row.reason) : row.screen == nil ? "Không rõ kích thước màn hình"
            : folding.map { "Máy gập: hãy dùng dòng \($0.name) mức \(DeviceData.preset.title)" }
        // A preset is one model of its device; the others are run by the catalogue's name.
        models = row.models.map { Model(name: $0, id: row.key == row.preset ? row.key : "\(row.key)/\($0)") }
    }

    public init(_ own: DeviceProfile) {
        (id, title, maker, codename, form) = (own.id, own.name, "", "", own.form)
        screen = .init(width: own.width, height: own.height, dpi: Int((own.density * 160).rounded()))
        (data, android17Assumed, refusal, models, fingerprint, preset) = (nil, false, nil, [], false, nil)
    }

    /// The catalogue has a preset's device too: they are one line, with the model codes of both.
    mutating func take(_ other: DeviceItem) {
        guard other.refusal == nil else { return }
        models += other.models.filter { m in !models.contains { $0.name == m.name } }
        catalogue = [other]
    }

    /// What is known of `ids` of this line: another model than the preset's has the catalogue's screen and level.
    public func known(_ ids: some Collection<String>) -> DeviceItem {
        ids.isEmpty || ids.contains(id) ? self : catalogue.first ?? self
    }

    /// Every id this line can be chosen as.
    public var ids: [String] { [id] + models.map(\.id).filter { $0 != id } }

    /// What typing `text` and pressing Return means: a whole model code is that model, anything else the device, and so
    /// is the code of one that has no other.
    public func id(typed text: String) -> String {
        models.count == 1 ? id : models.first { $0.name.folded == text.trimmingCharacters(in: .whitespaces).folded }?.id ?? id
    }

    /// `chosen` after a click on `id`, one of `ids`. A click on a chosen line leaves none of its models chosen.
    public func toggled(_ id: String, in chosen: [String]) -> [String] {
        if chosen.contains(id) { return chosen.filter { $0 != id } }
        if id == self.id, chosen.contains(where: ids.contains) { return chosen.filter { !ids.contains($0) } }
        // The device's own name means its usual model, so a model that is picked takes its place.
        let isModel = models.contains { $0.id == self.id }
        return chosen.filter { isModel || $0 != self.id } + [id]
    }

    /// The device as the library keeps it, or nil without a screen. `id` is one of `ids`, or as `show` gave it.
    public func profile(_ id: String) -> DeviceProfile? {
        if id != self.id, let other = catalogue.first { return other.profile(id) }
        guard let screen else { return nil }
        // BRAND/DEVICE/MODEL, where MODEL may have a slash of its own.
        let parts = id.split(separator: "/", maxSplits: 2).map(String.init)
        let model = parts.count == 3 ? parts[2] : (models.first { $0.id == id } ?? (models.count == 1 ? models[0] : nil))?.name
        var profile = DeviceProfile(id, parts.count == 3 && parts[2] != title ? "\(title) (\(parts[2]))" : title, screen.width, screen.height,
                                    Double(screen.dpi) / 160, form)
        if let data {
            profile.real = .init(maker: maker, codename: codename, model: model, data: data,
                                 android17Assumed: android17Assumed, fingerprint: fingerprint)
        }
        return profile
    }

    /// apksim's reasons are English and few; one that is new is shown as it came.
    static func words(_ reason: String?) -> String {
        guard let reason else { return "apksim không chạy được máy này" }
        for (start, words) in [
            ("no arm64-v8a", "Không có arm64-v8a: apksim chỉ nạp thư viện ARM 64 bit"),
            ("a TV", "TV: hãy dùng máy TV của apksim"), ("a watch", "Đồng hồ: hãy dùng máy Đồng hồ của apksim"),
            ("a car's screen", "Ô tô: hãy dùng máy Màn hình ô tô của apksim"),
            ("a computer", "Máy tính: hãy dùng máy Máy tính của apksim"),
            ("the catalogue does not say what kind", "Danh mục không ghi đây là loại máy gì"),
            ("the catalogue has no screen", "Danh mục không có kích thước màn hình"),
            ("its screen is outside what apksim draws", "Màn hình ngoài cỡ apksim vẽ được"),
            ("Google's list has its names", "Chỉ có tên và mã, không có màn hình và chip"),
        ] where reason.hasPrefix(start) { return words }
        return reason
    }
}

/// The pages that have come for one search, as one list.
public struct DeviceResults: Sendable {
    public private(set) var items: [DeviceItem] = []
    /// How many match, with those not fetched yet.
    public private(set) var total = 0
    /// Where the next page starts; nil after the last one.
    public private(set) var next: Int? = 0
    /// Google's list of model codes is on this Mac.
    public private(set) var hasModels = true

    /// `own` are apksim's shapes that match.
    public init(own: [DeviceProfile] = []) {
        items = own.map(DeviceItem.init)
        total = items.count
    }

    public mutating func add(_ page: DevicePage) {
        let start = next ?? 0
        if start == 0 {
            total += page.total
            // The presets lead the catalogue, and apksim's own shapes come after them.
            let lead = page.devices.prefix { $0.key == $0.preset }
            items = lead.map(DeviceItem.init) + items
            merge(page.devices.dropFirst(lead.count))
        } else {
            merge(page.devices[...])
        }
        hasModels = page.models != nil
        let reached = start + page.devices.count
        next = page.devices.isEmpty || reached >= page.total ? nil : reached
    }

    private mutating func merge(_ rows: ArraySlice<DeviceRow>) {
        for item in rows.map(DeviceItem.init) {
            if let known = items.firstIndex(where: { $0.id == item.preset ?? item.id }) {
                if item.preset != nil { items[known].take(item) }
                total -= 1
            } else {
                items.append(item)
            }
        }
    }
}
