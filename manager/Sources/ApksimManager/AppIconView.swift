import SwiftUI

/// An app's icon at any size: its own picture, or its symbol on a tile whose colour is always the same for one app.
struct AppIconView: View {
    let symbol: String
    let app: String
    let size: CGFloat

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: size * 0.22, style: .continuous)
        Group {
            if let icon = Style.icon(symbol) {
                Image(nsImage: icon).resizable().interpolation(.high)
            } else {
                shape.fill(Self.tile(app)).overlay {
                    Image(systemName: symbol).font(.system(size: size * 0.46, weight: .medium)).foregroundStyle(.white)
                }
            }
        }
        .frame(width: size, height: size)
        .accessibilityHidden(true)
    }

    private static func tile(_ app: String) -> Color {
        let sum = app.unicodeScalars.reduce(0) { ($0 &* 31 &+ Int($1.value)) % 1009 }
        return Color(hue: Double(sum % 12) / 12, saturation: 0.55, brightness: 0.55)
    }
}
