import SwiftUI

/// The Android app's Cinema motion (CinemaTokens). Springs are given as stiffness and damping, as
/// there; everything they drive is a transform, an opacity or a shape, which the system draws at
/// the screen's own refresh rate.
enum Motion {
    static func spring(_ stiffness: Double, _ damping: Double) -> Animation {
        .interpolatingSpring(mass: 1, stiffness: stiffness, damping: damping, initialVelocity: 0)
    }

    /// Cards lift at once and settle back slower.
    static func card(_ focused: Bool) -> Animation { focused ? .easeIn(duration: 0.085) : .easeOut(duration: 0.23) }
    static func button(_ focused: Bool) -> Animation { focused ? .easeIn(duration: 0.1) : .easeOut(duration: 0.2) }
    static func menu(_ focused: Bool) -> Animation { focused ? .easeIn(duration: 0.075) : .easeOut(duration: 0.15) }
    static let press = Animation.easeOut(duration: 0.08)

    static let menuOpen = Animation.easeOut(duration: 0.22)
    static let menuClose = Animation.easeIn(duration: 0.2)
    static let fade = Animation.linear(duration: 0.15)
    static let playerFade = Animation.linear(duration: 0.3)
    static let skipFade = Animation.linear(duration: 0.4)
    /// Whole screens and panels.
    static let page = spring(150, 30)
    /// A button that widens to show its name.
    static let expand = spring(150, 20)
    static let artwork = Animation.easeInOut(duration: 0.4)
    /// Home gliding to the focused row: most of the way at once, then easing out.
    static let rest = Animation.timingCurve(0.16, 1, 0.3, 1, duration: 1)
    /// Search results sliding over the letters.
    static let keyboard = spring(150, 22)
    /// Rows scrolling to a place.
    static let scroll = spring(100, 20)
}
