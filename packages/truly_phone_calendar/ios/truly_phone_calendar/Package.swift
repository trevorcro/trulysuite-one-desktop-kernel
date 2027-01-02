// swift-tools-version: 5.9
// truly_phone_calendar on the iPhone (2026-12-25): the phone's calendar read
// through EventKit (TrulyPhoneCalendarPlugin). The same code as
// ../truly_phone_calendar.podspec.
import PackageDescription

let package = Package(
    name: "truly_phone_calendar",
    platforms: [
        .iOS("13.0")
    ],
    products: [
        .library(name: "truly-phone-calendar", targets: ["truly_phone_calendar"])
    ],
    dependencies: [],
    targets: [
        .target(
            name: "truly_phone_calendar",
            dependencies: [],
            linkerSettings: [
                .linkedFramework("EventKit")
            ]
        )
    ]
)
