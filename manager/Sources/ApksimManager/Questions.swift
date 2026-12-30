import ManagerCore
import SwiftUI

/// What is asked before it is done: deleting, replacing a backup, and ending what does not stop by itself. And what did not
/// work after it: a notice is gone after five seconds and has room for one line. And the name of a filter to save.
struct Questions: ViewModifier {
    let store: Store
    @Bindable var interface: Interface
    @State private var filterName = ""

    func body(content: Content) -> some View {
        content
            .alert("Lưu bộ lọc", isPresented: isThere($interface.naming), presenting: interface.naming) { query in
                TextField("Tên", text: $filterName)
                Button("Lưu") { if !filterName.isEmpty { store.saveFilter(query, named: filterName) } }
                    .keyboardShortcut(.defaultAction)
                    .disabled(filterName.isEmpty)
                Button("Hủy", role: .cancel) {}
            }
            .onChange(of: interface.naming) { filterName = "" }
            .box($interface.deleting, \.title) { question in
                Button("Xóa", role: .destructive) { confirm(question, question.toDelete, "Không xóa được", store.delete) }
                Button("Hủy", role: .cancel) {}
            } message: { question in
                Text(lost(question))
            }
            .box($interface.backingUp, \.title) { question in
                Button("Sao lưu", role: .destructive) { confirm(question, question.toBackUp, "Không sao lưu được", store.backUp) }
                Button("Hủy", role: .cancel) {}
            } message: { question in
                Text(Format.replaced(question))
            }
            .box($interface.restoring, \.title) { question in
                Button("Khôi phục", role: .destructive) {
                    confirm(question, question.toRestore, "Không khôi phục được") { $0.forEach(store.restore) }
                }
                Button("Hủy", role: .cancel) {}
            } message: { question in
                Text("\(question.restoreLoses) \(Format.ago(question.going.first?.backup)) sẽ mất, không hoàn tác được.")
            }
            .box($interface.forcing, \.title) { question in
                Button("Buộc dừng", role: .destructive) {
                    let ids = question.toForce(store.stuck)
                    let others = question.notForced(ids, in: store.library.instances)
                    if !others.isEmpty { store.say(others) }
                    store.answered(question)
                    store.stop(ids, force: true)
                }
                Button("Để chạy tiếp", role: .cancel) { store.answered(question) }
                // Nothing is answered, so it is asked again.
                copyButton(question.title, question.whole)
            } message: { question in
                Text(Self.shown(question.why) + "\n\nBuộc dừng có thể mất dữ liệu app chưa kịp ghi.")
            }
            .box($interface.telling, \.title) { failure in
                Button("Đóng") {}.keyboardShortcut(.defaultAction)
                // A button closes an alert, so it is told again: copying is not reading.
                copyButton(failure.title, failure.whole) { store.tellAgain(failure) }
            } message: { failure in
                Text(Self.shown(failure.why))
            }
            // One that gets stuck, or fails, while a box is open is asked or told about after it. The pause lets that box go
            // away and its button do its work first, and keeps a second click from answering the next one.
            .task(id: interface.isAsking ? [] : store.stuck.keys.sorted() + store.failures.map(\.title)) {
                try? await Task.sleep(for: .milliseconds(500))
                guard !Task.isCancelled, !interface.isAsking else { return }
                let question = Question.force(store.stuck, in: store.library.instances)
                if question.going.isEmpty { interface.telling = store.nextFailure() } else { interface.forcing = question }
            }
    }

    /// For every box that says what went wrong. It copies all of it, also what `shown` leaves out.
    private func copyButton(_ title: String, _ whole: String, then: @escaping () -> Void = {}) -> some View {
        Button("Sao chép") {
            interface.pasteboard.clearContents()
            interface.pasteboard.setString("\(title)\n\(whole)", forType: .string)
            then()
        }
        .keyboardShortcut("c", modifiers: [.command, .shift])
    }

    /// An alert does not scroll: one with more than fits the screen loses its end and its buttons. So a very long text is
    /// shown without its middle. The end stays, which is where apksim says what to do.
    static func shown(_ text: String) -> String {
        // Lines as the box wraps them, about 52 letters each.
        var rows: [String] = []
        for line in text.split(separator: "\n", omittingEmptySubsequences: false) {
            var rest = line
            repeat {
                rows.append(String(rest.prefix(52)))
                rest = rest.dropFirst(52)
            } while !rest.isEmpty
            rows[rows.count - 1] += "\n"
        }
        guard rows.count > 32 else { return text }
        return rows.prefix(14).joined() + "\n[... đã lược bớt, bấm \"Sao chép\" để lấy đủ ...]\n\n" + rows.suffix(16).joined().dropLast()
    }

    /// What deleting them takes away.
    private func lost(_ question: Question) -> String {
        let saved = question.backups.count, isOne = question.going.count == 1
        var text = "Danh tính và toàn bộ dữ liệu app trong instance bị xóa hẳn, không hoàn tác được."
        if !isOne { text = question.names + "\n\n" + text }
        if saved > 0 { text += isOne ? " Bản sao lưu của nó cũng bị xóa." : " Bản sao lưu của \(saved) \(Instance.noun(question.backups)) trong số đó cũng bị xóa." }
        if question.left > 0 { text += " \(question.left) instance đang mở hoặc không đọc được sẽ giữ nguyên." }
        return text
    }

    private func confirm(_ question: Question, _ left: ([Instance]) -> Set<String>, _ failed: String, _ run: (Set<String>) -> Void) {
        let now = store.library.instances
        question.confirm(left(now), in: now, failed, run, tell: store.tell)
    }
}

@MainActor private func isThere<Item: Sendable>(_ item: Binding<Item?>) -> Binding<Bool> {
    Binding { item.wrappedValue != nil } set: { if !$0 { item.wrappedValue = nil } }
}

extension View {
    /// An alert while there is something to say. Swift 6.1 cannot make out several with their bindings written in place.
    fileprivate func box<Item: Sendable>(_ item: Binding<Item?>, _ title: (Item) -> String, @ViewBuilder actions: (Item) -> some View,
                                         @ViewBuilder message: (Item) -> some View) -> some View {
        alert(item.wrappedValue.map(title) ?? "", isPresented: isThere(item), presenting: item.wrappedValue, actions: actions, message: message)
    }
}
