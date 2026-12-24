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
            .alert("Lưu bộ lọc", isPresented: $interface.namingFilter) {
                TextField("Tên", text: $filterName)
                Button("Lưu") { if !filterName.isEmpty { store.saveFilter(named: filterName) } }
                    .keyboardShortcut(.defaultAction)
                    .disabled(filterName.isEmpty)
                Button("Hủy", role: .cancel) {}
            }
            .onChange(of: interface.namingFilter) { filterName = "" }
            .alert(interface.deleting?.title ?? "",
                   isPresented: Binding { interface.deleting != nil } set: { if !$0 { interface.deleting = nil } },
                   presenting: interface.deleting) { question in
                Button("Xóa", role: .destructive) { confirm(question, question.toDelete, "Không xóa được", store.delete) }
                Button("Hủy", role: .cancel) {}
            } message: { question in
                let saved = question.backups.count
                Text((question.going.count > 1 ? question.names + "\n\n" : "") + "Danh tính và toàn bộ dữ liệu app trong instance bị xóa hẳn, không hoàn tác được."
                    + (saved == 0 ? "" : question.going.count == 1 ? " Bản sao lưu của nó cũng bị xóa." : " Bản sao lưu của \(saved) máy ảo Android trong số đó cũng bị xóa.")
                    + (question.left > 0 ? " \(question.left) instance đang mở hoặc không đọc được sẽ giữ nguyên." : ""))
            }
            .alert(interface.backingUp?.title ?? "",
                   isPresented: Binding { interface.backingUp != nil } set: { if !$0 { interface.backingUp = nil } },
                   presenting: interface.backingUp) { question in
                Button("Sao lưu", role: .destructive) { confirm(question, question.toBackUp, "Không sao lưu được", store.backUp) }
                Button("Hủy", role: .cancel) {}
            } message: { question in
                Text(Format.replaced(question))
            }
            .alert(interface.restoring?.title ?? "",
                   isPresented: Binding { interface.restoring != nil } set: { if !$0 { interface.restoring = nil } },
                   presenting: interface.restoring) { question in
                Button("Khôi phục", role: .destructive) {
                    confirm(question, question.toRestore, "Không khôi phục được") { $0.forEach(store.restore) }
                }
                Button("Hủy", role: .cancel) {}
            } message: { question in
                Text("Mọi thứ trong máy ảo này sau lần sao lưu \(Format.ago(question.going.first?.backup)) sẽ mất, không hoàn tác được.")
            }
            .alert(interface.forcing?.title ?? "",
                   isPresented: Binding { interface.forcing != nil } set: { if !$0 { interface.forcing = nil } },
                   presenting: interface.forcing) { question in
                Button("Buộc dừng", role: .destructive) {
                    let ids = question.toForce(store.stuck)
                    let others = question.notForced(ids, in: store.library.instances)
                    if !others.isEmpty { store.say(others) }
                    store.answered(question)
                    store.stop(ids, force: true)
                }
                Button("Để chạy tiếp", role: .cancel) { store.answered(question) }
            } message: { question in
                Text(question.why + "\n\nBuộc dừng có thể mất dữ liệu app chưa kịp ghi.")
            }
            .alert(interface.telling?.title ?? "",
                   isPresented: Binding { interface.telling != nil } set: { if !$0 { interface.telling = nil } },
                   presenting: interface.telling) { _ in
                Button("Đóng") {}.keyboardShortcut(.defaultAction)
            } message: { failure in
                Text(failure.why)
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

    private func confirm(_ question: Question, _ left: ([Instance]) -> Set<String>, _ failed: String, _ run: (Set<String>) -> Void) {
        let now = store.library.instances
        question.confirm(left(now), in: now, failed, run, tell: store.tell)
    }
}
