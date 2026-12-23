// swift-tools-version: 6.0
import PackageDescription

let package = Package(
    name: "ApksimManager",
    platforms: [.macOS(.v15)],
    targets: [
        // Model, query language, filtering, completion, batch planning. No UI imports, so all of it is unit tested.
        .target(name: "ManagerCore"),
        .executableTarget(name: "ApksimManager", dependencies: ["ManagerCore"]),
        .testTarget(name: "ManagerCoreTests", dependencies: ["ManagerCore"],
                    // What `apksim devices` really answered, shortened.
                    resources: [.copy("Samples")]),
        // What needs a real view: the window they put it in is never shown.
        .testTarget(name: "ApksimManagerTests", dependencies: ["ApksimManager"]),
    ]
)
