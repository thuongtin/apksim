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
    /// Return takes the first row without pressing Down first, unless something is chosen and nothing typed: then what is
    /// chosen stays as it is, and Return is the form's.
    var preselects = true
    /// One line that scrolls sideways (the search) rather than chips that wrap (forms).
    var singleLine = false
    var visibleRows = 9
    var listWidth: CGFloat = 260
    var focus = 0
    /// The list closes once a row is taken: it would cover what is filled in next. A click in the field, typing and the
    /// arrows bring it back.
    var closesOnTake = false
    /// Each new number closes the list: what it was open for was chosen somewhere else.
    var close = 0
    var typing: CommandTextField.Typing?
    /// Set when the rows are listed elsewhere: it is told whether they are wanted now, and which one is highlighted.
    var elsewhere: ((Listing) -> Void)?
    /// In a box with something beside it, which draws the box around both.
    var isBare = false
    var opened: () -> Void = {}
    var accept: (Row.ID) -> Void
    var remove: (Chip.ID) -> Void
    /// Return with no row to take.
    var submit: () -> Void = {}

    struct Listing: Equatable {
        var isOpen = false
        var highlighted: Int?
    }

    @State private var isOpen = false
    @State private var highlighted: Int?
    @Environment(\.listsStayInView) private var listsStayInView

    private var isTyped: Bool { text.contains { !$0.isWhitespace } }

    /// The rows can go while one is highlighted: a tag's last instance is deleted in another terminal.
    private var current: Int? {
        rows.isEmpty ? nil : highlighted.map { min($0, rows.count - 1) } ?? (preselects && (isTyped || chips.isEmpty) ? 0 : nil)
    }

    var body: some View {
        HStack(spacing: Space.near) {
            if let symbol { Image(systemName: symbol).inIconSquare().foregroundStyle(.secondary) }
            if singleLine {
                ChipLine(spacing: Space.tight, typing: room) {
                    if !chips.isEmpty {
                        ScrollViewReader { scroll in
                            ScrollView(.horizontal, showsIndicators: false) { HStack(spacing: Space.tight) { chipViews } }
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
                FlowLayout(spacing: Space.tight) { chipViews; field.frame(minWidth: 110) }
            }
        }
        .padding(.leading, chips.isEmpty || symbol != nil ? Space.near : Self.chipGap)
        .padding(.trailing, Space.near)
        .padding(.vertical, Self.chipGap)
        .frame(minHeight: Size.control)
        .modifier(ControlBox(isShown: !isBare))
        .overlay(alignment: .topLeading) {
            GeometryReader { box in
                if isOpen && !rows.isEmpty && elsewhere == nil {
                    let place = place(box.size.height, listsStayInView ? box.bounds(of: .scrollView) : nil)
                    list(place.rows).offset(y: place.y).frame(width: max(box.size.width, listWidth))
                }
            }
        }
        .preference(key: ListIsOpen.self, value: isOpen && !rows.isEmpty)
        .onChange(of: text) { highlighted = nil }
        .onChange(of: close) { isOpen = false }
        .onChange(of: isOpen) {
            typing?.isOpen = isOpen
            if isOpen { opened() }
        }
        .onChange(of: Listing(isOpen: isOpen, highlighted: isOpen ? current : nil), initial: true) { _, now in elsewhere?(now) }
    }

    /// Between a chip and the box around it, on every side.
    private static let chipGap: CGFloat = 3, chipHeight = Size.control - 2 * chipGap

    /// What one line keeps for typing. Beside chips it is less, as the field scrolls while one types, and before that only
    /// the insertion point's place: the narrowest search shows a filter whole.
    private var room: CGFloat { chips.isEmpty ? 140 : text.isEmpty ? 12 : 80 }

    /// A form keeps its shape with a hundred proxies chosen: the newest few are shown and the rest are one chip.
    private var folded: [Chip] { singleLine || chips.count <= 7 ? [] : chips.dropLast(6) }

    @ViewBuilder private var chipViews: some View {
        if !folded.isEmpty { chipView(Chip(id: "", title: "\(folded.count) mục khác")) { folded.map(\.id).forEach(remove) } }
        ForEach(chips.dropFirst(folded.count)) { chip in chipView(chip) { remove(chip.id) } }
    }

    private func chipView(_ chip: Chip, _ remove: @escaping () -> Void) -> some View {
        HStack(spacing: Space.tight) {
            if !chip.prefix.isEmpty { Text(chip.prefix).foregroundStyle(.secondary) }
            Text(chip.title)
            Button(action: remove) { Image(systemName: "xmark").font(.system(size: 9, weight: .bold)) }
                .buttonStyle(.plain)
                .foregroundStyle(.secondary)
                .accessibilityLabel("Bỏ \(chip.prefix)\(chip.title)")
        }
        .font(.detail)
        .lineLimit(1)
        .truncationMode(.middle)
        .padding(.horizontal, Space.near)
        .frame(height: Self.chipHeight)
        .background(.quaternary, in: RoundedRectangle(cornerRadius: Size.controlRadius - 2))
    }

    private var field: some View {
        CommandTextField(text: $text, label: label, placeholder: chips.isEmpty ? placeholder : "", focus: focus, typing: typing,
                         opened: { isOpen = true }, ended: { isOpen = false }, command: handle)
            .frame(height: Self.chipHeight)
    }

    /// Where the list goes and how many rows it shows: under the field, or over it when what is `seen` of the scroll
    /// view has too little under and more over. On the roomier side it shows as many rows as fit, and scrolls the rest.
    private func place(_ height: CGFloat, _ seen: CGRect?) -> (y: CGFloat, rows: Int) {
        let under = height + Space.tight
        guard let seen else { return (under, visibleRows) }
        func tall(_ n: Int) -> CGFloat { CGFloat(n) * Size.row + 2 * Space.tight }
        let wanted = min(rows.count, visibleRows), below = seen.maxY - under, above = -seen.minY - Space.tight
        let isOver = tall(wanted) > below && above > below
        let fits = max(1, min(wanted, Int(((isOver ? above : below) - tall(0)) / Size.row)))
        return (isOver ? -Space.tight - tall(fits) : under, fits)
    }

    private func list(_ visibleRows: Int) -> some View {
        SuggestionList(label: label, rows: rows, current: current, visibleRows: visibleRows, take: take)
    }

    private func take(_ row: Row) {
        accept(row.id)
        highlighted = nil
        if closesOnTake { isOpen = false }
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
            guard isOpen, isTyped || highlighted != nil, let row = rows[safe: current ?? 0] else { return false }
            take(row)
        case .backtab: return false
        case .escape:
            if isOpen { isOpen = false } else if text.isEmpty { return false } else { text = "" }
        case .deleteWhenEmpty:
            guard let last = chips.last else { return false }
            remove(last.id)
        }
        return true
    }
}

extension EnvironmentValues {
    /// A field in a scroll view keeps its list where it can be seen: what hangs out of one is cut off, and a list does
    /// not make it any longer.
    @Entry var listsStayInView = false
}

private struct ListIsOpen: PreferenceKey {
    static let defaultValue = false
    static func reduce(value: inout Bool, nextValue: () -> Bool) { value = value || nextValue() }
}

/// Over the fields after it, and over those before it too while its list is open: the list may go either way.
private struct OpenListOnTop: ViewModifier {
    let order: Double
    @State private var isOpen = false

    func body(content: Content) -> some View {
        content.onPreferenceChange(ListIsOpen.self) { isOpen = $0 }.zIndex(isOpen ? 100 : order)
    }
}

extension View {
    func fieldOrder(_ order: Double) -> some View { modifier(OpenListOnTop(order: order)) }
}

/// The rows under a field, wherever they are drawn.
struct SuggestionList: View {
    let label: String
    let rows: [TokenField.Row]
    let current: Int?
    var visibleRows = 9
    let take: (TokenField.Row) -> Void

    var body: some View {
        ScrollViewReader { scroll in
            ScrollView {
                // There may be hundreds of APKs, and each has an icon to draw.
                LazyVStack(spacing: 0) {
                    ForEach(Array(rows.enumerated()), id: \.element.id) { n, row in
                        // A few words are shown whole. More than that, a path, gives way to the name.
                        let isShort = row.detail.count <= 28
                        HStack(spacing: Space.near) {
                            RowSymbol(name: row.symbol)
                            Text(row.title).truncationMode(.middle).layoutPriority(isShort ? 0 : 1)
                            Spacer(minLength: Space.item)
                            Text(row.detail).truncationMode(.middle).foregroundStyle(.secondary).font(.note).help(row.detail)
                                .fixedSize(horizontal: isShort, vertical: false)
                                .frame(minWidth: isShort ? nil : 80, alignment: .trailing)  // enough of a path to tell it by
                            if let count = row.count {
                                Text("\(count)").monospacedDigit().foregroundStyle(.secondary).fixedSize().frame(minWidth: 30, alignment: .trailing)
                            }
                        }
                        .font(.main)
                        .lineLimit(1)
                        .padding(.horizontal, Space.near)
                        .frame(height: Size.row)
                        .background(n == current ? Color.accentColor.opacity(0.45) : .clear, in: RoundedRectangle(cornerRadius: Size.controlRadius))
                        .contentShape(Rectangle())
                        .onTapGesture { take(row) }
                        .accessibilityElement(children: .combine)
                        .accessibilityAddTraits(n == current ? [.isButton, .isSelected] : .isButton)
                        .accessibilityAction { take(row) }
                        .id(row.id)
                    }
                }
                .padding(Space.tight)
            }
            .frame(height: CGFloat(min(rows.count, visibleRows)) * Size.row + 2 * Space.tight)
            // Return takes the highlighted row, so it is in sight: also in a list opened again after Escape, which has kept
            // it, and in one the form's scrolling made shorter.
            .onChange(of: current, initial: true) { show(current, scroll) }
            .onChange(of: visibleRows) { show(current, scroll) }
        }
        .background(Color(nsColor: .windowBackgroundColor), in: RoundedRectangle(cornerRadius: Size.cardRadius))
        .overlay(RoundedRectangle(cornerRadius: Size.cardRadius).strokeBorder(Color(nsColor: .separatorColor)))
        .shadow(color: .black.opacity(0.45), radius: 14, y: 6)
        .accessibilityElement(children: .contain)
        .accessibilityLabel("Gợi ý \(label)")
    }

    private func show(_ current: Int?, _ scroll: ScrollViewProxy) {
        if let row = current.flatMap({ rows[safe: $0] }) { scroll.scrollTo(row.id) }
    }
}

/// A borderless NSTextField that reports the keys a suggestion list needs. SwiftUI's TextField keeps some of them.
struct CommandTextField: NSViewRepresentable {
    enum Command { case up, down, enter, tab, backtab, escape, deleteWhenEmpty }

    @Binding var text: String
    var label: String
    var placeholder: String
    /// Each new number is one request for the insertion point.
    var focus: Int
    /// From whoever makes the field anew, as the toolbar does for another width: nil is a field that stays.
    var typing: Typing?
    var size: CGFloat = 14
    var opened: () -> Void
    var ended: () -> Void
    var command: (Command) -> Bool

    /// What a field that takes another one's place has to know.
    @MainActor final class Typing {
        /// The request that was met last.
        fileprivate var met = 0
        /// Where somebody was typing in the field that went.
        fileprivate var range: NSRange?
        /// Whether the rows are listed. A field that is taken away says nothing more, so it stays as it was then.
        fileprivate var isOpen = false
    }

    /// While somebody types, the field editor lies over the field and takes its clicks, so it is one that says so.
    fileprivate final class Editor: NSTextView {
        override func mouseDown(with event: NSEvent) {
            ((delegate as AnyObject?) as? Field)?.clicked()
            super.mouseDown(with: event)
        }
    }

    /// It keeps nothing of its own: AppKit copies cells bit by bit, and would not count a reference held here.
    private final class Cell: NSTextFieldCell {
        override func fieldEditor(for controlView: NSView) -> NSTextView? { (controlView as? Field)?.editor }
    }

    final class Field: NSTextField {
        override class var cellClass: AnyClass? {
            get { Cell.self }
            set {}
        }

        var clicked: () -> Void = {}
        fileprivate lazy var editor: Editor = {
            let editor = Editor()
            editor.isFieldEditor = true
            return editor
        }()
        fileprivate var typing = Typing()
        private var wanted: Int?
        /// Where the insertion point was a moment ago: a field loses it just before it is taken out of the window.
        private var ended: NSRange?

        /// Now, or once it is in a window: a busy start can ask before that.
        fileprivate func takeFocus(_ request: Int) {
            guard typing.met != request, wanted != request else { return }
            wanted = request
            DispatchQueue.main.async { self.focusIfWanted() }
        }

        private func focusIfWanted() {
            guard let window else { return }
            let range = window.firstResponder === window ? typing.range : nil
            typing.range = nil
            guard wanted != nil || range != nil else { return }
            if let wanted { typing.met = wanted }
            wanted = nil
            window.makeFirstResponder(self)
            guard let range else { return }
            currentEditor()?.selectedRange = range
            if typing.isOpen { clicked() }
        }

        override func textDidEndEditing(_ note: Notification) {
            ended = (note.object as? NSTextView)?.selectedRange()
            DispatchQueue.main.async { self.ended = nil }
            super.textDidEndEditing(note)
        }

        override func viewWillMove(toWindow new: NSWindow?) {
            if new == nil, let ended { typing.range = ended }
            super.viewWillMove(toWindow: new)
        }

        override func viewDidMoveToWindow() {
            super.viewDidMoveToWindow()
            DispatchQueue.main.async { self.focusIfWanted() }
        }

        override func mouseDown(with event: NSEvent) {
            super.mouseDown(with: event)
            clicked()
        }
    }

    @MainActor final class Coordinator: NSObject, NSTextFieldDelegate {
        var parent: CommandTextField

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
            case #selector(NSResponder.insertBacktab(_:)): parent.command(.backtab)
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
        field.font = .systemFont(ofSize: size)
        field.lineBreakMode = .byTruncatingTail
        field.cell?.isScrollable = true
        field.delegate = context.coordinator
        if let typing { field.typing = typing }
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
        field.takeFocus(focus)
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

/// Left to right, wrapping; the last view takes what is left of its line, and none is wider than a line.
struct FlowLayout: Layout {
    var spacing: CGFloat

    private func place(_ width: CGFloat, _ views: Subviews) -> ([CGRect], CGFloat) {
        var frames: [CGRect] = [], x: CGFloat = 0, y: CGFloat = 0, line: CGFloat = 0
        for (n, view) in views.enumerated() {
            var size = view.sizeThatFits(.unspecified)
            let last = n == views.count - 1
            if last { size.width = 110 }
            size.width = min(size.width, width)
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
