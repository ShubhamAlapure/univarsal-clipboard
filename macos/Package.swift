// swift-tools-version: 5.9
import PackageDescription

let package = Package(
    name: "UniversalSync",
    platforms: [
        .macOS(.v13)
    ],
    products: [
        .library(
            name: "UniversalSyncCore",
            targets: ["UniversalSyncCore"]
        ),
        .executable(
            name: "UniversalSync",
            targets: ["UniversalSyncApp"]
        )
    ],
    targets: [
        .target(
            name: "UniversalSyncCore",
            path: "Sources/UniversalSyncCore"
        ),
        .executableTarget(
            name: "UniversalSyncApp",
            dependencies: ["UniversalSyncCore"],
            path: "Sources/UniversalSyncApp"
        ),
        .testTarget(
            name: "UniversalSyncCoreTests",
            dependencies: ["UniversalSyncCore"],
            path: "Tests/UniversalSyncCoreTests"
        )
    ]
)
