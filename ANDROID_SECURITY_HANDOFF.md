# CloudFolder Android Security v2.0

Nhánh `feature/security-v2` từ `phase12-rest-backend` tại `4f77a79bbfad1566b9c747faa2ec33197529d5ef`. Commit Android `622ea0fc24651963d31112f542c91e2899cb5294`. Xem danh sách tệp bằng `git diff --name-status 4f77a79 622ea0fc24651963d31112f542c91e2899cb5294`. Không chỉnh dịch vụ, kho dữ liệu hoặc khóa Backend.

## Phạm vi

- Profile → Trung tâm bảo mật dùng Material, MFA QR nội bộ và khóa nhập tay, xác nhận, mã khôi phục, tắt MFA, phiên, thu hồi và nhật ký phân trang theo account/files. Login 202 giữ challenge trong RAM. Không có đặt lại nếu mất cả hai yếu tố.
- Retrofit và OkHttp dùng HTTPS, CA demo giới hạn 10.0.2.2. Refresh tuần tự, chỉ thử lại request gốc một lần. Nếu kết quả refresh không rõ, giữ ngoại tuyến và yêu cầu đăng nhập lại. Logout thử thu hồi trước khi xóa cục bộ. Kiểm tra session ID khi đồng bộ, tải lên và đổi token.
- App Lock theo uid, khóa lại sau 60 giây nền. Vault dùng CryptoObject sinh trắc mạnh riêng, tự khóa khi ra nền hoặc không tương tác 60 giây. AES-256-GCM CFV1, IV 12 byte, tag cuối 16 byte, VMK bọc bằng Keystore theo uid, DEK mới từng tệp, AAD tách content/metadata/dek. Bản mã gửi lại giữ nguyên id trong phiên mở khóa. Xem văn bản (100.000 byte đầu) và ảnh trong RAM sau xác minh. Xuất SAF cần xác nhận. Bản xuất không thể thu hồi. Không gửi Vault sang AI/OCR hay lưu vào Room.
- Room dùng SQLCipher, khóa riêng bọc bằng Keystore, tệp room-v2.key trong noBackupFilesDir đánh dấu chuyển đổi cache. Cache preview 10 phút, tắt cache Coil, thu hẹp FileProvider. Kiểm tra chữ ký, debug, dấu hiệu root, cảnh báo gần nhất lưu nội bộ. R8 và thu gọn tài nguyên cho secureDemo/release.
- Đồng ý Gemini khi tìm kiếm, mở chat/tóm tắt và trước mô tả ảnh. Từ chối mô tả vẫn tải ảnh. WorkManager giữ lựa chọn. Chuyển bộ đọc Word cũ và POI sang test vì ứng dụng REST chỉ dùng nhận diện định dạng. Gemini là bên xử lý bên ngoài, vẫn có rủi ro prompt injection.

## Build và demo

Dùng JBR 21, Android SDK 36, debug keystore cục bộ mặc định đã tạo. Chạy `gradlew.bat assembleDebug assembleDebugAndroidTest testDebugUnitTest assembleSecureDemo --max-workers=2 "-Pkotlin.compiler.execution.strategy=in-process"`. Release thật cần cấu hình RELEASE_CERT_SHA256 (hex chữ thường, phân cách dấu phẩy) và endpoint có CA hệ thống. Không phát hành bản ký thử.

1. Chủ dự án bật HTTPS profile bảo mật và xác nhận CA tương ứng. Dùng một emulator có sinh trắc mạnh đã đăng ký. Cài bằng `adb install -r app/build/outputs/apk/secureDemo/app-secureDemo.apk`. Hai APK dùng chung applicationId và chữ ký thử. Không gỡ hoặc xóa dữ liệu vì sẽ mất khóa Vault.
2. Đăng ký tài khoản thử với mật khẩu 12–72 byte UTF-8. Vào Tôi → Trung tâm bảo mật, bật MFA, quét QR, lưu mã ngoại tuyến rồi đăng nhập bằng bước TOTP mới. Kiểm tra mã khôi phục chỉ dùng một lần, thu hồi phiên và nhật ký.
3. Bật khóa ứng dụng, để nền trên 60 giây, hủy prompt rồi mở lại. Vào Vault, đọc cảnh báo mất khóa, xác thực, thử tải lên tệp thử ≤15 MiB, xem, xuất và so hash. Khi quay lại từ SAF cần mở khóa lại. Thử từ chối Gemini và kiểm tra luồng tệp thường riêng.
4. Kiểm thử thiết bị bằng `adb install -r app/build/outputs/apk/debug/app-debug.apk`, `adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk`, `adb shell am instrument -w -e class necom.eduvn.cloudfolder.SecurityDeviceTest necom.eduvn.cloudfolder.test/androidx.test.runner.AndroidJUnitRunner`.

## Kết quả và giới hạn

- **PASS** Build JBR 21, 144 tác vụ, 7 phút 12 giây. Log `build/security-build.log`, mapping `app/build/outputs/mapping/secureDemo/mapping.txt`. Lint vital secureDemo đạt. Còn cảnh báo API thử nghiệm của Coil khi dọn cache.
- **PASS** 25/25 JVM, gồm 3 Vault (đối chiếu JCA và AAD, roundtrip, thay đổi tag/IV/metadata/DEK/uid/id/version/khóa, giới hạn đọc). Báo cáo `app/build/reports/tests/testDebugUnitTest/index.html`.
- **PASS** QA_API33 x86_64, 2/2 instrumented trong `build/security-device.log`. Room + SQLCipher mở lại fixture với khóa thử trong RAM, SQLite thường không đọc được bản sao. Retrofit validateEagerly và Android chặn cleartext. Chưa kiểm thử riêng vòng đời khóa Keystore qua khởi động lại tiến trình.
- **PASS** Cài cập nhật cả hai APK, không uninstall. Debug lần đầu timeout khi build đang chạy, kiểm tra lại am start -W trả ok 4318 ms. SecureDemo trả ok 8209 ms, MainActivity ở foreground, xác nhận có trường login và nút gửi. Để lại secureDemo trên máy thử.
- **PASS** apksigner xác minh hai APK cùng chứng thư thử. aapt2 xác nhận backup và cleartext tắt, chỉ debug bật debuggable. Launcher là thành phần xuất công khai không có quyền bảo vệ, các thành phần hệ thống của WorkManager/profile installer yêu cầu BIND_JOB_SERVICE hoặc DUMP. Không thấy mẫu khóa Gemini, private key, biến bí mật đã gán hay HTTP emulator trong DEX, resources.arsc, raw, assets. Phép quét mẫu có giới hạn.
- **FAIL** Kiểm tra sẵn sàng `GET https://127.0.0.1:8443/api/v1/auth/me` với CA demo trả curl (7), kết nối bị từ chối trước TLS, kể cả ngoài sandbox. Không khởi động hoặc thay đổi Backend.
- **NOT RUN** TLS thật (đúng/sai CA và hostname), login/MFA, phiên/refresh, khóa/hủy prompt, Vault qua sinh trắc, kiểm tra object và log, thiết bị khác, nhật ký, AI, hồi quy tệp thường/chia sẻ/thu hồi/thùng rác/offline trên Backend. Chưa chạy trên máy vật lý hoặc quét CVE. Chưa đủ bằng chứng nghiệm thu E2E.

| APK | SHA-256 |
| --- | --- |
| `app/build/outputs/apk/debug/app-debug.apk` | `284538FB8B97F0DB72BFA83CF20FA409FA07DB8511619066AA60320A5B5D043F` |
| `app/build/outputs/apk/secureDemo/app-secureDemo.apk` | `B4239437CD96088FE7CFEFFE1591717EB60FAB08525B971B2071420CA83C7AC4` |

Không thay đổi giao thức API/crypto có chủ ý. FLAG_SECURE áp dụng toàn MainActivity. Khi tạo lại Activity, bắt đầu lại điều hướng để tránh khôi phục trang được bảo vệ trước xác thực. Thiết bị mất khóa hoặc đổi sinh trắc có thể mất Vault vĩnh viễn. Không bảo đảm chống can thiệp tuyệt đối, xóa pháp chứng hay phần cứng bảo mật trên emulator.
