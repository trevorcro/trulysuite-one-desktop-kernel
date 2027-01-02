// swift-tools-version: 5.9
// truly_arcore on the iPhone (2026-12-16): ARKit's world tracking for the
// Camera's AR sphere (TrulyArCorePlugin). The same code as
// ../truly_arcore.podspec.
import PackageDescription

let package = Package(
    name: "truly_arcore",
    platforms: [
        .iOS("13.0")
    ],
    products: [
        .library(name: "truly-arcore", targets: ["truly_arcore"])
    ],
    dependencies: [],
    targets: [
        .target(
            name: "truly_arcore",
            dependencies: [],
            linkerSettings: [
                .linkedFramework("ARKit"),
                .linkedFramework("AVFoundation"),
                .linkedFramework("CoreImage"),
                .linkedFramework("CoreVideo"),
                .linkedFramework("ImageIO"),
            ]
        )
    ]
)
