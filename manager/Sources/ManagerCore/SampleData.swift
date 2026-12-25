import Foundation

/// The same sequence for the same seed, so screenshots and tests see the same library.
public struct SeededGenerator: RandomNumberGenerator, Sendable {
    private var state: UInt64

    public init(seed: UInt64) { state = seed }

    public mutating func next() -> UInt64 {  // SplitMix64
        state &+= 0x9E37_79B9_7F4A_7C15
        var z = state
        z = (z ^ (z >> 30)) &* 0xBF58_476D_1CE4_E5B9
        z = (z ^ (z >> 27)) &* 0x94D0_49BB_1331_11EB
        return z ^ (z >> 31)
    }
}

/// An invented library for `--demo` and the tests: no real app, person or server.
public enum SampleData {
    public static let apps = [
        ("com.example.lotusshop", "Shop Sen", "bag"), ("com.example.quickchat", "Quick Chat", "message"),
        ("com.example.clipbox", "Clipbox", "play.rectangle"), ("com.example.foodrun", "Giao Cơm", "takeoutbag.and.cup.and.straw"),
        ("com.example.ridenow", "Ride Now", "car"), ("com.example.pocketbank", "Pocket Bank", "creditcard"),
        ("com.example.travelmap", "Travel Map", "map"), ("com.example.photolab", "Photo Lab", "camera"),
        ("com.example.newsdaily", "Tin Sáng", "newspaper"), ("com.example.fitlog", "Fit Log", "figure.run"),
        ("com.example.storekeeper", "Quản Kho", "shippingbox"), ("com.example.musicbar", "Music Bar", "music.note"),
    ].map { AppInfo(id: $0, name: $1, apk: "/Demo/\($0.split(separator: ".").last!).apk", symbol: $2) }

    /// A library with every sample app, older builds of some, one that nothing uses and one that is damaged.
    public static func apks() -> [KeptAPK] {
        var all = apps.enumerated().map { n, app in
            var one = apk(app.apk, package: app.id, label: app.name, version: "\(n % 4 + 1).\(n * 3 % 10).\(n)", days: Double(n * n) / 3)
            one.icon = app.symbol
            return one
        }
        for (n, app) in apps.prefix(3).enumerated() {
            var old = apk("/Demo/\(app.id.split(separator: ".").last!)-old.apk", package: app.id, label: app.name, version: "0.\(9 - n)", days: 40 + Double(n) * 30)
            old.icon = app.symbol
            all.append(old)
        }
        all.append(apk("/Demo/weather.apk", package: "com.example.weather", label: "Dự báo thời tiết", version: "2026.12-beta", days: 12))
        var damaged = apk("/Demo/damaged.apk", package: "", label: "", version: "", days: 90)
        (damaged.apk, damaged.package, damaged.label, damaged.version, damaged.file) = (nil, nil, nil, nil, nil)
        damaged.error = "files were taken out of it or put into it"
        return all + [damaged]
    }

    public static func apk(_ path: String, package: String, label: String, version: String, days: Double) -> KeptAPK {
        let sum = path.unicodeScalars.reduce(5381) { ($0 * 33 + Int($1.value)) % 1_000_003 }
        return KeptAPK(id: String(format: "%08x", sum) + String(repeating: "0", count: 56), apk: path, file: URL(filePath: path).lastPathComponent,
                       used: Date().timeIntervalSince1970 - days * 86400 - 600, bytes: Double(4_000_000 + sum * 180 % 170_000_000),
                       package: package, label: label, version: version, versionCode: sum % 9000)
    }

    public static let categories = ["Bản phát hành", "Bản thử", "Hồi quy", "Hiệu năng", "Trình diễn", "Đào tạo", "Lưu trữ"]
    static let tags = ["smoke", "ưu tiên", "chờ xem lại", "đã kiểm", "màn hình lớn", "tiếng Việt", "tiếng Anh", "ngoại tuyến",
                       "dữ liệu mẫu", "tạm dừng"]
    private static let devices = ["phone", "galaxy-s25", "galaxy-a56", "galaxy-s25-ultra", "pixel-10-pro-fold", "tablet",
                                  "galaxy-z-fold7", "galaxy-z-flip7", "galaxy-s25-plus", "tv"]

    /// Instances as `apksim instance list` would answer with them.
    public static func rows(count: Int = 340, seed: UInt64 = 7, now: Date = Date()) -> [Row] {
        var rng = SeededGenerator(seed: seed)
        var numbers: [String: Int] = [:]
        var places = places
        return (0..<count).map { n in
            // Squaring the roll gives a few apps and devices most of the instances, as in a real library.
            func skewed(_ size: Int) -> Int {
                let x = Double.random(in: 0..<1, using: &rng)
                return Int(x * x * Double(size))
            }
            func roll(_ size: Int) -> Int { Int.random(in: 0..<size, using: &rng) }
            let app = apps[skewed(apps.count)], device = devices[skewed(devices.count)]
            numbers[app.id, default: 0] += 1
            let new = NewInstance(
                apk: app.apk, name: "\(app.name) \(String(format: "%03d", numbers[app.id]!))", device: device,
                locale: "vi-VN", timezone: "Asia/Ho_Chi_Minh",
                category: roll(100) < 88 ? categories[skewed(categories.count)] : nil,
                tags: Array(tags.shuffled(using: &rng).prefix([0, 1, 1, 2, 2, 3].randomElement(using: &rng)!)))
            var row = row(String(format: "i%010x", n + 1), new, package: app.id, now: now, using: &rng)
            if roll(6) == 0 { row.details!.note = "Dùng dữ liệu mẫu số 2 khi kiểm lại." }
            row.details!.created = now.timeIntervalSince1970 - 6_000_000
            row.details!.opened = now.timeIntervalSince1970 - Double.random(in: 40_000...5_000_000, using: &rng)
            // Documentation names only (RFC 2606). One that has a proxy is never open: apksim cannot use it yet.
            if roll(100) < 12 {
                row.details!.proxy = Proxy(scheme: n % 4 == 0 ? "http" : "socks5",
                                           host: String(format: "px-%02d.proxy.example", 1 + roll(max(4, count / 12))),
                                           port: n % 4 == 0 ? 8080 : 1080)
                row.details!.blocked = "proxy"
                return row
            }
            switch roll(1000) {
            case 0..<85: run(&row, port: 50_000 + n, place: places.popLast(), at: now.addingTimeInterval(-Double.random(in: 60...30_000, using: &rng)))
            case 85..<105:
                crash(&row, code: [10, 11, 134, 12].randomElement(using: &rng)!)
            default: break
            }
            return row
        }
    }

    /// A new, closed instance.
    public static func row(_ id: String, _ new: NewInstance, package: String, now: Date = Date(),
                           using rng: inout some RandomNumberGenerator) -> Row {
        let hex = Array("0123456789abcdef"), letters = Array("0123456789ABCDEFGHJKLMNPRSTVWXYZ")
        let identity = Identity(serial: "R" + String((0..<10).map { _ in letters.randomElement(using: &rng)! }),
                                androidID: String((0..<16).map { _ in hex.randomElement(using: &rng)! }),
                                locale: new.locale, timezone: new.timezone)
        return Row(id: id, state: "stopped", details: Row.Details(
            name: new.name, app: Row.App(package: package, apk: new.apk), device: new.device,
            identity: new.kind == nil ? identity : Identity(serial: nil, androidID: nil), slot: id,
            category: new.category, tags: new.tags, note: "", created: now.timeIntervalSince1970, log: "", data: "", adb: new.adb ?? true,
            kept: true, kind: new.kind))
    }

    /// Sixteen of them can be emulators of the adb server at once.
    public static let places = Array(stride(from: 5554, through: 5584, by: 2))

    /// A new start. `place` is its emulator place, nil when all are taken.
    public static func run(_ row: inout Row, port: Int, place: Int? = nil, at: Date = Date()) {
        row.state = "running"
        row.details!.port = port
        row.details!.pid = port
        row.details!.firstFrameMs = 380
        row.details!.opened = at.timeIntervalSince1970
        row.details!.exit = nil
        row.details!.adbSerial = row.details!.adb == false ? nil : place.map { "emulator-\($0)" } ?? "localhost:\(port + 1)"
    }

    public static func crash(_ row: inout Row, code: Int) {
        row.state = "failed"
        row.details!.exit = Row.Exit(code: code, reason: nil)
    }

    public static func library(count: Int = 340, seed: UInt64 = 7, now: Date = Date()) -> Library {
        var rng = SeededGenerator(seed: seed &+ 1)
        let instances = rows(count: count, seed: seed, now: now).map { row in
            var i = Instance(row)
            i.dataMB = .random(in: 12...420, using: &rng)
            i.memoryMB = i.state == .running ? .random(in: 180...620, using: &rng) : 0
            return i
        }
        return Library(apps: apps, categories: categories.map(Category.init), instances: instances)
    }
}
