import AppKit
import ManagerCore
import Testing
@testable import ApksimManager

/// Quitting while apps are being added, and the pointer that keeps notices up.
@MainActor @Suite struct LeavingTests {
    private func quit(_ reason: OSType? = nil) -> NSAppleEventDescriptor {
        let event = NSAppleEventDescriptor(eventClass: kCoreEventClass, eventID: kAEQuitApplication, targetDescriptor: .currentProcess(),
                                           returnID: AEReturnID(kAutoGenerateReturnID), transactionID: AETransactionID(kAnyTransactionID))
        if let reason { event.setAttribute(NSAppleEventDescriptor(typeCode: reason), forKeyword: kAEQuitReason) }
        return event
    }

    @Test func onlyTheSystemQuitsWithoutAsking() {
        for reason in [kAEQuitAll, kAEShutDown, kAERestart, kAEReallyLogOut] { #expect(Leaving.isBySystem(quit(reason))) }
        // The Dock's gives no reason.
        #expect(!Leaving.isBySystem(quit()))
    }

    @Test func quittingLosesSomethingOnlyWhileAppsAreLeft() async throws {
        let backend = try Refusing([]), store = Store(backend, NoSettings()), leaving = Leaving(store, Interface())
        #expect(!leaving.loses)
        backend.isHeld = true
        store.adder.add(batches(["a", "b"]), opens: false)
        #expect(leaving.loses)
        backend.isHeld = false
        try await wait { store.adder.job == nil }
        #expect(!leaving.loses)
    }

    @Test func whatIsLeftIsWhatIsNotThereYet() async throws {
        let backend = try Refusing([]), store = Store(backend, NoSettings())
        #expect(store.adder.left == 0)
        backend.isHeld = true
        store.adder.add(batches(["a", "b", "c"]), opens: false)
        try await wait { store.adder.job?.entries[0].phase == .creating }
        #expect(store.adder.left == 3)
        backend.isHeld = false
        try await wait { store.adder.job == nil }
        #expect(store.adder.left == 0)
    }

    // MARK: The pointer over the notices

    @Test func aNoticeThatGoesDoesNotKeepLaterOnesUp() {
        let center = NoticeCenter()
        func holds(_ gone: () -> Void) -> Bool {
            center.isHeld = true
            gone()
            return center.isHeld
        }
        let one = center.say("một", .error)
        center.say("hai", .error)
        // One that comes changes nothing.
        #expect(holds { center.say("ba") })
        #expect(!holds { center.close(one) })
        #expect(!holds { center.closeAll() } && center.all.shown.isEmpty)
        // Pushed out by newer ones.
        for n in 1...Notices.most { center.say("\(n)") }
        #expect(!holds { center.say("thêm") })
        // The same error again takes the place of the first.
        center.say("lỗi", .error)
        #expect(!holds { center.say("lỗi", .error) })
    }

    @Test func theCardOfTheAddingDoesNotEither() async throws {
        let backend = try Refusing([]), store = Store(backend, NoSettings())
        backend.refusals["/b.apk"] = "x"
        store.adder.add(batches(["a", "b"]), opens: false)
        try await wait { store.adder.job?.isOver == true }
        store.notices.isHeld = true
        store.adder.close()
        #expect(!store.notices.isHeld)
        // And when it goes by itself.
        backend.isHeld = true
        store.adder.add(batches(["c"]), opens: false)
        store.notices.isHeld = true
        backend.isHeld = false
        try await wait { store.adder.job == nil }
        #expect(!store.notices.isHeld)
    }
}
