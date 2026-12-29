import SwiftUI

// The command-line SDK includes the State property wrapper but not the Xcode macro plug-in.
typealias ViewState<Value> = SwiftUI.State<Value>

extension Color {
    static func adaptive(_ light: UInt32, _ dark: UInt32) -> Color {
        Color(
            nsColor: NSColor(name: nil) { appearance in
                let rgb = appearance.bestMatch(from: [.aqua, .darkAqua]) == .darkAqua ? dark : light
                return NSColor(
                    srgbRed: CGFloat(rgb >> 16 & 255) / 255,
                    green: CGFloat(rgb >> 8 & 255) / 255,
                    blue: CGFloat(rgb & 255) / 255, alpha: 1)
            })
    }
    static let pine = adaptive(0x116E56, 0x83D8B7)
    static let wash = adaptive(0xF7F8F6, 0x212422)
    static let sidebar = adaptive(0xF0F1EE, 0x252825)
    static let sheet = adaptive(0xFFFFFF, 0x1C1E1D)
    static let picked = adaptive(0xD6E8DF, 0x2E4D40)
    static let dimmed = adaptive(0x636965, 0xB5BBB6)
    static let faint = adaptive(0xE0E3DF, 0x3C403C)
    static let warn = adaptive(0x965117, 0xFEC771)

    static func cover(_ name: String) -> Color {
        switch name {
        case "moss": .adaptive(0x517D62, 0x77A184)
        case "clay": .adaptive(0xB1664B, 0xCE8369)
        case "blue": .adaptive(0x526F8E, 0x779AC1)
        case "plum": .adaptive(0x855D77, 0xB189A2)
        case "sand": .adaptive(0x82775C, 0xCBB993)
        case "honey": .adaptive(0xC18A32, 0xDCAA58)
        default: .dimmed
        }
    }
}

@MainActor func leafCount(_ count: Int) -> String {
    if UIString.shared.language == .en { return count == 1 ? "1 page" : "\(count) pages" }
    let noun: String
    switch (count % 100, count % 10) {
    case (11...14, _): noun = "листов"
    case (_, 1): noun = "лист"
    case (_, 2...4): noun = "листа"
    default: noun = "листов"
    }
    return "\(count) \(noun)"
}

struct ToolStyle: ButtonStyle {
    @Environment(\.isEnabled) private var enabled
    @ViewState private var hovered = false
    var highlighted = false

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(size: 13, weight: .medium))
            .foregroundStyle(highlighted ? .white : Color.primary)
            .padding(.horizontal, 9)
            .frame(minWidth: 32, minHeight: 32)
            .background {
                RoundedRectangle(cornerRadius: 9)
                    .fill(
                        highlighted
                            ? Color(red: 0.07, green: 0.41, blue: 0.32)
                            : (configuration.isPressed || hovered) && enabled ? Color.primary.opacity(0.07) : .clear
                    )
            }
            .opacity(enabled ? (configuration.isPressed ? 0.64 : 1) : 0.4)
            .contentShape(Rectangle())
            .onHover { hovered = $0 }
    }
}

struct Tool: View {
    let title: String
    let icon: String
    var label: Bool
    var primary: Bool
    var action: () -> Void

    init(
        _ title: String, _ icon: String, label: Bool = false, primary: Bool = false,
        action: @escaping () -> Void
    ) {
        self.title = title
        self.icon = icon
        self.label = label
        self.primary = primary
        self.action = action
    }

    var body: some View {
        Button(action: action) {
            HStack(spacing: 6) {
                Image(systemName: icon).font(.system(size: 15, weight: .medium))
                if label { Text(title).lineLimit(1) }
            }
        }
        .buttonStyle(ToolStyle(highlighted: primary))
        .accessibilityLabel(title)
        .help(title)
    }
}

struct BookIcon: View {
    var color: String
    var edge: CGFloat = 19

    var body: some View {
        RoundedRectangle(cornerRadius: edge * 0.14)
            .fill(Color.cover(color).gradient)
            .overlay(alignment: .leading) {
                Rectangle().fill(Color.black.opacity(0.16)).frame(width: max(1, edge * 0.055))
                    .padding(.leading, edge * 0.14)
            }
            .overlay(alignment: .trailing) {
                Capsule().fill(.white.opacity(0.33)).frame(width: edge * 0.045)
                    .padding(.trailing, edge * 0.11).padding(.vertical, edge * 0.1)
            }
            .frame(width: edge * 0.74, height: edge)
            .accessibilityHidden(true)
    }
}

struct Thumbnail: View {
    @Environment(Notebook.self) var book
    let leaf: Leaf
    @ViewState private var image: NSImage?
    @ViewState private var failed = false

    var body: some View {
        Group {
            if let image {
                Image(nsImage: image).resizable().interpolation(.high).scaledToFit()
                    .shadow(color: .black.opacity(0.14), radius: 3, y: 1.5)
            } else if failed {
                Image(systemName: "photo.badge.exclamationmark").foregroundStyle(.secondary)
                    .help(tr("Не удалось открыть миниатюру"))
            } else {
                RoundedRectangle(cornerRadius: 2).fill(Color.primary.opacity(0.035)).aspectRatio(
                    0.71, contentMode: .fit)
            }
        }
        .task(id: leaf.contentID) {
            failed = false
            image = nil
            do {
                let result = try await book.thumbnail(leaf)
                if !Task.isCancelled { image = result }
            } catch {
                if !Task.isCancelled { failed = true }
            }
        }
    }
}
