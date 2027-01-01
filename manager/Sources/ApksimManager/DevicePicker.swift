import ManagerCore
import SwiftUI

/// The real devices and apksim's own, to choose any number of, or one. The form's field types into it.
struct DevicePicker: View {
    let store: Store
    @Bindable var browser: DeviceBrowser
    @Binding var chosen: [String]
    /// The line the keyboard is on.
    let highlighted: Int?
    /// One is chosen, so nothing offers all that are shown.
    var isSingle = false
    /// Under this a line has no room for all its columns beside the name.
    private static let narrow: CGFloat = 560

    var body: some View {
        VStack(alignment: .leading, spacing: Space.item) {
            filters.disabled(browser.isOld).zIndex(1)
            list
            status.frame(height: Size.control)
        }
    }

    private var filters: some View {
        EndOrUnder {
            HStack(alignment: .top, spacing: Space.near) {
                // Narrower beside the form on a screen on its side.
                BrandField(brands: browser.brands, brand: $browser.search.brand).frame(minWidth: 130, idealWidth: 220, maxWidth: 220)
                Picker("Loại máy", selection: $browser.search.form) {
                    Text("Mọi loại máy").tag(String?.none)
                    ForEach(DeviceSearch.forms, id: \.0) { Text($0.1).tag(String?.some($0.0)) }
                }
                .frame(minWidth: 130, idealWidth: 160, maxWidth: 160)
                Picker("Mức dữ liệu", selection: $browser.search.data) {
                    Text("Mọi mức dữ liệu").tag(DeviceData?.none)
                    ForEach(DeviceData.allCases, id: \.self) { Text($0.title).tag(DeviceData?.some($0)) }
                }
                .frame(minWidth: 150, idealWidth: 200, maxWidth: 200)
            }
            .labelsHidden()
            .frame(height: Size.control, alignment: .top)
            // The brands open over what is below.
            .zIndex(1)
            Toggle("Chỉ máy chạy được", isOn: $browser.search.runnable).frame(height: Size.control)
        }
        .controlSize(.large)
    }

    private var list: some View {
        let picked = Set(chosen)
        return GeometryReader { box in ScrollViewReader { scroll in
            ScrollView {
                LazyVStack(spacing: 0) {
                    ForEach(Array(browser.results.items.enumerated()), id: \.element.id) { n, item in
                        DeviceLine(item: item, picked: picked.intersection(item.ids), isHighlighted: n == highlighted,
                                   isNarrow: box.size.width < Self.narrow) { id in
                            Self.toggle(item, id, &chosen, store)
                        }
                        .onAppear { if n >= browser.results.items.count - 10 { browser.more() } }
                    }
                }
                .padding(Space.tight)
                // As wide with the scroll bar as without it, so that a short list has its columns in the same places.
                .frame(width: max(0, box.size.width - NSScroller.scrollerWidth(for: .regular, scrollerStyle: .legacy)))
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .onChange(of: highlighted) {
                if let item = browser.results.items[safe: highlighted ?? -1] { scroll.scrollTo(item.id) }
            }
            .onChange(of: browser.search) { if let first = browser.results.items.first { scroll.scrollTo(first.id, anchor: .top) } }
        } }
        .background(Color(nsColor: .controlBackgroundColor), in: RoundedRectangle(cornerRadius: Size.controlRadius))
        .overlay(RoundedRectangle(cornerRadius: Size.controlRadius).strokeBorder(.quaternary))
        .overlay {
            if browser.results.items.isEmpty {
                Text(browser.isLooking ? "Đang tìm" : "Không có máy nào khớp").foregroundStyle(.secondary)
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityLabel("Danh sách thiết bị")
    }

    private var status: some View {
        HStack(spacing: Space.near) {
            if let failure = browser.failure {
                Text(failure).foregroundStyle(Color(nsColor: .systemRed)).lineLimit(1).help(failure).textSelection(.enabled)
                Button("Thử lại") { browser.look() }
            } else if browser.isOld {
                Text("Bản apksim này chưa có danh mục máy thật, nên chỉ có danh sách máy cũ")
            } else {
                Text("\(browser.results.total.formatted(.number.locale(Locale(identifier: "vi_VN")))) máy").monospacedDigit()
            }
            ProgressView().controlSize(.small).opacity(browser.isLooking ? 1 : 0)
            Spacer()
            if !browser.results.hasModels {
                Button(browser.isUpdating ? "Đang tải mã model" : "Tải danh sách mã model") { browser.update() }
                    .disabled(browser.isUpdating)
                    .help("Tải danh sách của Google về máy này, để tìm và chọn được theo mã model")
            }
            if !isSingle {
                Button("Chọn \(open.count) máy đang hiện") {
                    store.know(open.compactMap { $0.profile($0.id) })
                    chosen += open.map(\.id)
                }
                .disabled(open.isEmpty || !browser.isCurrent)
            }
        }
        .foregroundStyle(.secondary)
        .controlSize(.large)
    }

    /// The lines that are here and can still be chosen, as many as one batch takes.
    private var open: [DeviceItem] {
        let picked = Set(chosen)
        return Array(browser.results.items.filter { $0.refusal == nil && picked.isDisjoint(with: $0.ids) }
            .prefix(max(0, BatchPlan.most - chosen.count)))
    }

    /// `id` is one of the line's: the device, or one model of it.
    static func toggle(_ item: DeviceItem, _ id: String, _ chosen: inout [String], _ store: Store) {
        guard item.refusal == nil, let profile = item.profile(id) else { return }
        store.know([profile])
        chosen = item.toggled(id, in: chosen)
    }
}

/// The second view at the far end of the first one's line, or under it when the line has no room for both.
private struct EndOrUnder: Layout {
    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let (first, second) = sizes(subviews), line = first.width + Space.near + second.width
        let width = proposal.width ?? line
        if width >= line { return CGSize(width: width, height: max(first.height, second.height)) }
        // The first may be narrower than it asks to be.
        let narrowed = subviews[0].sizeThatFits(ProposedViewSize(width: width, height: nil))
        return CGSize(width: max(width, narrowed.width, second.width), height: narrowed.height + Space.near + second.height)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        let (first, second) = sizes(subviews), fits = bounds.width >= first.width + Space.near + second.width
        let own = fits ? .unspecified : ProposedViewSize(width: bounds.width, height: nil)
        subviews[0].place(at: bounds.origin, proposal: own)
        let end = fits ? CGPoint(x: bounds.maxX - second.width, y: bounds.minY) : CGPoint(x: bounds.minX, y: bounds.minY + subviews[0].sizeThatFits(own).height + Space.near)
        subviews[1].place(at: end, proposal: .unspecified)
    }

    private func sizes(_ subviews: Subviews) -> (CGSize, CGSize) {
        (subviews[0].sizeThatFits(.unspecified), subviews[1].sizeThatFits(.unspecified))
    }
}

private struct DeviceLine: View {
    let item: DeviceItem
    let picked: Set<String>
    let isHighlighted: Bool
    /// The level of data goes under the name, which the columns would leave no room for.
    let isNarrow: Bool
    let toggle: (String) -> Void

    var body: some View {
        let known = item.known(picked)
        return HStack(spacing: Space.near) {
            Image(systemName: picked.isEmpty ? "circle" : "checkmark.circle.fill")
                .inIconSquare(17)
                .foregroundStyle(picked.isEmpty ? Color.secondary : Color.accentColor)
                .opacity(item.refusal == nil ? 1 : 0)
            RowSymbol(name: item.form.symbol)
            VStack(alignment: .leading, spacing: 2) {
                Text(item.title)
                Text(item.refusal ?? subtitle(known)).font(.note).foregroundStyle(.secondary)
            }
            .help(item.refusal ?? subtitle(known))
            Spacer(minLength: Space.near)
            if item.refusal == nil, item.models.count > 1 { models.frame(width: isNarrow ? 110 : 150) }
            VStack(alignment: .trailing, spacing: 2) {
                Text(verbatim: known.screen.map { "\($0.width) x \($0.height)" } ?? "").monospacedDigit()
                Text(verbatim: known.screen.map { "\($0.dpi) dpi" } ?? "").font(.note).foregroundStyle(.secondary).monospacedDigit()
            }
            .frame(width: 100, alignment: .trailing)
            if !isNarrow {
                VStack(alignment: .leading, spacing: 2) {
                    Text(known.data?.title ?? "Máy của apksim")
                    Text(known.android17Assumed ? "Android 17: giả định" : "").font(.note).foregroundStyle(.secondary)
                }
                .frame(width: 155, alignment: .leading)
            }
        }
        .font(.main)
        .lineLimit(1)
        .padding(.horizontal, Space.near)
        .frame(height: Size.tallRow)
        .background(isHighlighted ? Color.accentColor.opacity(0.45) : .clear, in: RoundedRectangle(cornerRadius: Size.controlRadius))
        .contentShape(Rectangle())
        .opacity(item.refusal == nil ? 1 : 0.5)
        .onTapGesture { toggle(item.id) }
        .accessibilityElement(children: .contain)
        .accessibilityLabel(item.title)
        .accessibilityAddTraits(picked.isEmpty ? .isButton : [.isButton, .isSelected])
        .accessibilityAction { toggle(item.id) }
    }

    /// The line under the name. A built-in device has no maker, so `about` may be empty.
    private func subtitle(_ known: DeviceItem) -> String {
        isNarrow ? [about, data(known)].filter { !$0.isEmpty }.joined(separator: ", ") : about
    }

    private func data(_ known: DeviceItem) -> String {
        (known.data?.title ?? "Máy của apksim") + (known.android17Assumed ? ", Android 17: giả định" : "")
    }

    /// Who makes it and what else it is known by.
    private var about: String {
        ([item.maker] + (item.models.count == 1 ? [item.models[0].name] : [item.codename])).filter { !$0.isEmpty }.joined(separator: ", ")
    }

    private var models: some View {
        let names = item.models.filter { picked.contains($0.id) }.map(\.name)
        return Menu(names.isEmpty ? "\(item.models.count) mã model" : names.joined(separator: ", ")) {
            ForEach(item.models) { model in
                Toggle(model.name, isOn: Binding { picked.contains(model.id) } set: { _ in toggle(model.id) })
            }
        }
        .menuStyle(.borderlessButton)
        .accessibilityLabel("Mã model của \(item.title)")
    }
}

/// One of a thousand brands: typed, not scrolled to.
struct BrandField: View {
    let brands: [Choice]
    @Binding var brand: String?
    @State private var text = ""

    var body: some View {
        TokenField(label: "Hãng", placeholder: "Mọi hãng", chips: brand.map { [.init(id: $0, title: $0)] } ?? [], text: $text,
                   rows: Completion.rank(brands, text, limit: 60).map { .init(id: $0.id, title: $0.title, detail: $0.detail, symbol: "building.2") },
                   accept: { id in (brand, text) = (id, "") }, remove: { _ in brand = nil })
    }
}
