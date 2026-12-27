# Trình quản lý instance apksim

App macOS (SwiftUI) để tạo, mở, dừng, xóa và sắp xếp nhiều instance apksim. Nó không tự chạy app Android: mọi việc đi qua
lệnh `apksim instance` ([docs/instances.md](../../docs/instances.md)), nên dòng lệnh và giao diện luôn thấy cùng một thứ.

```bash
manager/scripts/build-app.sh                       # build, in ra đường dẫn app, không cài gì
open manager/.build/ApksimManager.app              # dùng apksim của checkout này
open -n manager/.build/ApksimManager.app --args --demo --count 1000    # dữ liệu mẫu, không mở gì thật
cd manager && swift test --scratch-path .build/tests
```

| Tùy chọn | Việc |
|---|---|
| `--apksim PATH` | Dùng lệnh `apksim` này thay cho lệnh tự tìm được |
| `--headless-instances` | Mở instance không cửa sổ |
| `--demo`, `--count N`, `--stuck` | Dữ liệu mẫu, không chạy gì; cài đặt lưu riêng, trừ cỡ cửa sổ và bề rộng cột. Có `--stuck` thì instance mẫu chỉ dừng khi bị buộc |
| `--behind`, `--bench`, `--keys PIPE` | Để kiểm: mở dưới mọi cửa sổ khác, đo độ mượt, nhận phím qua named pipe |

App nằm trên ổ ngoài thì macOS hỏi quyền dùng ổ đĩa ở lần mở đầu. Bản build ký ad hoc có chữ ký mới mỗi lần build, nên
macOS hỏi lại; ký bằng một danh tính cố định (`SIGN_IDENTITY`) thì không.

Bundle id là `com.thuongtin.apksim.manager`. Bản cũ là `dev.apksim.manager`: lần mở đầu, app chép những thiết lập còn thiếu
từ đó sang, không ghi đè và không xóa bản cũ. macOS coi đây là app khác, nên hỏi lại các quyền đã cấp. Icon do
`manager/scripts/make-icon.swift` vẽ lúc build.

## 1. Mô hình

Một app (APK, hoặc bộ APK chia nhỏ `.xapk`, `.apks`, `.apkm`, thư mục APK) có nhiều instance. Mỗi instance là một thiết bị riêng:

| Thuộc về instance | Dùng chung |
|---|---|
| Danh tính (ANDROID_ID, serial, vùng, múi giờ), slot dữ liệu, tên, category, tag, ghi chú, trạng thái | File APK, loại thiết bị |

- Tên, category, tag và ghi chú nằm trong `instance.json`. Category trống, bộ lọc đã lưu và cách bày màn hình nằm trong cài
  đặt của app.
- Trạng thái: đã dừng, chờ trong hàng, đang mở, đang chạy, đang dừng, lỗi. Lỗi kèm nghĩa của mã thoát
  ([exit-statuses.md](../../docs/exit-statuses.md)) và lý do apksim ghi trong log.
- Thoát app quản lý thì instance vẫn chạy. Mở lại, app nhận ra chúng từ dòng `snapshot` đầu tiên của `events`.

## 2. Màn hình

Cửa sổ có hai chế độ, lần sau mở lại đúng chế độ đang dùng. Mặc định là bàn màn hình.

**Bàn màn hình** (Cmd+0) dành cho việc hằng ngày, không có sidebar hay bảng:

- App đang chạy, đang mở, đang dừng và app lỗi là những màn hình đứng cạnh nhau, đúng tỷ lệ máy của từng instance, cao
  tối đa 640 điểm, nhiều thì cuộn ngang. Mỗi màn hình có icon, tên, trạng thái bằng chữ và hai nút: "Hiện cửa sổ" và
  Dừng, hoặc "Thử lại" và "Xem lỗi". App đang chạy hiện hình thu nhỏ, cập nhật khoảng 1 hình mỗi giây, chỉ khi cửa sổ
  quản lý nhìn thấy được và màn hình đó đang trong vùng cuộn; chỉ để xem, bấm vào là hiện cửa sổ thật. Hình chỉ nằm trong
  bộ nhớ. Chưa có hình (và máy ảo Android) thì hiện icon lớn. Máy nằm ngang (`WxH` hoặc `WxH@d` rộng hơn
  cao) được vẽ nằm ngang.
- Màn hình app lỗi có thêm "Bỏ qua" (menu chuột phải: "Bỏ qua lỗi"): app xuống dải dưới, vẫn giữ dấu lỗi và được nhớ qua
  lần mở sau. App lỗi lần nữa thì màn hình hiện lại.
- Bấm nhanh hai lần chỉ tính lần đầu, để lần sau không rơi vào app vừa trượt vào chỗ con trỏ. Màn hình hoặc icon đang
  chọn có viền màu nhấn.
- App chưa mở nằm ở dải dưới, xếp theo tên, icon giữ nguyên màu. Bấm một lần là mở; Cmd+bấm chỉ chọn. Chưa mở app nào
  thì dải này chiếm cả cửa sổ với icon lớn. Tên dài xuống hai dòng và cắt ở giữa, để còn thấy phần đuôi phân biệt các bản.
- Khung bên phải là khung chi tiết của chế độ quản lý, thêm "Tạo bản máy khác…". Ẩn hiện bằng Opt+Cmd+I và được nhớ.
- Cmd+K (và Cmd+F) tìm và mở app. Mũi tên đi giữa các màn hình và icon, Return mở hoặc hiện cửa sổ, menu chuột phải có
  đủ hành động như trong bảng.
- Tên do form đặt kiểu "Clipbox 001" hiện là "Clipbox" khi app đó chỉ có một instance. Tên đã lưu không đổi.

**Quản lý** (nút "Quản lý", Cmd+1 cho bảng, Cmd+2 cho lưới) giữ nguyên sidebar, bảng, lưới và ô tìm kiếm. Chọn category,
bộ lọc đã lưu hay "Xem tất cả" từ bàn màn hình thì sang chế độ này.

Các ảnh và phần còn lại của mục này là về chế độ quản lý.

| Ảnh (dữ liệu mẫu) | Nội dung |
|---|---|
| [01-table](images/01-table.png) | Bảng |
| [02-grid](images/02-grid.png) | Lưới, tự chia cột cho đầy bề ngang |
| [03-autocomplete-open](images/03-autocomplete-open.png) | Gợi ý đang mở |
| [04-combined-filter](images/04-combined-filter.png) | Ba bộ lọc kết hợp |
| [05-bulk-create](images/05-bulk-create.png) | Tạo hàng loạt |
| [06-error-state](images/06-error-state.png) | Danh sách "Cần xử lý", đang chọn một instance lỗi |
| [07-instance-detail](images/07-instance-detail.png) | Chi tiết, tab Thiết bị |
| [08-palette](images/08-palette.png) | Bảng lệnh |
| [09-drop](images/09-drop.png) | Kéo nhiều file vào danh sách |
| [10-progress](images/10-progress.png) | Đang thêm nhiều app |
| [11-undo](images/11-undo.png) | Thông báo có Hoàn tác |

**Bố cục.** Toolbar chia theo cột: trên danh sách là tên danh sách, số lượng, kiểu xem, "Tạo" và ô tìm kiếm có menu bộ lọc ở
cuối; trên khung chi tiết là nút ẩn hiện khung đó. Chọn hay bỏ chọn không làm danh sách xê dịch.

| Khung chi tiết khi | Có gì |
|---|---|
| Chưa chọn | "Cần xử lý" (Mở lại, Xem log), "Đang mở" (hiện cửa sổ, dừng), "Máy Mac" (tiến trình, đang chờ, RAM) |
| Chọn một | Hai nút chính, năm tab như trước; các hành động khác có chữ và phím tắt nằm đầu tab Tổng quan |
| Chọn nhiều | Hành động cho cả nhóm. Hành động chỉ hợp với một phần nhóm thì ghi "3 trên 8" |

Phần nào thu gọn thì lần sau vẫn thu gọn. Ẩn khung chi tiết thì mọi hành động vẫn có ở thanh menu, menu chuột phải và bảng
lệnh.

**Bảng lệnh** (Cmd+K) tìm lệnh, instance, category và bộ lọc đã lưu; gõ không dấu cũng ra. Mũi tên để chọn, Return để
chạy, Esc để đóng. Lệnh không áp dụng được thì mờ và không chạy. Lệnh xóa vẫn hỏi lại.

**Một câu lọc duy nhất.** Ô tìm kiếm, menu bộ lọc và bộ lọc đã lưu cùng sửa một `Query`, nên không bao giờ hiện hai
điều khác nhau. Ví dụ `app:clip device:galaxy -tag:smoke tết`:

- Khác loại thì phải thỏa tất cả. Cùng loại thì thỏa một là đủ, riêng nhiều `tag:` thì phải có đủ.
- `-` là loại trừ. Không cần gõ dấu tiếng Việt.
- Số bên cạnh mỗi gợi ý là số instance sẽ còn lại nếu chọn nó.

**Bàn phím.**

| Phím | Việc |
|---|---|
| Cmd+F, Tab, mũi tên, Shift+mũi tên, Cmd+A | Tìm, sang bảng, chọn |
| Cmd+N, Shift+Cmd+N | Tạo instance, tạo category |
| Cmd+O, Cmd+. | Mở, dừng |
| Cmd+E | Hiện cửa sổ của instance đang chạy |
| Cmd+K | Bảng lệnh |
| Cmd+L, Cmd+T | Đổi category, thêm tag cho cả nhóm |
| Cmd+Delete | Xóa, có hỏi lại |
| Shift+Cmd+S, Shift+Cmd+F | Lưu bộ lọc, xóa bộ lọc |
| Cmd+0, Cmd+1, Cmd+2, Opt+Cmd+I | Bàn màn hình, bảng, lưới, ẩn hoặc hiện chi tiết |
| Cmd+Z | Hoàn tác sửa tên, category, tag, ghi chú |

**Chọn thiết bị.** Bên phải form tạo là danh sách máy, tìm theo hãng, tên, mã model hoặc codename, lọc theo hãng, loại
máy và mức dữ liệu. Mặc định chỉ hiện máy chạy được; máy không chạy được thì mờ, ghi lý do và không chọn được. Bấm một dòng
để chọn hoặc bỏ, menu cuối dòng để chọn đúng một mã model. Bàn phím: gõ trong ô Thiết bị, mũi tên, Return.

**Cỡ form tạo.** 1320x780 khi cửa sổ đủ chỗ; cửa sổ nhỏ hơn thì form co theo cửa sổ, phần dài thì cuộn.

**Ô category và tag.** Gõ không dấu vẫn tìm ra tên có dấu, nhưng Return không đổi chữ vừa gõ thành một tên khác dấu: lúc
đó dòng "Tạo" đứng đầu.

| Mức dữ liệu | Nghĩa |
|---|---|
| Đủ nhất | Máy apksim dựng sẵn |
| Đo từ máy thật | Có số đo từ máy thật |
| Google Play công bố | Chỉ có thông số Google Play công bố |
| Chỉ có tên | Không có thông số màn hình, không tạo được |

Không mức nào nghĩa là giống hệt máy thật. "Android 17: giả định" là máy chưa được công bố chạy Android 17. Danh sách mã
model của Google chỉ được tải khi bấm "Tải danh sách mã model".

**Tạo hàng loạt.** Chọn một hoặc nhiều app, nhiều thiết bị, số lượng (tối đa 200 mỗi lần, bằng giới hạn của `create --json`) và mẫu tên.
Bảng xem trước cập nhật ngay; dòng có vấn đề chặn nút tạo. Với một app thì tạo được hết hoặc không tạo cái nào.

**Thả ảnh, video.** Kéo lên màn hình của một app, lên icon ở dải dưới, hoặc vào ô "Thả ảnh, video vào đây" trong panel
(nút "Chọn file…" làm cùng việc). Video vào `sdcard/Movies`, ảnh vào `sdcard/Pictures` của instance đó, trùng tên thì thêm số,
không ghi đè. Kết quả hiện ngay trên chỗ vừa thả trong 8 giây, không đẩy bố cục; file bị từ chối có thêm thông báo nói lý do.
Máy ảo Android phải đang bật. Thả APK vào các chỗ này vẫn là thêm app.

**Thả nhiều file.** Thả APK, XAPK, APKS, APKM hoặc thư mục vào danh sách, bao nhiêu cũng được. Vùng thả ghi số file; các file
của cùng một app được gộp lại. Sau đó form tạo mở ra để chọn thiết bị. Nhiều app thì tạo lần lượt từng app: thẻ ở góc dưới
phải ghi từng app đang tới đâu, thanh chạy theo số app đã xong. File hỏng chỉ hỏng phần của nó; mọi file đều hỏng thì nút Tạo
tắt. "Hủy" dừng phần chưa bắt đầu, giữ những gì đã tạo và ghi rõ cái nào "Chưa thêm".

**Thông báo** xếp chồng ở góc dưới phải danh sách, không đẩy bố cục và không lấy bàn phím. Tin thường tự mất sau 5 giây
(10 giây khi có "Hoàn tác"), không mất khi con trỏ đang ở trên. Lỗi ở lại đến khi đóng, có "Xem log", và luôn hiện thêm ở danh
sách, khung chi tiết hoặc một hộp. "Hoàn tác" có cho đổi category và thêm tag, trả đúng giá trị cũ của từng instance.
Trường đã đổi tiếp sau đó và instance đã xóa thì bỏ qua, và thông báo ghi đúng số đã trả về.

**Thoát khi còn app chưa thêm** (Cmd+Q, Dock, nút đóng cửa sổ) hỏi lại và ghi số app còn lại. "Ở lại" thì việc thêm vẫn chạy.
Đăng xuất và tắt máy không hỏi. Bảng chọn category, tag, hộp xác nhận, bảng lệnh và menu chuột phải chỉ áp dụng cho những
instance đã chọn lúc mở.

**Xóa** hỏi lại, chỉ nhận instance đã dừng, và xóa cả dữ liệu của app trong slot đó. Không hoàn tác được.

**Trùng tên.** Các hộp hỏi lại (xóa, thay bản sao lưu, khôi phục, buộc dừng) thêm phần cuối của id sau tên khi có instance
khác cùng tên: "Xóa Quay (id ...78f1)?". Id đầy đủ là "Slot dữ liệu" trong tab Tổng quan. Xóa nhiều cái thì hộp ghi tên của
chúng, tối đa năm tên rồi đến số còn lại.

**Việc không làm được** (xóa, sao lưu, khôi phục, lưu tên, tag, ghi chú...) hiện trong một hộp, ở lại đến khi bấm "Đóng": những
instance nào, và lý do bằng tiếng Việt. Lý do mà app chưa biết thì giữ nguyên chữ gốc của apksim. Việc làm được chỉ
là một thông báo.

**Học từ đâu.**

- Tag, gom nhóm và thao tác hàng loạt: [Proxmox VE](https://pve.proxmox.com/pve-docs/chapter-pve-gui.html).
- Mở lần lượt có khoảng cách, tự xếp cửa sổ: [LDPlayer](https://www.ldplayer.net/support/introduction-to-ldmultiplayer.html),
  [BlueStacks](https://support.bluestacks.com/hc/articles/4407697180557).
- Thư mục, trạng thái, tag, ghi chú và đổi proxy cả nhóm:
  [Dolphin Anty](https://intercom.help/dolphinteam/en/articles/8010961-profile-management-in-dolphin-anty),
  [GoLogin](https://gologin.com/docs/browser-profiles/profile-management/bulk-actions.md).
- Token trong ô tìm kiếm: Apple HIG,
  [Search fields](https://developer.apple.com/design/human-interface-guidelines/search-fields.md) và
  [Token fields](https://developer.apple.com/design/human-interface-guidelines/token-fields.md).

## 3. Độ mượt với 1.000 dòng

Đo bằng `--bench --count 1000`, cửa sổ 2900x1500 pt, lúc máy đang bận (load 17). Thời gian là phần việc của main thread,
gồm cả vẽ.

| | Trung vị | p95 | Lâu nhất |
|---|---|---|---|
| Bảng, mỗi phím gõ | 17,9 ms | 146,4 ms | 202,6 ms |
| Bảng, mỗi bước cuộn | 5,1 ms | 8,5 ms | 15,5 ms |
| Lưới, mỗi phím gõ | 13,8 ms | 34,7 ms | 38,9 ms |
| Lưới, mỗi bước cuộn | 5,9 ms | 7,9 ms | 9,0 ms |

Cuộn mượt. Gõ trong bảng thỉnh thoảng chậm 0,15 đến 0,2 giây.

## 4. Năng lực thật của apksim

Mac M5 Ultra (30 nhân, 96 GB), app Compose mẫu của repo, mở nguội, `--no-network`, mỗi instance một slot. Máy đang
chạy việc khác (load 13 đến 25). Áp lực bộ nhớ giữ ở mức bình thường trong mọi lần đo. Đo lại bằng
`manager/scripts/measure-capacity.py`.

| Cửa sổ | Số instance | Mở cùng lúc | Khung hình đầu, trung vị / lâu nhất | Xong tất cả | RAM mỗi cái / tổng | CPU nghỉ, tổng |
|---|---|---|---|---|---|---|
| Ẩn | 1 | 1 | 856 / 856 ms | 0,9 s | 73 / 73 MB | 0,3% |
| Ẩn | 5 | 5 | 939 / 951 ms | 1,0 s | 73 / 366 MB | 1,6% |
| Ẩn | 10 | 10 | 954 / 988 ms | 1,0 s | 73 / 732 MB | 3,2% |
| Ẩn | 20 | 20 | 1179 / 1384 ms | 1,4 s | 73 / 1459 MB | 7,0% |
| Ẩn | 20 | 8 | 883 / 934 ms | 2,7 s | 73 / 1464 MB | 6,3% |
| Ẩn | 20 | 4 | 798 / 847 ms | 4,1 s | 73 / 1465 MB | 6,5% |
| Có (`canvas`) | 1 | 4 | 800 / 800 ms | 0,8 s | 101 / 101 MB | 0,4% |
| Có (`canvas`) | 5 | 4 | 898 / 906 ms | 1,8 s | 112 / 538 MB | 2,2% |
| Có (`canvas`) | 10 | 4 | 871 / 926 ms | 2,7 s | 112 / 1092 MB | 4,6% |
| Có (`canvas`) | 20 | 4 | 891 / 1019 ms | 4,6 s | 112 / 2194 MB | 8,4% |

CPU tính theo một nhân. Mỗi instance dùng một cổng loopback và 150 đến 176 file descriptor.

**Đây là mức sàn:** app mẫu nhẹ, không vào mạng, đứng yên. Đo thêm qua chính app quản lý, instance không cửa sổ:

| | Số instance | Khung hình đầu | RAM mỗi cái / tổng |
|---|---|---|---|
| App mẫu, năm thiết bị khác nhau | 5 | 407 đến 1023 ms | 86 đến 99 / 407 đến 434 MB |
| Markor (F-Droid, bản 164), `galaxy-s25` | 1 | 856 ms | 106 MB |

Chưa đo app nặng (nhiều ảnh, video, mạng) và chưa đo quá 20 instance.

Loạt đo có cửa sổ ở trên không dùng `galaxy-a56`: lúc đó máy này crash khi có cửa sổ. App vẽ khung 1078x2338, cửa sổ cần
1080x2340, nên `nativePresent` đọc quá cuối vùng nhớ của khung. Đã sửa bằng cách cho app đúng số pixel của thiết bị
(`scripts/display-size-check.py`).

### Hàng đợi khởi động

| | Mặc định | Lý do |
|---|---|---|
| Mở cùng lúc | 4 | Mở 20 cái mất khoảng 4 giây mà không làm khung hình đầu chậm đi |
| Chạy cùng lúc | 40 | Gấp đôi mức đã đo; nâng lên sau khi đo app nặng |
| Dự trù mỗi instance | 400 MB | Khoảng 3,5 lần app mẫu |
| Chừa cho máy | 16 GB | Hết phần này thì hàng đợi dừng, không mở thêm |

Một instance rời nhóm "đang mở" khi có khung hình đầu hoặc khi lỗi. Người dùng bấm mở bao nhiêu cũng được; phần dư nằm
trong hàng và hiện thứ tự.

Bấm mở là cửa sổ thiết bị hiện ngay (`--window nofocus`: nằm trên các cửa sổ khác nhưng không giành bàn phím), xếp lệch
nhau khi mở nhiều cái. "Mở ẩn" là lựa chọn phụ (`--window canvas`): chờ ở menu bar. Kéo cạnh cửa sổ chỉ phóng to thu nhỏ
hình, giữ tỷ lệ của thiết bị; độ phân giải và mật độ app thấy không đổi.

### adb và Android CLI

Mỗi instance đang mở là một thiết bị adb riêng, nên `adb -s` và `android --device=` điều khiển được nhiều cái cùng lúc.
Công tắc "Cho Android CLI/adb điều khiển" nằm trong tab Tổng quan và form tạo, mặc định bật, có hiệu lực từ lần mở sau.
Serial hiện ở cột ADB và tab Tổng quan, có nút chép; menu "Chép serial adb" chép của mọi instance đang chọn, mỗi dòng
một cái. Cổng adb chỉ nghe loopback nhưng không có mật khẩu, nên mọi tiến trình trên máy đều điều khiển được instance khi
công tắc bật; dòng chú thích dưới công tắc nói điều này. Serial giữ nguyên qua các lần mở nếu chỗ đó còn trống; hết 16
chỗ emulator thì dùng `localhost:PORT` (docs/instances.md, "adb and the Android CLI").

### Máy ảo Android

Có app tự kiểm mã của chính nó lúc chạy nên không mở được trong apksim. Với app đó, form tạo có mục "Loại" với lựa chọn
"Máy ảo Android": instance là máy ảo chính thức của Google, chạy APK nguyên bản.

| | Máy ảo Android |
|---|---|
| Cột Thiết bị | "Máy ảo Android". Tab Thiết bị ghi "1080 x 2340, cỡ màn hình A56" và model thật `sdk_gphone64_arm64`: chỉ cỡ màn hình giống A56, app vẫn biết đây là máy ảo |
| Form | Ẩn thiết bị, vùng và công tắc adb, vì cả ba cố định |
| Trạng thái lúc mở | "Đang khởi động Android", "Đang cài app", "Đang mở app" |
| Hàng đợi | Tính 4,5 GB RAM mỗi máy. Thiếu RAM thì máy ảo chờ, instance nhỏ phía sau vẫn được mở |
| Tối đa 2 máy | Máy thứ ba báo "Đã đủ 2 máy ảo Android" ngay trên dòng của nó |
| Thiếu SDK hoặc bản Android | Nói thiếu phần nào và cài ở đâu. App không tự cài |
| Hiện cửa sổ | Đưa cửa sổ máy ảo lên trước. Nếu nó đang chạy ẩn thì nói rõ cách mở lại có cửa sổ |
| Tab Sao lưu | Một bản cho mỗi máy, bản mới thay bản cũ, chỉ khôi phục vào chính máy đó, có hỏi lại |

Điều khoản, ngày sinh và đăng nhập do người dùng tự làm trong cửa sổ máy ảo.

## 5. Chưa hỗ trợ

apksim chưa có phần phía sau, nên giao diện không hiện "Nhân bản" và "Đổi proxy"; form tạo ghi proxy chưa hỗ trợ:

| Tính năng | Cần gì ở apksim |
|---|---|
| Proxy | `--proxy`: relay cho từng instance, chặn mạng khi proxy chết. Mật khẩu ở Keychain, chỉ relay đọc |
| Nhân bản; sao lưu và khôi phục instance thường | Chép slot bằng APFS clone; bản nhân có danh tính mới, khôi phục giữ danh tính cũ |
| Nhà mạng theo máy thật | Profile v2 |
| Xếp ô nhiều cửa sổ | Chọn màn hình và chia ô; hiện các cửa sổ chỉ xếp lệch nhau (`--window-cascade`) |

Riêng máy ảo Android đã có sao lưu và khôi phục (mục 4). Video trong một app lớn có lúc bị xanh ở máy ảo, chưa rõ nguyên nhân.

**Instance có gán proxy thì không mở được**, từ giao diện lẫn từ `apksim instance start`: chạy nó bây giờ là chạy bằng
mạng thật của máy.

Theo phép tính, màn hình 6K (3008x1692 pt) chứa khoảng 7 điện thoại cỡ thật, hoặc 42 cái ở cỡ 50% (14 cột, 3 hàng).

## 6. Giới hạn

- Chỉ có giao diện tối và tiếng Việt.
- Chưa sửa được thiết bị, vùng hoặc APK của instance đã tạo.
- Đã kiểm bằng phím và accessibility ở nền. Chưa kiểm kéo thả bằng chuột thật và cửa sổ phủ hết màn hình 6K.
- Chưa đóng gói phát hành, chưa công chứng.

## 7. Ghi chú kỹ thuật

- `ManagerCore` là logic thuần (lọc, token, gợi ý, kế hoạch tạo, hàng đợi, đọc `events`) và có test. `ApksimManager` là
  giao diện SwiftUI; bảng dùng `NSTableView`, lưới dùng `NSCollectionView`.
- `Backend.swift` là chỗ duy nhất gọi `apksim instance` và `apksim devices`; `DemoBackend.swift` thay nó khi có `--demo`.
- Từ macOS 14, `NSView` không tự cắt phần vẽ tràn. Ô bảng tự vẽ phải đặt `clipsToBounds = true`.
- Sau `noteNumberOfRowsChanged`, gọi `tile()`, nếu không thanh cuộn dọc còn lại của các dòng đã mất.
- Cửa sổ hẹp nhất là 1100: sidebar 220, danh sách 530, chi tiết 320. Toolbar trên danh sách dùng hết 530, nên thêm một nút
  vào đó thì phải có nút khác co lại (`MainToolbar.isNarrow`), nếu không sidebar và khung chi tiết bị đẩy ra ngoài cửa sổ.
- `--keys PIPE` nhận phím và cỡ cửa sổ (`size 1100x900`) qua named pipe và gửi thẳng vào cửa sổ của app, nên kiểm được bàn phím mà không chiếm focus
  (`KeyDriver.swift`). Popover ở nền không nhận phím theo cách này; hộp thoại và sheet thì nhận. Dựng bản để kiểm bằng
  `BUNDLE_ID=... manager/scripts/build-app.sh`, nếu không thì cỡ cửa sổ và cột của app đang dùng đổi theo.
