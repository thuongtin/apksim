import ManagerCore
import SwiftUI

/// A heading that stays, over what scrolls. A scroll view that reaches the toolbar itself leaves its height free twice.
struct PanelScroll<Heading: View, Content: View>: View {
    @ViewBuilder let heading: Heading
    @ViewBuilder let content: Content

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            heading.padding(.horizontal, Space.margin).padding(.vertical, Space.item)
            MarginScroll { content }
        }
    }
}

/// Scrolls between the same margins as what is above it. A scroll bar that is always shown takes its room from the
/// margin, not from the content, whose right edge would move to the left of everything that does not scroll.
struct MarginScroll<Content: View>: View {
    @ViewBuilder let content: Content

    var body: some View {
        GeometryReader { box in
            ScrollView {
                content
                    .frame(width: max(box.size.width - 2 * Space.margin, 0), alignment: .topLeading)
                    .padding(.leading, Space.margin)
                    .padding(.bottom, Space.card)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
        }
    }
}

/// A part of the details under a heading that folds it away, and stays as it was left.
struct Fold<Content: View>: View {
    let title: String
    @Binding var isOpen: Bool
    let content: Content

    init(_ title: String, _ section: Interface.Section, _ interface: Interface, @ViewBuilder content: () -> Content) {
        self.title = title
        _isOpen = interface.isOpen(section)
        self.content = content()
    }

    var body: some View {
        VStack(alignment: .leading, spacing: Space.tight) {
            Button { isOpen.toggle() } label: {
                HStack(spacing: Space.near) {
                    Text(title).font(.groupTitle)
                    Spacer(minLength: 0)
                    Image(systemName: "chevron.right").inIconSquare(10, weight: .semibold).rotationEffect(.degrees(isOpen ? 90 : 0))
                }
                .foregroundStyle(.secondary)
                .frame(height: Size.heading)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityAddTraits(.isHeader)
            .accessibilityValue(isOpen ? "Đang mở rộng" : "Đang thu gọn")
            if isOpen { content }
        }
    }
}

/// One of the two large buttons over the rest.
struct ActionButton: View {
    let action: BatchAction
    let list: [Instance]
    let isMain: Bool
    let store: Store
    let interface: Interface

    var body: some View {
        let count = action.takes(list).count, title = action.title(for: list)
        let button = Button { action.run(Set(list.map(\.id)), store, interface) } label: {
            Label(list.count > 1 && count > 0 ? "\(title) (\(count))" : title, systemImage: action.symbol)
                .lineLimit(1)
                .frame(maxWidth: .infinity)
        }
        .controlSize(.large)
        .disabled(count == 0)
        .help(action.keys.isEmpty ? title : "\(title) (\(action.keys))")
        if isMain { button.buttonStyle(.borderedProminent) } else { button.buttonStyle(.bordered) }
    }
}

/// Those that apply, each with its words and its shortcut.
struct ActionRows: View {
    let actions: [BatchAction]
    let list: [Instance]
    let store: Store
    let interface: Interface

    var body: some View {
        VStack(spacing: 0) {
            ForEach(actions.filter { $0.applies(to: list) }) { action in
                let count = action.takes(list).count
                Button { action.run(Set(list.map(\.id)), store, interface) } label: {
                    HStack(spacing: Space.near) {
                        Image(systemName: action.symbol).inIconSquare()
                        Text(action.title(for: list))
                        Spacer(minLength: Space.near)
                        Group {
                            if count < list.count { Text("\(count) trên \(list.count)").monospacedDigit() }
                            if !action.keys.isEmpty { Text(action.keys) }
                        }
                        .font(.detail)
                        .foregroundStyle(.secondary)
                    }
                    .foregroundStyle(action == .delete ? Color(nsColor: .systemRed) : .primary)
                    .frame(height: Size.row)
                }
                .buttonStyle(RowButtonStyle())
            }
        }
    }
}

/// A line that lights up under the pointer, wider than its words.
struct RowButtonStyle: ButtonStyle {
    @State private var isUnder = false

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .contentShape(Rectangle())
            .background(Color.primary.opacity(configuration.isPressed ? 0.14 : isUnder ? 0.07 : 0), in: RoundedRectangle(cornerRadius: Size.controlRadius).inset(by: -1))
            .onHover { isUnder = $0 }
    }
}

struct StateLine: View {
    let state: RunState
    let text: String

    var body: some View {
        HStack(spacing: Space.near) {
            Image(systemName: state.symbol).font(.system(size: Size.markSymbol)).frame(width: Size.mark).foregroundStyle(Color(nsColor: state.color)).accessibilityHidden(true)
            Text(text).lineLimit(1).foregroundStyle(state == .failed ? Color(nsColor: .systemRed) : .secondary)
        }
        .font(.detail)
        .help(text)
    }
}

/// The device's outline in its proportions, with the app in it.
struct DeviceDrawing: View {
    let screen: (width: Int, height: Int)?
    let symbol: String
    let isLive: Bool

    var body: some View {
        let aspect = screen.map { CGFloat($0.width) / CGFloat($0.height) } ?? 0.46
        let size = aspect > 1 ? CGSize(width: 84, height: 84 / aspect) : CGSize(width: 76 * aspect, height: 76)
        let shape = RoundedRectangle(cornerRadius: 7)
        shape
            .fill(isLive ? Color(nsColor: Style.liveScreen) : .black.opacity(0.28))
            .overlay(shape.strokeBorder(.white.opacity(isLive ? 0.42 : 0.2)))
            .overlay {
                if let icon = Style.icon(symbol) {
                    Image(nsImage: icon).resizable().interpolation(.high).frame(width: 22, height: 22).opacity(isLive ? 1 : 0.6)
                } else {
                    Image(systemName: symbol).font(.system(size: 16)).foregroundStyle(isLive ? .primary : .secondary)
                }
            }
            .frame(width: size.width, height: size.height)
            .accessibilityHidden(true)
    }
}
