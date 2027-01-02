// swift-tools-version: 5.9
// truly_ios_calls on the iPhone (2026-12-27): PushKit and CallKit
// (TrulyIosCalls).
import PackageDescription

let package = Package(
    name: "truly_ios_calls",
    platforms: [
        .iOS("15.0"),
    ],
    products: [
        .library(name: "truly-ios-calls", targets: ["truly_ios_calls"])
    ],
    dependencies: [],
    targets: [
        .target(
            name: "truly_ios_calls",
            dependencies: [],
            resources: [
                .process("PrivacyInfo.xcprivacy")
            ]
        )
    ]
)
