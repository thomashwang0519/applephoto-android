// swift-tools-version: 5.10
import PackageDescription

let package = Package(
    name: "MacPhotosServer",
    platforms: [
        .macOS(.v13)
    ],
    products: [
        .library(name: "PhotosServerCore", targets: ["PhotosServerCore"]),
        .executable(name: "MacPhotosServer", targets: ["MacPhotosServer"])
    ],
    targets: [
        .target(
            name: "PhotosServerCore",
            linkerSettings: [
                .linkedFramework("Photos"),
                .linkedFramework("Network"),
                .linkedFramework("CoreImage"),
                .linkedFramework("ImageIO"),
                .linkedLibrary("sqlite3"),
                .linkedLibrary("z")
            ]
        ),
        .executableTarget(
            name: "MacPhotosServer",
            dependencies: ["PhotosServerCore"],
            exclude: ["Info.plist"],
            linkerSettings: [
                .linkedFramework("AppKit"),
                .linkedFramework("SwiftUI"),
                .linkedFramework("ServiceManagement"),
                .unsafeFlags([
                    "-Xlinker", "-sectcreate",
                    "-Xlinker", "__TEXT",
                    "-Xlinker", "__info_plist",
                    "-Xlinker", "Sources/MacPhotosServer/Info.plist"
                ])
            ]
        ),
        .testTarget(
            name: "PhotosServerTests",
            dependencies: ["PhotosServerCore"]
        )
    ]
)
