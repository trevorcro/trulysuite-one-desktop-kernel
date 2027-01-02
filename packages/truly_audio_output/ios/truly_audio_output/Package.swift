// swift-tools-version: 5.9
// truly_audio_output on the iPhone (2026-12-22): iOS's route picker
// (TrulyAudioOutputPlugin).
import PackageDescription

let package = Package(
    name: "truly_audio_output",
    platforms: [
        .iOS("15.0"),
    ],
    products: [
        .library(name: "truly-audio-output", targets: ["truly_audio_output"])
    ],
    dependencies: [],
    targets: [
        .target(
            name: "truly_audio_output",
            dependencies: [],
            resources: [
                .process("PrivacyInfo.xcprivacy")
            ]
        )
    ]
)
