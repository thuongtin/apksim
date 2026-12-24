import ManagerCore
import SwiftUI

/// Takes an APK, a set of splits or a folder of APKs dropped from Finder.
struct AppDrop: ViewModifier {
    let store: Store
    /// Given the app's id.
    let take: (String) -> Void
    @State private var targeted = false

    func body(content: Content) -> some View {
        content
            .overlay { if targeted { Rectangle().strokeBorder(Color.accentColor, lineWidth: 3).allowsHitTesting(false) } }
            .dropDestination(for: URL.self) { files, _ in
                guard let path = AppFile.dropped(files) else {
                    store.say("Chỉ nhận một APK, XAPK, APKS, APKM hoặc thư mục")
                    return false
                }
                take(store.addAPK(path))
                return true
            } isTargeted: { targeted = $0 }
    }
}
