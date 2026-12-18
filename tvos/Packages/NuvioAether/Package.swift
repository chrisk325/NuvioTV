// swift-tools-version: 6.1
//
// NuvioAether: AetherEngine (https://github.com/superuser404notfound/AetherEngine, LGPL-3.0 with an
// App Store exception) behind a small API of Nuvio's own, built as a DYNAMIC framework.
//
// Why a separate dynamic framework: the app also links MPVKit, whose FFmpeg is linked into the app
// executable. AetherEngine calls avcodec_* / avformat_* as ordinary symbols; statically linked into
// the app, those calls would bind to mpv's FFmpeg. Linked here instead, they bind to AetherEngine's
// own AetherLib* frameworks (two-level namespace), so both players keep their own FFmpeg.
// The app never imports AetherEngine itself.
import PackageDescription

let package = Package(
    name: "NuvioAether",
    platforms: [.tvOS("17.4")],
    products: [
        .library(name: "NuvioAether", type: .dynamic, targets: ["NuvioAether"]),
    ],
    dependencies: [
        // Every optional component on, so the engine plays everything it can: TrueHD Atmos and
        // DTS:X with heights, Dolby Vision Profile 7 FEL (dual layer and FEL curves), and Dolby
        // Vision Profile 5 / 10.0 stills.
        .package(
            url: "https://github.com/superuser404notfound/AetherEngine",
            exact: "7.84.0",
            traits: [
                "TrueHDObjectAudio",
                "DTSXObjectAudio",
                "DualLayerDolbyVision",
                "DolbyVisionFelCurves",
                "DolbyVisionStillReshaping",
            ]
        ),
    ],
    targets: [
        .target(
            name: "NuvioAether",
            dependencies: [.product(name: "AetherEngine", package: "AetherEngine")],
            swiftSettings: [.swiftLanguageMode(.v5)]
        ),
    ]
)
