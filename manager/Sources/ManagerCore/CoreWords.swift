import Foundation

/// What `apksim instance` and `apksim devices` say, in the window's words. Few of their reasons have a code, and the apksim
/// in use can be another version, so a sentence is known by its words. One not known here is shown as it came: no error is
/// hidden. `CoreWordsTests` reads the scripts, and fails when one of their sentences is missing here.
public enum CoreWords {
    /// `id`: the instance it is about, when what is shown with it says so already. It then goes from the front of the
    /// sentence; one inside a path stays, as the path is wrong without it.
    public static func said(_ text: String, of id: String? = nil) -> String {
        var text = text.trimmingCharacters(in: .whitespacesAndNewlines).replacing(#/^apksim (?:instance \w+|devices): /#, with: "")
        if let id, let lead = ["\(id): ", "\(id) "].first(where: text.hasPrefix) {
            text.removeFirst(lead.count)
        } else if let lead = text.prefixMatch(of: #/(i[0-9a-f]{10}):? /#) {
            return "\(lead.1): \(said(String(text[lead.range.upperBound...])))"
        }
        for (theirs, ours) in sentences {
            guard let parts = match(text, theirs) else { continue }
            return ours.replacing(#/([$@])(\d)/#) { hole in
                let part = parts[Int(hole.2)! - 1]
                return hole.1 == "@" ? said(part) : part
            }
        }
        return text
    }

    /// What is wrong with a message of apksim's that this app cannot read: the field, and how.
    public static func unread(_ error: any Error) -> String {
        func field(_ context: DecodingError.Context, _ last: (any CodingKey)? = nil) -> String {
            (context.codingPath + (last.map { [$0] } ?? [])).map { $0.intValue.map(String.init) ?? $0.stringValue }.joined(separator: ".")
        }
        return switch error {
        case DecodingError.keyNotFound(let key, let context): "thiếu \(field(context, key))"
        case DecodingError.typeMismatch(_, let context): "\(field(context)) không đúng dạng"
        case DecodingError.valueNotFound(_, let context): "\(field(context)) không có giá trị"
        case DecodingError.dataCorrupted(let context): context.codingPath.isEmpty ? "không phải JSON" : "\(field(context)) không đúng dạng"
        default: error.localizedDescription
        }
    }

    /// What stands for each `*` of the pattern, the shortest that fits, or nil when the text is another sentence.
    private static func match(_ text: String, _ pattern: String) -> [String]? {
        var words = pattern.split(separator: "*", omittingEmptySubsequences: false)[...]
        guard let first = words.popFirst(), text.hasPrefix(first) else { return nil }
        guard let last = words.popLast() else { return text == pattern ? [] : nil }
        var rest = text.dropFirst(first.count), parts: [String] = []
        for word in words {
            guard let found = rest.firstRange(of: word) else { return nil }
            parts.append(String(rest[..<found.lowerBound]))
            rest = rest[found.upperBound...]
        }
        guard rest.hasSuffix(last) else { return nil }
        return parts + [String(rest.dropLast(last.count))]
    }

    /// The first that fits is taken. `$1` is what stood for the first `*`, `@1` the same as a sentence of its own.
    static let sentences: [(String, String)] = [
        ("", "Không rõ lý do"),
        ("null", "Không rõ lý do"),  // what a Java exception without a message says
        ("[Errno 28] No space left on device*", "Hết chỗ trên ổ đĩa$1"),
        ("No space left on device", "Hết chỗ trên ổ đĩa"),
        ("Disc quota exceeded", "Đã hết hạn mức ổ đĩa"),
        ("Permission denied", "Không có quyền truy cập"),
        ("Operation not permitted", "macOS không cho phép"),
        ("[Errno 13] Permission denied*", "Không có quyền truy cập$1"),
        ("[Errno 1] Operation not permitted*", "macOS không cho phép$1"),
        ("[Errno 2] No such file or directory*", "Không tìm thấy file hoặc thư mục$1"),
        ("[Errno 30] Read-only file system*", "Ổ đĩa chỉ cho đọc$1"),
        ("Command * timed out after * seconds", "Quá $2 giây mà lệnh chưa trả lời"),

        // scripts/instance.py: one instance
        ("is still open: its app did not quit (--force ends its process)", "App không tự thoát"),
        ("is still open: its process did not end", "Đã buộc dừng nhưng tiến trình chưa kết thúc"),
        ("is being backed up or restored: wait for that", "Đang sao lưu hoặc khôi phục, hãy chờ xong"),
        ("is being backed up or restored, or deleted: wait for that", "Đang sao lưu, khôi phục hoặc xóa, hãy chờ xong"),
        ("has files being copied into it: delete it when that is done", "Đang chép file vào, hãy xóa khi chép xong"),
        ("its APK is being copied: wait for that", "Đang chép APK, hãy chờ xong"),
        ("is being changed: delete it when that is done", "Đang sửa thông tin, hãy xóa khi sửa xong"),
        ("instance.json is missing and data is left, so nothing is deleted: decide about *",
         "Thiếu instance.json mà vẫn còn dữ liệu nên chưa xóa gì, hãy tự xem và quyết định: $1"),
        ("* cannot be written to (it is read-only or locked), so nothing is deleted",
         "Không ghi được vào thư mục $1 (chỉ đọc hoặc bị khóa) nên chưa xóa gì, hãy bỏ khóa hoặc cấp quyền ghi rồi xóa lại"),
        ("what is left of its data is in use, so nothing is deleted: try again later",
         "Phần dữ liệu còn sót đang được dùng nên chưa xóa gì, hãy thử lại sau"),
        ("is open: stop it first", "Đang mở, hãy dừng trước"),
        ("is already open", "Đã mở rồi"),
        ("no instance *: it is being deleted", "Đang xóa instance $1"),
        ("no instance *", "Không còn instance $1"),
        ("not an instance id: *", "Không phải mã instance: $1"),
        ("not deleted: *", "Không xóa được: @1"),
        ("not all deleted: *", "Chưa xóa hết: @1"),
        ("not all deleted. These could not be removed:*Unlock them (*), then run `*` again.",
         "Chưa xóa hết. Các mục chưa xóa được:$1Hãy bỏ khóa (Finder, Get Info, bỏ chọn Locked, hoặc `chflags nouchg PATH`; nếu access control list cấm xóa thì `chmod -N PATH`, cả trên thư mục chứa nó). Sau đó chạy lệnh này trong Terminal: `$3`"),
        ("not opened: *", "Không mở: @1"),
        ("it has a proxy and apksim has no --proxy yet: opening it would use this Mac's own connection",
         "instance có proxy mà apksim chưa hỗ trợ proxy, mở sẽ dùng mạng trực tiếp của Mac"),
        ("APKSIM_BROWSER_PROXY does not reach an Android emulator instance: its browser and WebViews are Android's own and would use this Mac's own connection",
         "biến APKSIM_BROWSER_PROXY không áp dụng được cho máy ảo Android, trình duyệt và WebView trong máy ảo sẽ dùng mạng trực tiếp của Mac"),
        ("APKSIM_BROWSER_PROXY is not a valid proxy address: use http, https or socks5://HOST:PORT with a host name, full IPv4 or bracketed IPv6, without credentials",
         "APKSIM_BROWSER_PROXY không hợp lệ. Dùng http, https hoặc socks5://HOST:PORT với tên máy chủ, IPv4 đủ bốn số hoặc IPv6 trong ngoặc vuông, không kèm tên đăng nhập hay mật khẩu"),
        ("bad proxy host: use a host name, full IPv4 or IPv6",
         "Máy chủ proxy không hợp lệ. Dùng tên máy chủ, IPv4 đủ bốn số hoặc IPv6"),
        ("APKSIM_BROWSER_PROXY is not a proxy's address (http, https or socks5://HOST:PORT, without a user name or password)",
         "biến APKSIM_BROWSER_PROXY không phải địa chỉ proxy (http, https hoặc socks5://HOST:PORT, không kèm tên hay mật khẩu)"),
        ("its APK is gone: *", "File APK không còn ở chỗ cũ: $1"),
        ("its APK is another app now: *, not *", "File APK giờ là app khác: $1, không phải $2"),
        ("that APK is another app: *, not *", "File APK đã chọn là app khác: $1, không phải $2"),
        ("the APK is another app now: *, not *", "File APK vừa đổi thành app khác: $1, không phải $2"),
        ("not the id of an APK in the library: *", "Không phải mã APK trong kho: $1"),
        ("no APK * in the library", "Kho không còn APK $1"),
        ("several APKs in the library start with *", "Nhiều APK trong kho có mã bắt đầu bằng $1"),
        ("instances use it: *", "Còn instance đang dùng: $1"),
        ("an instance may use it, as its instance.json cannot be read: *", "Có thể có instance đang dùng, vì không đọc được instance.json của: $1"),
        ("files were taken out of it or put into it", "Bản lưu bị thiếu hoặc thừa file, hãy xóa rồi thêm lại"),
        ("it names no package", "File không ghi tên package"),
        ("there is no APK at *", "Không có file APK ở $1"),
        ("cannot keep a copy of the APK: *", "Không giữ được bản sao của APK: @1"),
        ("its data is in use by process *", "Dữ liệu đang được tiến trình $1 dùng"),
        ("its data is in use: stop it first", "Dữ liệu đang được dùng, hãy dừng nó trước"),
        ("its data folder is a link to somewhere else", "Thư mục dữ liệu là link trỏ sang chỗ khác"),
        ("its browser's folder is a link to somewhere else", "Thư mục trình duyệt là link trỏ sang chỗ khác"),
        ("its browser is still closing: try again", "Trình duyệt của nó đang đóng, hãy thử lại"),
        ("it was never opened, so there is no data to back up", "Chưa mở lần nào nên chưa có dữ liệu để sao lưu"),
        ("its backup is damaged: the instance's data stays as it is", "Bản sao lưu bị hỏng, dữ liệu của instance được giữ nguyên"),
        ("something wrote to the data while it was copied", "Dữ liệu bị thay đổi trong lúc chép, hãy thử lại"),
        ("cannot be read, so nothing was copied: *", "Không đọc được nên chưa chép gì: $1"),
        ("the copy differs from its source: *", "Bản chép không khớp dữ liệu gốc: $1"),
        ("instance.json: *", "instance.json không hợp lệ: @1"),
        ("instance.json cannot be read: *", "Không đọc được instance.json: @1"),
        ("its fields are not those of this version", "các trường không khớp với phiên bản này"),
        ("schema * is not *", "schema $1, phiên bản này cần $2"),
        ("it is another instance's", "của instance khác"),
        ("bad app", "phần app không hợp lệ"),
        ("bad package name", "tên package không hợp lệ"),
        ("the APK's path is not absolute", "đường dẫn APK không phải đường dẫn tuyệt đối"),
        ("bad identity", "danh tính không hợp lệ"),
        ("bad phone: *", "Hồ sơ điện thoại không hợp lệ: $1"),
        ("an Android emulator instance has no simulated phone profile", "Máy ảo Android không có hồ sơ điện thoại giả lập"),
        ("--phone takes FIELD=VALUE", "--phone cần FIELD=VALUE"),
        ("bad creation time", "thời điểm tạo không hợp lệ"),
        ("cannot save: *", "Không lưu được: @1"),
        ("* is a link", "$1 là một link"),

        // Its settings for native libraries, and data brought in from another folder
        ("--translate-library takes library names, or none or default alone", "--translate-library cần tên thư viện, hoặc chỉ none hay default"),
        ("native takes translate (a list of library names) and procMaps (true or false)", "native chỉ nhận translate (danh sách tên thư viện) và procMaps (true hoặc false)"),
        ("translate must be a list of at most * library names, as libfoo.so", "translate phải là danh sách tối đa $1 tên thư viện, dạng libfoo.so"),
        ("an Android emulator runs native libraries as they are: it has no settings for them", "Máy ảo Android chạy thẳng thư viện native nên không có thiết lập này"),
        ("bad identitySeed", "identitySeed không hợp lệ"),
        ("not a data slot's name: *", "Không phải tên ngăn dữ liệu: $1"),
        ("no data of * in *, slot *", "Không có dữ liệu của $1 trong $2, ngăn $3"),
        ("the app is open there: quit it first", "App đang mở ở thư mục đó, hãy thoát trước"),
        ("that slot has no lock file, so whether the app is open there cannot be told", "Ngăn dữ liệu đó thiếu file khóa nên không biết app có đang mở hay không"),
        ("that slot is a saved instance's, whose serial and phone are in its instance.json: only a slot that was opened without one can be brought in",
         "Ngăn dữ liệu đó thuộc một instance đã lưu, chỉ nhận dữ liệu của app từng mở ngoài app quản lý"),
        ("the ANDROID_ID saved there is not 16 hexadecimal digits: an instance cannot have it", "ANDROID_ID lưu ở đó không đúng 16 chữ số hexa nên instance không dùng được"),
        ("* of the app's databases are damaged there already, the first *: nothing was brought in (--keep-damaged brings them in as they are)",
         "$1 cơ sở dữ liệu của app đã hỏng từ trước, đầu tiên là $2. Chưa chuyển gì"),
        ("* is a link to somewhere else", "$1 là link trỏ sang chỗ khác"),
        ("* is there already", "$1 đã có sẵn"),
        ("cannot open its lock file, so whether the app is open there cannot be told: *",
         "Không mở được file khóa nên không biết app có đang mở hay không: $1"),
        ("cannot copy: *", "Không chép được: $1"),

        // Its labels, and making new ones
        ("name is empty", "Tên trống"),
        ("name is longer than * characters", "Tên dài quá $1 ký tự"),
        ("category is longer than * characters", "Category dài quá $1 ký tự"),
        ("tag is longer than * characters", "Tag dài quá $1 ký tự"),
        ("note is longer than * characters", "Ghi chú dài quá $1 ký tự"),
        ("* is longer than * characters", "$1 dài quá $2 ký tự"),
        ("* has control characters", "$1 có ký tự điều khiển"),
        ("* must be text", "$1 phải là chữ"),
        ("tags must be a list of at most *", "Tối đa $1 tag"),
        ("adb always sees an Android emulator: it cannot be turned off", "adb luôn thấy máy ảo Android, không tắt được"),
        ("adb must be true or false", "adb phải là bật hoặc tắt"),
        ("instance 1 of 1: *", "@1"),
        ("instance * of *: *", "Instance thứ $1 trong $2: @3"),
        ("1 to * instances at a time", "Mỗi lần tạo từ 1 đến $1 instance"),
        ("which APK? (apk)", "Chưa chọn APK"),
        ("cannot be given: * (known: *)", "Bản apksim này không nhận: $1"),
        ("unknown kind '*' (*)", "Bản apksim này không có loại instance $1"),
        ("an Android emulator instance has the display of * and no other device's", "Máy ảo Android chỉ có màn hình của $1"),
        ("an Android emulator keeps its language and time zone in its own Settings: they cannot be given here",
         "Ngôn ngữ và múi giờ của máy ảo Android đổi trong Cài đặt của máy ảo, không đặt ở đây được"),
        ("bad locale '*' (as en-US)", "Ngôn ngữ không hợp lệ: $1 (ví dụ en-US)"),
        ("bad time zone '*' (as Europe/Berlin)", "Múi giờ không hợp lệ: $1 (ví dụ Europe/Berlin)"),
        ("proxy takes scheme, host, port and secret (the name of a Keychain item, never a password)",
         "Proxy gồm giao thức, máy chủ, cổng và tên mục trong Keychain, không ghi mật khẩu"),
        ("proxy scheme must be socks5 or http", "Giao thức proxy phải là socks5 hoặc http"),
        ("bad proxy host", "Máy chủ proxy không hợp lệ"),
        ("bad proxy port", "Cổng proxy không hợp lệ"),
        ("proxy secret must be keychain:NAME, never the password", "Mật khẩu proxy phải ghi dạng keychain:TÊN, không ghi mật khẩu thật"),
        ("unknown device '*' (*)", "Không có máy nào tên $1"),
        ("device '*' cannot be looked up: *", "Không tra được máy $1: @2"),
        ("device '*': `apksim devices show` answered in a form this version does not know",
         "Không tra được máy $1: apksim trả lời theo dạng mà bản này không đọc được"),
        ("device '*': *", "Máy $1: @2"),
        ("apksim cannot run it", "apksim không chạy được máy này"),

        // scripts/apk_info.py
        ("cannot read the APK *: *", "Không đọc được APK $1: @2"),
        ("cannot read the APK: *", "Không đọc được APK: @1"),
        ("* has no AndroidManifest.xml of up to * MB", "$1 không có AndroidManifest.xml, hoặc file đó lớn hơn $2 MB"),
        ("* names no package", "$1 không ghi tên package"),
        ("too many files in it", "Bên trong có quá nhiều file"),
        ("its compressed APKs take * MB unpacked: too much to look into", "Các APK nén bên trong bung ra tới $1 MB, quá lớn để đọc"),
        ("more than * APKs in it", "Bên trong có hơn $1 APK"),
        ("File is not a zip file", "File hỏng hoặc không phải APK"),
        ("no APKs in it", "Bên trong không có APK nào"),
        ("two splits named * in it", "Bên trong có hai phần tách cùng tên $1"),
        ("no base APK in it (every APK is a split)", "Thiếu APK gốc, bên trong chỉ có các phần tách"),
        ("more than one base APK in it (*): one app's splits only", "Bên trong có nhiều APK gốc ($1), mỗi lần chỉ một app"),
        ("a split of * beside the base of *", "Phần tách của $1 nằm cạnh APK gốc của $2"),

        // scripts/android_emulator.py
        ("this Mac has no Android SDK with the emulator and platform-tools (looked in *): install them with Android Studio",
         "Mac này chưa có Android SDK kèm emulator và platform-tools (đã tìm ở $1)"),
        ("the Android SDK in * has no complete system image \"*\": install it *", "Android SDK ở $1 thiếu bản Android $2"),
        ("its virtual device is missing or damaged: restore its backup", "Máy ảo bị thiếu hoặc hỏng, hãy khôi phục từ bản sao lưu"),
        ("its virtual device is missing or damaged: its backup stays as it is, restore it",
         "Máy ảo bị thiếu hoặc hỏng, hãy khôi phục từ bản sao lưu (vẫn còn nguyên)"),
        ("its virtual device is missing or damaged, and its backup cannot be put back: create a new instance",
         "Máy ảo bị thiếu hoặc hỏng, bản sao lưu cũng không khôi phục được, hãy tạo instance mới"),
        ("its virtual device is missing or damaged", "Máy ảo bị thiếu hoặc hỏng"),
        ("its virtual device lacks a data disk that its backup has: the backup stays as it is, restore it",
         "Máy ảo thiếu một đĩa dữ liệu mà bản sao lưu có, hãy khôi phục từ bản sao lưu (vẫn còn nguyên)"),
        ("its backup is damaged: the virtual device stays as it is", "Bản sao lưu bị hỏng, máy ảo được giữ nguyên"),
        ("its backup lacks a data disk that the virtual device has: the virtual device stays as it is",
         "Bản sao lưu thiếu một đĩa dữ liệu mà máy ảo có, máy ảo được giữ nguyên"),
        ("its backup is from before the first start and has no data: the virtual device stays as it is, create a new instance for an empty one",
         "Bản sao lưu có từ trước lần mở đầu nên không có dữ liệu, máy ảo được giữ nguyên. Nếu cần máy trống, hãy tạo instance mới"),
        ("its virtual device is in use by process *: stop it first", "Máy ảo đang được tiến trình $1 dùng, hãy dừng nó trước"),
        ("its virtual device is in use by process *", "Máy ảo đang được tiến trình $1 dùng"),
        ("no port is free for another Android emulator", "Không còn cổng trống cho máy ảo Android"),
        ("* Android emulators are open already (*), which is the most at a time: stop one first", "Đang mở: $2"),
        ("the Android emulator ended with status * before Android was up", "Máy ảo kết thúc với mã $1 khi Android chưa khởi động xong"),
        ("the Android emulator says: *", "Máy ảo báo: @1"),
        ("the Android emulator was closed", "Máy ảo đã bị đóng"),
        ("Android was not up after * s", "Android chưa khởi động xong sau $1 giây"),
        ("what answers as * is another emulator", "Máy đang trả lời ở $1 là một máy ảo khác"),

        // Pictures and videos into an instance: scripts/instance.py `push` and scripts/media_push.py.
        ("open the Android emulator first, and wait until it is up", "Hãy mở máy ảo Android và chờ khởi động xong"),
        ("open it once first: its storage is not there yet", "Hãy mở app này một lần trước"),
        ("a restore of it was cut short: open it once first", "Lần khôi phục trước bị ngắt giữa chừng: hãy mở app này một lần trước"),
        ("not a picture or a video", "Không phải ảnh hay video"),
        ("not a file", "Không phải tệp"),
        ("no such file", "Không còn tệp này"),
        ("the instance's * folder cannot be used: it is a link or not a folder",
         "Không dùng được thư mục $1 của instance: nó là liên kết hoặc không phải thư mục"),
        ("the app changed its storage while the file was copied", "App đổi bộ nhớ trong lúc đang chép, chưa chép được"),
        ("the emulator did not answer", "Máy ảo không trả lời"),
        ("adb could not copy it", "adb không chép được"),
        ("the emulator could not name it in *", "Máy ảo không đặt được tên cho tệp trong $1"),
        ("Android did not install the app: it took more than 10 minutes", "Cài app quá 10 phút chưa xong"),
        ("Android did not install the app: no answer", "Android không trả lời khi cài app"),
        ("Android did not install the app: *", "Android báo: @1"),
        // `Fault.notInstalled` says what to do about these three.
        ("the app in the emulator is signed with another key. Uninstall it there, which deletes its data, then stop and start the instance (*)", "$1"),
        ("the app in the emulator is a newer version. Uninstall it there, which deletes its data, then stop and start the instance (*)", "$1"),
        ("the APK is marked testOnly, as Android Studio's Run makes it. Stop the instance, give it one from Build APK or Gradle's assemble with `set --apk`, and start it (*)", "$1"),
        ("the app has no screen to open", "App không có màn hình nào để mở"),
        ("Android did not open the app: *", "Android không mở được app: @1"),
        ("not stopped: *", "Chưa dừng: @1"),
        ("process * is not the Android emulator it opened (*)", "tiến trình $1 không phải máy ảo mà apksim đã mở ($2)"),
        ("not copied: *", "Không chép được: @1"),
        ("it has no backup of its own", "Chưa có bản sao lưu"),

        // `apksim devices` (runtime/.../DeviceSearch.java)
        ("no device is called *: apksim devices search *", "Không có máy nào tên $1"),
        ("https://* answered *", "Máy chủ trả lời mã $2"),
        ("https://* is over * MB: *", "Danh sách tải về lớn hơn $2 MB, không giống danh sách của Google"),
        ("not Google's list of devices: *", "Nội dung tải về không phải danh sách máy của Google"),
        ("Google's list of devices has only * lines: not taken", "Danh sách của Google chỉ có $1 dòng nên không dùng"),
    ]
}
