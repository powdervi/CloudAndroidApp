# CloudFolder Android Security v2.0

## Round 2B · 14–15/12/2026 ICT

Commit `cd718323a911a6cdf625998ec7ce741fc438e620` trên `feature/security-v2`. Nền Android `622ea0f`, bằng chứng trước đó `1f0451b`. Một emulator QA_API33 x86_64, Backend demo Round 2A qua HTTPS 8443, chỉ tài khoản và tệp tổng hợp mới. Cài cập nhật bằng adb install -r. Không thay đổi Backend hay dữ liệu cũ.

| Kết quả | Kiểm tra thực tế |
| --- | --- |
| PASS · Build | Debug, AndroidTest và secureDemo R8 + lint vital. Sửa phạm vi FLAG_SECURE và thêm nút xác thực lại nếu prompt Vault đóng khi trở về từ SAF. |
| PASS · TLS Android | CA demo + đúng host trả 401 có request ID khi chưa đăng nhập. CA khác gây SSLHandshakeException. CA đúng với wrong.invalid gây SSLPeerUnverifiedException. |
| PASS · Phiên | Sau khi JWT hết hạn tự nhiên, 4 GET auth/me đồng thời thành công, giữ sessionId, cả hai token đổi và được lưu lại. Thu hồi phiên khác qua API khiến JWT cũ trả 401. |
| PASS · SQLCipher | CSDL ứng dụng thật đọc được Receipt.txt bằng Room. SQLite thường không đọc được bản sao. Khóa Keystore của Room, phiên và Vault không xuất được. Chế độ máy bay + khởi động lại tiến trình vẫn thấy tệp, kiểm tra lại trong thư mục khi có banner offline. Dấu băm wrapper không đổi. |
| PASS · Vault | BiometricPrompt + CryptoObject trên vân tay emulator. Tệp 43 B qua SAF, tải về 59 B, metadata mã hóa, không thấy tên và nội dung gốc trong phản hồi. SHA-256 giải mã và xuất SAF đều là `fa02c01b33eb2113e43a1a5a80ffa6206550d33adb9093bc7410c9865bff3082`. Thay tag, metadata, DEK bọc, uid hoặc VMK trên bản sao đều bị từ chối. Sai device hoặc tài khoản khác 403, không vào sync, AI 404. |
| PASS · API thật | Register/login, setup, 202, TOTP đúng, replay OTP và recovery lần hai 401, disable hủy phiên. Upload có idempotency, download khớp hash, Range 206, rename, move, share, viewer rename 403, unshare rồi cùng JWT tải 404, trash/restore. Gemini search, chat đúng mã thử, summary TXT/PDF/DOCX, thiếu consent 403. Audit account và files có sự kiện tương ứng. |
| PASS · secureDemo | Tài khoản mới tạo từ Android, đổi A → B không thấy tệp cũ. QR hiển thị, nhập khóa tay tạo TOTP, 8 mã khôi phục, challenge trước Trang chủ, đăng nhập và tắt MFA. Sau logout, API xác nhận không còn phiên A ngoài phiên kiểm tra. |
| PASS · Khóa và ghi hình | Sau 66 giây chạy nền có prompt, hủy vẫn khóa, vân tay mới mở. dumpsys xác nhận SECURE trên đăng nhập, App Lock và Trung tâm bảo mật (gồm MFA, recovery, Vault), tự gỡ khi về Profile và Trang chủ. |
| PASS · AI và audit | Từ chối trong UI không tăng AI_REQUEST. Đồng ý tìm kiếm tạo sự kiện mới. Mở được cả hai nhật ký. Preview trong Vault đúng từng ký tự, xuất SAF trùng hash sau khi dùng Xác thực lại. |
| PASS · Vòng đời | A đăng xuất → B → A, vân tay mở lại đúng tệp sau đổi phiên và khởi động lại tiến trình. Xác nhận xóa riêng tệp Vault mới và thu hồi phiên hiện tại trên UI. API xác nhận danh sách Vault rỗng và phiên cũ không còn. |
| PASS · Tệp thường | Từ chối mô tả AI trên secureDemo, WorkManager vẫn tải ảnh, imageDescription trống và SHA-256 tải xuống khớp. Mở trang chi tiết có preview, không bật SECURE. Đã đăng xuất sau thử nghiệm. |

Bằng chứng cục bộ trong `build/round2b.log` (UTC, request ID), `build/round2b-{tls,actualCache,vaultIntegrity,naturalExpiry}.log` (4/4), `build/round2b-{build,testbuild}.log`. Lần đọc preview đầu so trực tiếp XML chưa giải mã ký tự xuống dòng nên báo FAIL. Đã so lại đúng nội dung và kiểm tra độc lập bằng SHA-256. Cache được kiểm tra lại sau khi sync xong.

Đối chiếu X-Request-Id trên demo gồm TOTP replay `d7d3ea2d-7dc3-4661-bd60-a9db0233a62c` (401), tải sau unshare `65b0c933-959a-4731-a6a0-f402f0b3dbd4` (404), Vault download `b3b9c80b-11c3-47e9-8519-f3312c63e68d` (200) và AI trên Vault `745969df-eacb-46d2-b44a-e651a8def552` (404). Các mã lỗi dự kiến đều đạt. Không còn FAIL mở.

**NOT RUN** Quét QR bằng máy thứ hai, đổi/xóa vân tay, thử trên máy vật lý, kiểm thử giả mạo hệ thống và quét CVE. Chỉ xác minh bản mã phía server qua API tải và danh sách, không mở MySQL/MinIO hoặc đọc log riêng của Backend. Hồi quy REST không đồng nghĩa mọi thao tác đều đã bấm qua UI. Không phát hiện lỗi Backend cần chuyển xử lý.

| APK | SHA-256 |
| --- | --- |
| `app/build/outputs/apk/debug/app-debug.apk` | `0AF3CBFE3AA85A7B8BEBEAD39E3DDCCB155730724BCFF90DF73AA786198999F5` |
| `app/build/outputs/apk/secureDemo/app-secureDemo.apk` | `7B6E88E58424CB8495311BAB041B4597B8F714898A91693D8C95207D39F90594` |

## Build và demo

Dùng JBR 21, Android SDK 36, debug keystore cục bộ mặc định đã tạo. Chạy `gradlew.bat assembleDebug assembleDebugAndroidTest assembleSecureDemo --max-workers=2 "-Pkotlin.compiler.execution.strategy=in-process"`. Release thật cần cấu hình RELEASE_CERT_SHA256 (hex chữ thường, phân cách dấu phẩy) và endpoint có CA hệ thống. Không phát hành bản ký thử.

1. Chủ dự án bật HTTPS profile bảo mật và xác nhận CA tương ứng. Dùng một emulator có sinh trắc mạnh đã đăng ký. Cài bằng `adb install -r app/build/outputs/apk/secureDemo/app-secureDemo.apk`. Hai APK dùng chung applicationId và chữ ký thử. Không gỡ hoặc xóa dữ liệu vì sẽ mất khóa Vault.
2. Đăng ký tài khoản thử với mật khẩu 12–72 byte UTF-8. Vào Tôi → Trung tâm bảo mật, bật MFA, quét QR, lưu mã ngoại tuyến rồi đăng nhập bằng bước TOTP mới. Kiểm tra mã khôi phục chỉ dùng một lần, thu hồi phiên và nhật ký.
3. Bật khóa ứng dụng, để nền trên 60 giây, hủy prompt rồi mở lại. Vào Vault, đọc cảnh báo mất khóa, xác thực, thử tải lên tệp thử ≤15 MiB, xem, xuất và so hash. Khi quay lại từ SAF cần mở khóa lại. Thử từ chối Gemini và kiểm tra luồng tệp thường riêng.
4. Kiểm thử thiết bị bằng `adb install -r app/build/outputs/apk/debug/app-debug.apk`, `adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk`, `adb shell am instrument -w -e class necom.eduvn.cloudfolder.SecurityDeviceTest necom.eduvn.cloudfolder.test/androidx.test.runner.AndroidJUnitRunner`.

Round 2B dùng lớp `Round2DeviceTest` trong AndroidTest. Chạy từng phương thức với `-e class necom.eduvn.cloudfolder.Round2DeviceTest#<method> -e fixture <tag> -e sha <sha256> -e expiry yes`. Dùng tài khoản mới có email bắt đầu bằng tag r2b và sáu chữ hoặc số, miền demo.test. Đồng bộ Receipt.txt và tạo một tệp Vault <tag>.txt trước khi thử. Với naturalExpiry, khởi chạy khi còn đăng nhập rồi chờ JWT hết hạn. Với vaultIntegrity, xác thực vân tay khi được nhắc. Không chia sẻ log chứa dữ liệu bí mật.
