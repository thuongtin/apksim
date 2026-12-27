import ManagerCore
import Observation
import SwiftUI

/// What the window says over its list, for as long as it says it.
@MainActor @Observable
final class NoticeCenter {
    private(set) var all = Notices() {
        // One that goes from under the pointer does not say that the pointer left it. A pointer that is still over the others
        // holds them again as soon as it moves.
        didSet { if oldValue.shown.contains(where: { all[$0.id] == nil }) { isHeld = false } }
    }
    /// The pointer is on them: somebody is reading, or about to click.
    @ObservationIgnored var isHeld = false

    @ObservationIgnored private var breakdowns = Breakdowns()
    /// The one that tells of the breakdowns.
    @ObservationIgnored private var broken: Int?

    /// Answers its id.
    @discardableResult
    func say(_ title: String, _ kind: Notice.Kind = .done, detail: String? = nil, action: Notice.Action? = nil) -> Int {
        let id = all.add(kind, title, detail: detail, action: action)
        announce([title, detail].compactMap(\.self).joined(separator: ". "), urgent: kind == .error)
        if let lasts = all[id]?.lasts {
            Task {
                try? await Task.sleep(for: .seconds(lasts))
                while isHeld, all[id] != nil { try? await Task.sleep(for: .seconds(1)) }
                close(id)
            }
        }
        return id
    }

    func close(_ id: Int) {
        guard all[id] != nil else { return }
        all.close(id)
        if id == broken {
            breakdowns.clear()
            broken = nil
        }
    }

    func closeAll() {
        for notice in all.shown where notice.kind != .busy { close(notice.id) }
    }

    /// Tells of instances that broke since it last looked. The list and the details say it too, for as long as it is so.
    func look(at instances: [Instance], shortNames: [String: String] = [:]) {
        guard breakdowns.see(instances) else { return }
        if let broken { all.close(broken) }
        broken = breakdowns.notice(in: instances, shortNames: shortNames).map { say($0.title, .error, detail: $0.detail, action: $0.action) }
    }

    /// For VoiceOver, which does not notice by itself what comes up beside its cursor.
    func announce(_ words: String, urgent: Bool = false) {
        var words = AttributedString(words)
        words.accessibilitySpeechAnnouncementPriority = urgent ? .high : .default
        AccessibilityNotification.Announcement(words).post()
    }
}
