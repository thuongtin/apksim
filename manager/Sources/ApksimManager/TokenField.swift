import AppKit
import SwiftUI

/// Chips, a text field and a list of suggestions, all worked from the keyboard: Up and Down choose, Return or Tab
/// accepts, Escape closes, Delete in the empty field removes the last chip. The search and every form use this one.
struct TokenField: View {
    struct Chip: Identifiable, Equatable {
        var id: String
        var prefix = ""
        var title: String
    }

    struct Row: Identifiable, Equatable {
        var id: String
        var title: String
        var detail = ""
        var symbol = ""
        var count: Int?
    }

    var label: String
    var placeholder = ""
    var symbol: String?
    var chips: [Chip]
    @Binding var text: String
    var rows: [Row]
    /// Return takes the first row without pressing Down first.
    var preselects = true
    /// One line that scrolls sideways (the search) rather than chips that wrap (forms).
    var singleLine = false
    var visibleRows = 9
    var focus = 0
    /// Set when the rows are listed elsewhere: it is told which one is highlighted, nil while the field is left alone.
    var elsewhere: ((Int?) -> Void)?
    var opened: () -> Void = {}
    var accept: (Row.ID) -> Void
    var remove: (Chip.ID) -> Void
    var submit: () -> Void = {}

    @State private var isOpen = false
    @State private var highlighted: Int?

    /// The rows can go while one is highlighted: a tag's last instance is deleted in another terminal.
    private var current: Int? {
        rows.isEmpty ? nil : highlighted.map { min($0, rows.count - 1) } ?? (preselects ? 0 : nil)
    }

    var body: some View {
        HStack(spacing: 8) {
            if let symbol { Image(systemName: symbol).foregroundStyle(.secondary).font(.system(size: 15)) }
            if singleLine {
                ChipLine(spacing: 5, typing: typing) {
                    if !chips.isEmpty {
                        ScrollViewReader { scroll in
                            ScrollView(.horizontal, showsIndicators: false) { HStack(spacing: 5) { chipViews } }
                                .defaultScrollAnchor(.trailing)
                                // The anchor does not hold when the window gets narrower: the newest chip lost its button.
                                .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { _ in
                                    if let last = chips.last { scroll.scrollTo(last.id, anchor: .trailing) }
                                }
                        }
                    }
                    field
                }
            } else {
                FlowLayout(spacing: 5) { chipViews; field.frame(minWidth: 110) }
            }
        }
        .padding(.horizontal, 9)
        .padding(.vertical, 4)
        .frame(minHeight: 34)
        .background(.quaternary.opacity(0.5), in: RoundedRectangle(cornerRadius: 8))
        .overlay(RoundedRectangle(cornerRadius: 8).strokeBorder(.quaternary))
        .overlay(alignment: .topLeading) {
            GeometryReader { box in
                if isOpen && !rows.isEmpty && elsewhere == nil { list.offset(y: box.size.height + 4).frame(width: max(box.size.width, 260)) }
            }
        }
        .onChange(of: text) { highlighted = nil }
        .onChange(of: isOpen) { if isOpen { opened() } }
        .onChange(of: isOpen ? current : nil) { _, now in elsewhere?(now) }
    }

    /// What one line keeps for typing. Beside chips it is less: the field scrolls as one types, and a chip cut off has no
    /// button to remove it.
    private var typing: CGFloat { chips.isEmpty ? 140 : 80 }

    /// A form keeps its shape with a hundred proxies chosen: the newest few are shown and the rest are one chip.
    private var folded: [Chip] { singleLine || chips.count <= 7 ? [] : chips.dropLast(6) }

    @ViewBuilder private var chipViews: some View {
        if !folded.isEmpty { chipView(Chip(id: "", title: "\(folded.count) mục khác")) { folded.map(\.id).forEach(remove) } }
        ForEach(chips.dropFirst(folded.count)) { chip in chipView(chip) { remove(chip.id) } }
    }

    private func chipView(_ chip: Chip, _ remove: @escaping () -> Void) -> some View {
        HStack(spacing: 4) {
            if !chip.prefix.isEmpty { Text(chip.prefix).foregroundStyle(.secondary) }
            Text(chip.title)
            Button(action: remove) { Image(systemName: "xmark").font(.system(size: 9, weight: .bold)) }
                .buttonStyle(.plain)
                .foregroundStyle(.secondary)
                .accessibilityLabel("Bỏ \(chip.prefix)\(chip.title)")
        }
        .font(.system(size: 13))
        .lineLimit(1)
        .fixedSize()
        .padding(.horizontal, 8)
        .frame(height: 24)
        .background(.quaternary, in: RoundedRectangle(cornerRadius: 6))
    }

    private var field: some View {
        CommandTextField(text: $text, label: label, placeholder: chips.isEmpty ? placeholder : "", focus: focus,
                         opened: { isOpen = true }, ended: { isOpen = false }, command: handle)
            .frame(height: 24)
    }

    private var list: some View {
        ScrollViewReader { scroll in
            ScrollView {
                VStack(spacing: 0) {
                    ForEach(Array(rows.enumerated()), id: \.element.id) { n, row in
                        HStack(spacing: 9) {
                            RowSymbol(name: row.symbol)
                            Text(row.title)
                            Spacer(minLength: 12)
                            Text(row.detail).foregroundStyle(.secondary).font(.system(size: 12))
                            if let count = row.count {
                                Text("\(count)").monospacedDigit().foregroundStyle(.secondary).frame(minWidth: 30, alignment: .trailing)
                            }
                        }
                        .font(.system(size: 14))
                        .lineLimit(1)
                        .padding(.horizontal, 9)
                        .frame(height: 30)
                        .background(n == current ? Color.accentColor.opacity(0.45) : .clear, in: RoundedRectangle(cornerRadius: 6))
                        .contentShape(Rectangle())
                        .onTapGesture { take(row) }
                        .accessibilityElement(children: .combine)
                        .accessibilityAddTraits(n == current ? [.isButton, .isSelected] : .isButton)
                        .accessibilityAction { take(row) }
                        .id(row.id)
                    }
                }
                .padding(5)
            }
            .frame(height: CGFloat(min(rows.count, visibleRows)) * 30 + 10)
            .onChange(of: current) { if let current { scroll.scrollTo(rows[current].id) } }
        }
        .background(Color(nsColor: .windowBackgroundColor), in: RoundedRectangle(cornerRadius: 10))
        .overlay(RoundedRectangle(cornerRadius: 10).strokeBorder(Color(nsColor: .separatorColor)))
        .shadow(color: .black.opacity(0.45), radius: 14, y: 6)
        .accessibilityElement(children: .contain)
        .accessibilityLabel("Gợi ý \(label)")
    }

    private func take(_ row: Row) {
        accept(row.id)
        highlighted = nil
    }

    private func handle(_ command: CommandTextField.Command) -> Bool {
        switch command {
        case .down, .up:
            guard !rows.isEmpty else { return true }
            if !isOpen {
                isOpen = true
            } else {
                let step = command == .down ? 1 : -1
                highlighted = current.map { ($0 + step + rows.count) % rows.count } ?? (step > 0 ? 0 : rows.count - 1)
            }
        case .enter:
            if isOpen, let current {
                take(rows[current])
            } else {
                submit()
                isOpen = false
            }
        case .tab:
            // An untouched field lets Tab move on to the next one.
            guard isOpen, !text.isEmpty || highlighted != nil, let row = rows[safe: current ?? 0] else { return false }
            take(row)
        case .escape:
            if isOpen { isOpen = false } else if text.isEmpty { return false } else { text = "" }
        case .deleteWhenEmpty:
            guard let last = chips.last else { return false }
            remove(last.id)
        }
        return true
    }
}

/// A borderless NSTextField that reports the keys a suggestion list needs. SwiftUI's TextField keeps some of them.
struct CommandTextField: NSViewRepresentable {
    enum Command { case up, down, enter, tab, escape, deleteWhenEmpty }

    @Binding var text: String
    var label: String
    var placeholder: String
    var focus: Int
    var opened: () -> Void
    var ended: () -> Void
    var command: (Command) -> Bool

    final class Field: NSTextField {
        var clicked: () -> Void = {}

        override func mouseDown(with event: NSEvent) {
            super.mouseDown(with: event)
            clicked()
        }
    }

    @MainActor final class Coordinator: NSObject, NSTextFieldDelegate {
        var parent: CommandTextField
        var focused = 0

        init(_ parent: CommandTextField) { self.parent = parent }

        func controlTextDidChange(_ note: Notification) {
            guard let field = note.object as? NSTextField else { return }
            parent.text = field.stringValue
            parent.opened()
        }

        func controlTextDidEndEditing(_ note: Notification) { parent.ended() }

        func control(_ control: NSControl, textView: NSTextView, doCommandBy selector: Selector) -> Bool {
            guard !textView.hasMarkedText() else { return false }  // an input method is composing
            return switch selector {
            case #selector(NSResponder.moveUp(_:)): parent.command(.up)
            case #selector(NSResponder.moveDown(_:)): parent.command(.down)
            case #selector(NSResponder.insertNewline(_:)): parent.command(.enter)
            case #selector(NSResponder.insertTab(_:)): parent.command(.tab)
            case #selector(NSResponder.cancelOperation(_:)): parent.command(.escape)
            case #selector(NSResponder.deleteBackward(_:)) where textView.string.isEmpty: parent.command(.deleteWhenEmpty)
            default: false
            }
        }
    }

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    func makeNSView(context: Context) -> Field {
        let field = Field()
        field.isBordered = false
        field.drawsBackground = false
        field.focusRingType = .none
        field.font = Style.body
        field.lineBreakMode = .byTruncatingTail
        field.cell?.isScrollable = true
        field.delegate = context.coordinator
        field.setAccessibilityLabel(label)
        field.setContentHuggingPriority(.defaultLow, for: .horizontal)
        field.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        return field
    }

    func updateNSView(_ field: Field, context: Context) {
        context.coordinator.parent = self
        field.clicked = opened
        field.placeholderString = placeholder
        if field.stringValue != text {
            field.stringValue = text
            field.currentEditor()?.selectedRange = NSRange(location: text.utf16.count, length: 0)
        }
        if context.coordinator.focused != focus {
            context.coordinator.focused = focus
            DispatchQueue.main.async { field.window?.makeFirstResponder(field) }
        }
    }
}

/// The search's one line: the chips, then the field, which has what they leave. Chips that would leave it less than
/// `typing` scroll. One layout, not a `ViewThatFits` of a line that scrolls and one that does not: each of those has a
/// field of its own, and the insertion point was lost when Delete made the chips fit again.
struct ChipLine: Layout {
    let spacing: CGFloat
    /// What the field always keeps.
    let typing: CGFloat

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let sizes = subviews.map { $0.sizeThatFits(.unspecified) }
        let whole = sizes.dropLast().reduce(typing) { $0 + $1.width + spacing }
        return CGSize(width: max(proposal.width ?? whole, typing), height: sizes.map(\.height).max() ?? 0)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        var x = bounds.minX
        for view in subviews {
            let left = max(bounds.maxX - x, 0), isField = view == subviews.last
            let width = isField ? left : max(min(view.sizeThatFits(.unspecified).width, left - spacing - typing), 0)
            view.place(at: CGPoint(x: x, y: bounds.midY), anchor: .leading, proposal: .init(width: width, height: bounds.height))
            x += width + spacing
        }
    }
}

/// Left to right, wrapping; the last view takes what is left of its line.
struct FlowLayout: Layout {
    var spacing: CGFloat

    private func place(_ width: CGFloat, _ views: Subviews) -> ([CGRect], CGFloat) {
        var frames: [CGRect] = [], x: CGFloat = 0, y: CGFloat = 0, line: CGFloat = 0
        for (n, view) in views.enumerated() {
            var size = view.sizeThatFits(.unspecified)
            let last = n == views.count - 1
            if last { size.width = 110 }
            if x > 0 && x + size.width > width {
                (x, y, line) = (0, y + line + spacing, 0)
            }
            frames.append(CGRect(x: x, y: y, width: last ? max(width - x, 0) : size.width, height: size.height))
            x += size.width + spacing
            line = max(line, size.height)
        }
        return (frames, y + line)
    }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let width = proposal.width ?? 300
        return CGSize(width: width, height: place(width, subviews).1)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        for (view, frame) in zip(subviews, place(bounds.width, subviews).0) {
            view.place(at: CGPoint(x: bounds.minX + frame.minX, y: bounds.minY + frame.minY),
                       proposal: ProposedViewSize(frame.size))
        }
    }
}
