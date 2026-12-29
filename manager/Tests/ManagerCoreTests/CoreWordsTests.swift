import Foundation
import Testing
@testable import ManagerCore

struct CoreWordsTests {
    private func said(_ text: String, of id: String? = nil) -> String { CoreWords.said(text, of: id) }

    @Test func whatApksimSaysIsShownInVietnamese() {
        for (theirs, ours) in [
            ("not opened: APKSIM_BROWSER_PROXY is not a valid proxy address: use http, https or socks5://HOST:PORT with a host name, full IPv4 or bracketed IPv6, without credentials",
             "Không mở: APKSIM_BROWSER_PROXY không hợp lệ. Dùng http, https hoặc socks5://HOST:PORT với tên máy chủ, IPv4 đủ bốn số hoặc IPv6 trong ngoặc vuông, không kèm tên đăng nhập hay mật khẩu"),
            ("bad proxy host: use a host name, full IPv4 or IPv6",
             "Máy chủ proxy không hợp lệ. Dùng tên máy chủ, IPv4 đủ bốn số hoặc IPv6"),
            ("name is empty", "Tên trống"),
            ("no instance i6e93b9331c: it is being deleted", "Đang xóa instance i6e93b9331c"),
            ("i6e93b9331c: instance.json is missing and data is left, so nothing is deleted: decide about /x",
             "i6e93b9331c: Thiếu instance.json mà vẫn còn dữ liệu nên chưa xóa gì, hãy tự xem và quyết định: /x"),
            ("i6e93b9331c is being changed: delete it when that is done", "i6e93b9331c: Đang sửa thông tin, hãy xóa khi sửa xong"),
            ("i6e93b9331c: /a b/cache/data/p.app cannot be written to (it is read-only or locked), so nothing is deleted",
             "i6e93b9331c: Không ghi được vào thư mục /a b/cache/data/p.app (chỉ đọc hoặc bị khóa) nên chưa xóa gì, hãy bỏ khóa hoặc cấp quyền ghi rồi xóa lại"),
            ("i6e93b9331c: what is left of its data is in use, so nothing is deleted: try again later",
             "i6e93b9331c: Phần dữ liệu còn sót đang được dùng nên chưa xóa gì, hãy thử lại sau"),
            ("tag is longer than 40 characters", "Tag dài quá 40 ký tự"),
            ("i6e93b9331c is open: stop it first", "i6e93b9331c: Đang mở, hãy dừng trước"),
            ("i6e93b9331c: its APK is being copied: wait for that", "i6e93b9331c: Đang chép APK, hãy chờ xong"),
            ("i6e93b9331c: its APK is gone: /x/a b.apk", "i6e93b9331c: File APK không còn ở chỗ cũ: /x/a b.apk"),
            ("i6e93b9331c: its APK is another app now: dev.a, not dev.b", "i6e93b9331c: File APK giờ là app khác: dev.a, không phải dev.b"),
            ("its virtual device is missing or damaged: restore its backup", "Máy ảo bị thiếu hoặc hỏng, hãy khôi phục từ bản sao lưu"),
            ("its virtual device is missing or damaged", "Máy ảo bị thiếu hoặc hỏng"),
            ("its virtual device is missing or damaged: its backup stays as it is, restore it",
             "Máy ảo bị thiếu hoặc hỏng, hãy khôi phục từ bản sao lưu (vẫn còn nguyên)"),
            ("its virtual device lacks a data disk that its backup has: the backup stays as it is, restore it",
             "Máy ảo thiếu một đĩa dữ liệu mà bản sao lưu có, hãy khôi phục từ bản sao lưu (vẫn còn nguyên)"),
            ("its backup is damaged: the virtual device stays as it is", "Bản sao lưu bị hỏng, máy ảo được giữ nguyên"),
            ("i6e93b9331c: its backup is damaged: the instance's data stays as it is",
             "i6e93b9331c: Bản sao lưu bị hỏng, dữ liệu của instance được giữ nguyên"),
            ("i6e93b9331c: it was never opened, so there is no data to back up",
             "i6e93b9331c: Chưa mở lần nào nên chưa có dữ liệu để sao lưu"),
            ("its backup lacks a data disk that the virtual device has: the virtual device stays as it is",
             "Bản sao lưu thiếu một đĩa dữ liệu mà máy ảo có, máy ảo được giữ nguyên"),
            ("its virtual device is missing or damaged, and its backup cannot be put back: create a new instance",
             "Máy ảo bị thiếu hoặc hỏng, bản sao lưu cũng không khôi phục được, hãy tạo instance mới"),
            ("its backup is from before the first start and has no data: the virtual device stays as it is, create a new instance for an empty one",
             "Bản sao lưu có từ trước lần mở đầu nên không có dữ liệu, máy ảo được giữ nguyên. Nếu cần máy trống, hãy tạo instance mới"),
            ("this Mac has no Android SDK with the emulator and platform-tools (looked in /a, /b): install them with Android Studio",
             "Mac này chưa có Android SDK kèm emulator và platform-tools (đã tìm ở /a, /b)"),
            ("not copied: cp: /x/avd: No space left on device", "Không chép được: cp: /x/avd: No space left on device"),
            ("cannot keep a copy of the APK: No space left on device", "Không giữ được bản sao của APK: Hết chỗ trên ổ đĩa"),
            ("i6e93b9331c: that APK is another app: dev.a, not dev.b", "i6e93b9331c: File APK đã chọn là app khác: dev.a, không phải dev.b"),
            ("no device is called nokia: apksim devices search nokia", "Không có máy nào tên nokia"),
        ] { #expect(said(theirs) == ours) }
    }

    @Test func aSentenceInsideAnotherIsToo() {
        #expect(said("instance 3 of 9: cannot read the APK /x/a.zip: no APKs in it")
            == "Instance thứ 3 trong 9: Không đọc được APK /x/a.zip: Bên trong không có APK nào")
        #expect(said("cannot read the APK /x/a.apk: File is not a zip file") == "Không đọc được APK /x/a.apk: File hỏng hoặc không phải APK")
        // Of one alone its number says nothing.
        #expect(said("instance 1 of 1: cannot read the APK /x/a.zip: no APKs in it") == "Không đọc được APK /x/a.zip: Bên trong không có APK nào")
        #expect(said("i6e93b9331c: not all deleted: [Errno 13] Permission denied: '/x/i6e93b9331c'", of: "i6e93b9331c")
            == "Chưa xóa hết: Không có quyền truy cập: '/x/i6e93b9331c'")
        #expect(said("apksim instance create: cannot save: [Errno 28] No space left on device")
            == "Không lưu được: Hết chỗ trên ổ đĩa")
        #expect(said("""
            i6e93b9331c: not all deleted. These could not be removed:
              /x/a: it is locked
            Unlock them (Finder's Get Info > Locked, or `chflags nouchg PATH`), then run `apksim instance delete i6e93b9331c --yes` again.
            """, of: "i6e93b9331c")
            == "Chưa xóa hết. Các mục chưa xóa được:\n  /x/a: it is locked\nHãy bỏ khóa (Finder, Get Info, bỏ chọn Locked, hoặc `chflags nouchg PATH`; nếu access control list cấm xóa thì `chmod -N PATH`, cả trên thư mục chứa nó). Sau đó chạy lệnh này trong Terminal: `apksim instance delete i6e93b9331c --yes`")
        // A path is put in as it is, also with what would stand for another part of the sentence in it.
        #expect(said("cannot read the APK /x/a@2x$2.zip: no APKs in it") == "Không đọc được APK /x/a@2x$2.zip: Bên trong không có APK nào")
    }

    @Test func aSentenceUsesOnlyPartsThatItsPatternHas() {
        for (theirs, ours) in CoreWords.sentences {
            #expect(ours.matches(of: #/[$@](\d)/#).allSatisfy { (1...9 ~= Int($0.1)!) && Int($0.1)! <= theirs.count { $0 == "*" } }, "\(theirs)")
        }
    }

    /// The first pattern that fits is taken, so one after a wider one would never be.
    @Test func noSentenceIsHiddenByAnEarlierOne() {
        for (theirs, ours) in CoreWords.sentences {
            #expect(said(theirs.replacing("*", with: "7")) == ours.replacing(#/[$@]\d/#, with: "7"), "\(theirs)")
        }
    }

    @Test func whatIsNotKnownIsShownAsItCame() {
        for text in ["boom", "[Errno 5] Input/output error", "Máy chủ bận", "java.lang.IllegalStateException: name is empty now"] {
            #expect(said(text) == text)
        }
        #expect(said("i1: boom", of: "i1") == "boom")
        #expect(said(" \n") == "Không rõ lý do")
        #expect(said("null") == "Không rõ lý do")
    }

    /// The sentences are found in the scripts by their words, so one that is new or changed there fails here until it is
    /// said in Vietnamese too.
    @Test func everySentenceOfTheScriptsIsKnown() throws {
        var root = URL(filePath: #filePath)
        for _ in 0..<4 { root.deleteLastPathComponent() }
        // Two for a caller of the command, which this app cannot bring about, and two that end in something else than a
        // string: the first is checked above, the second in QuestionTests.
        let others = ["an instance is described by a JSON object", "stdin is not JSON: 7",
                      "this Mac has no Android SDK with the emulator and platform-tools (looked in ", "is still open: "]
        var count = 0
        for (file, kinds) in [("instance.py", "Refused"), ("android_emulator.py", "Unusable|NotInstalled"), ("apk_info.py", "Unreadable"),
                               ("media_push.py", "Unfit")] {
            let script = try String(contentsOf: root.appending(path: "scripts/\(file)"), encoding: .utf8)
            // The strings from the start of the call, whole: one sentence can be several, one after another.
            let call = try Regex("(?:\(kinds))\\(((?:\\s*f?\"(?:[^\"\\\\]|\\\\.)*\")+)")
            for match in script.matches(of: call) {
                let text = String(match.output[1].substring ?? "").matches(of: #/"((?:[^"\\]|\\.)*)"/#).map { String($0.1) }.joined()
                    .replacing("\\\"", with: "\"").replacing(#/^\{(?:iid|m\['id'\])\}:? /#, with: "")
                    .replacing(#/\{[^{}]*!r\}/#, with: "'7'").replacing(#/\{[^{}]*(?:\{[^{}]*\}[^{}]*)*\}/#, with: "7")
                // Not one that only hands on what another function said.
                guard text.contains(#/[a-z]{2}/#), !others.contains(text) else { continue }
                count += 1
                #expect(said(text) != text, "\(file): \(text)")
            }
        }
        #expect(count > 70)
    }

    @Test func aMessageThatCannotBeReadIsSaidShortly() throws {
        func error(_ json: String) -> String {
            do {
                _ = try JSONDecoder().decode(Event.self, from: Data(json.utf8))
                return ""
            } catch { return CoreWords.unread(error) }
        }
        #expect(error(#"{"event": "deleted"}"#) == "thiếu id")
        #expect(error(#"{"event": "deleted", "id": 3}"#) == "id không đúng dạng")
        #expect(error(#"{"event": "deleted", "id": null}"#) == "id không có giá trị")
        #expect(error("Traceback") == "không phải JSON")
        #expect(error(#"{"event": "stats", "instances": {"i1": {"memoryMB": "x"}}}"#) == "instances.i1.memoryMB không đúng dạng")
    }
}
