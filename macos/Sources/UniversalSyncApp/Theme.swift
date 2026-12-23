import SwiftUI

public enum USTheme {
    // Palette specified for Universal Sync
    public static let darkBackground = Color(red: 0x11 / 255.0, green: 0x13 / 255.0, blue: 0x18 / 255.0)
    public static let darkSurface = Color(red: 0x1B / 255.0, green: 0x1E / 255.0, blue: 0x25 / 255.0)
    public static let darkElevated = Color(red: 0x24 / 255.0, green: 0x28 / 255.0, blue: 0x33 / 255.0)
    public static let darkTextPrimary = Color(red: 0xF5 / 255.0, green: 0xF6 / 255.0, blue: 0xF8 / 255.0)
    public static let darkTextSecondary = Color(red: 0xA0 / 255.0, green: 0xA6 / 255.0, blue: 0xB2 / 255.0)

    public static let lightBackground = Color(red: 0xF6 / 255.0, green: 0xF7 / 255.0, blue: 0xF9 / 255.0)
    public static let lightSurface = Color.white
    public static let lightTextPrimary = Color(red: 0x19 / 255.0, green: 0x1B / 255.0, blue: 0x20 / 255.0)
    public static let lightTextSecondary = Color(red: 0x77 / 255.0, green: 0x7E / 255.0, blue: 0x8B / 255.0)

    // Refined blue-violet accent
    public static let accent = Color(red: 0x63 / 255.0, green: 0x66 / 255.0, blue: 0xF1 / 255.0)
    public static let accentSoft = Color(red: 0x63 / 255.0, green: 0x66 / 255.0, blue: 0xF1 / 255.0).opacity(0.14)

    public static func background(_ scheme: ColorScheme) -> Color {
        scheme == .dark ? darkBackground : lightBackground
    }

    public static func surface(_ scheme: ColorScheme) -> Color {
        scheme == .dark ? darkSurface : lightSurface
    }

    public static func elevated(_ scheme: ColorScheme) -> Color {
        scheme == .dark ? darkElevated : Color(red: 0xEE / 255.0, green: 0xF0 / 255.0, blue: 0xF4 / 255.0)
    }

    public static func textPrimary(_ scheme: ColorScheme) -> Color {
        scheme == .dark ? darkTextPrimary : lightTextPrimary
    }

    public static func textSecondary(_ scheme: ColorScheme) -> Color {
        scheme == .dark ? darkTextSecondary : lightTextSecondary
    }
}

public struct USCardModifier: ViewModifier {
    @Environment(\.colorScheme) private var scheme

    public func body(content: Content) -> some View {
        content
            .padding(16)
            .background(
                RoundedRectangle(cornerRadius: 14, style: .continuous)
                    .fill(USTheme.surface(scheme))
                    .shadow(color: .black.opacity(scheme == .dark ? 0.28 : 0.06), radius: 10, x: 0, y: 4)
            )
            .overlay(
                RoundedRectangle(cornerRadius: 14, style: .continuous)
                    .stroke(Color.primary.opacity(scheme == .dark ? 0.07 : 0.06), lineWidth: 1)
            )
    }
}

extension View {
    func usCard() -> some View {
        modifier(USCardModifier())
    }
}
