# Android Handoff: chuyển từ Firebase sang backend REST

Ngày: 2026-12-14 · Nhánh: `phase12-rest-backend` (tách từ `phase11-redesign` @ `d02c22c`) · Code: commit `ef86d1b`; tài liệu QA: commit kế tiếp (xem `git log`).

## 1. Đã migration

| Phần | Cách làm |
|---|---|
| Mạng | Retrofit 2.11 + OkHttp 4.12 + Gson (`data/remote/ApiService`, `di/NetworkModule`). Một `OkHttpClient` dùng chung cho API, tải file và Coil. |
| Base URL | `BuildConfig.API_BASE_URL`, đọc `API_BASE_URL` trong `local.properties`, mặc định `http://10.0.2.2:8080/api/v1/`. Cleartext HTTP chỉ bật ở bản debug (`manifestPlaceholders`). |
| Auth | register / login / refresh / logout qua API. Phiên lưu trong `SessionStore`: AES-256-GCM, khóa nằm trong Android Keystore. `AuthInterceptor` chỉ gắn Bearer cho đúng host:port backend. `TokenAuthenticator`: 401 thì refresh một lần rồi gửi lại; dùng `synchronized` để các request đồng thời không dùng lại refresh token đã xoay; chỉ xóa phiên khi refresh bị từ chối (401/400), mất mạng thì giữ phiên. Phiên hết hạn thì `MainActivity` về màn đăng nhập. `allowBackup=false`. |
| Logout | Hủy và dọn hàng đợi upload; xóa phiên, Room, `cache/open` và cache ảnh của Coil (bộ nhớ và đĩa); gọi `/auth/logout` (best-effort). |
| Sync | `CloudSync.syncNow()` gọi `GET /sync`, rồi `dao.replaceAll` (folders + files + thời điểm sync trong 1 transaction). Lỗi thì giữ nguyên Room. Không ghi kết quả nếu user đã đổi (có mutex ghi và mutex khi logout). Sync khi login, sau mỗi thao tác ghi, kéo để làm mới (thêm `SwipeRefreshLayout` ở danh sách tệp), và mỗi 15s khi có màn hình đang hiển thị (mở app / quay lại foreground thì sync ngay). Banner offline và thời điểm sync cuối giữ nguyên. |
| Thư mục / tệp | create, rename, move (`/resources/move`), get. `downloadUrl` tương đối được resolve theo origin bằng `HttpUrl.resolve` (không lặp `/api/v1`). |
| Upload | Multipart `file`, `folderId`, `extractedText` (OCR ML Kit vẫn chạy trên máy). `Idempotency-Key` = id WorkRequest. Worker gắn với uid tạo ra nó. Retry chỉ khi lỗi mạng / 5xx; không retry validation, quota (507), quá lớn (413), quyền. Progress, notification, hủy giữ nguyên. |
| Download / preview | OkHttp có JWT; Coil dùng client đó (`CloudFolderApp : ImageLoaderFactory`). SAF, tải hàng loạt, FileProvider, mở bằng app khác giữ nguyên. |
| Chia sẻ | `ShareRepository` gọi `/shares*`. `Share.id` là UUID của server. Màn hình chia sẻ tải lại mỗi 15s và ngay sau share/unshare. Dữ liệu được chia sẻ không ghi vào Room. |
| Thùng rác | trash / restore (`mode` + `restoredParentNames` lấy từ server) / delete / empty qua API. Đã bỏ `purgeExpiredTrash` phía app. Hoàn tác dùng restore API. |
| AI | `AiService`: `/ai/search`, `/ai/files/{id}/summary`, `/ai/files/{id}/chat` (history = các lượt trước, role `user`/`model`, không gồm câu đang hỏi). Mô tả ảnh do server tự làm; app sync lại sau 10s và 30s. Không còn gọi Gemini, gửi bytes tài liệu hay `updateFileSummary` / `updateImageDescription` từ app. |
| Đã xóa | `FirebaseModule`, `DocumentContentLoader`, `ImageCompressor`, `ImageDescriptionTest`, `app/google-services.json` (bỏ khỏi git), `@PropertyName`. |

## 2. Build

- `./gradlew assembleDebug testDebugUnitTest`: **BUILD SUCCESSFUL** (JDK = JBR 21 của Android Studio).

## 3. Đã chạy thực tế (emulator `QA_API33`, backend :8080 + MySQL local + MinIO Docker, 2 tài khoản mới `demoa035200@demo.test` và `demob035200@demo.test`, mật khẩu `demo123`)

- Đăng ký A và B, đăng nhập, đăng xuất; sau khi đăng xuất, B không thấy dữ liệu của A.
- Đóng hẳn app rồi mở lại: vẫn đăng nhập, dữ liệu còn.
- Refresh token: phiên A kéo dài hơn 15 phút, các thao tác sau khi access token hết hạn vẫn chạy. DB có 1 lần xoay token: 3 token, trong đó 2 đã thu hồi.
- Tạo thư mục.
- Upload ảnh: OCR có chữ, mô tả AI do server tạo hiện ra sau khi sync.
- Upload `kế hoạch dự án.txt`: tên tiếng Việt giữ đúng.
- Preview ảnh qua Coil có JWT.
- Tải xuống qua SAF: đúng byte (16589 B).
- Đổi tên tệp; di chuyển 1 mục; chọn nhiều rồi di chuyển hàng loạt.
- Chia sẻ thư mục A → B. Email không tồn tại hiện thông báo tiếng Việt của server. B thấy mục ở "Với tôi", duyệt được thư mục, mở tệp chỉ xem, tải xuống được.
- Gỡ chia sẻ: "Tôi đã chia sẻ" cập nhật ngay; `/shares/with-me` của B trả `[]`.
- Thùng rác:
  - xóa rồi khôi phục (IN_PLACE);
  - xóa tệp, sau đó xóa thư mục cha → hiện 2 dòng, hộp thoại hỏi chế độ, chọn WITH_PARENTS, thông báo đúng tên thư mục;
  - xóa vĩnh viễn.
- AI: Search (chip "Hóa đơn" / "7 ngày qua", 1 kết quả), Summary, Chat 2 lượt (lượt 2 hiểu ngữ cảnh lượt 1).
- Offline:
  - backend tắt → banner "Đang offline", dữ liệu vẫn hiện; backend chạy lại → banner tự tắt;
  - tắt mạng emulator rồi mở lại app → duyệt được, không bị đăng xuất.
- Không có crash trong logcat.

## 4. Final QA (2026-12-14, trước buổi báo cáo)

- **Bị chặn, không chạy được trên máy:**
  - Lúc QA, backend :8080, Docker Desktop (MinIO) và emulator đều đã tắt; máy chỉ còn khoảng 1,2 GB RAM trống. Trước đó, emulator và backend do Android Agent chạy đã bị dừng vì máy thiếu RAM.
  - Theo quy định phối hợp, tôi **không tự khởi động backend** và báo Project Owner. Vì vậy chưa có luồng nào được chạy lại trên máy trong đợt này.
- **Đã rà code các luồng chưa test, đối chiếu `API_CONTRACT.md`:**
  - AI cho PDF/DOCX/ảnh: app chỉ gửi `fileId`; server tự đọc nội dung, lỗi 413/422 có thông báo tiếng Việt.
  - Upload retry: retry khi lỗi mạng/5xx, dùng cùng Idempotency-Key; không retry 400/413/507.
  - Tải hàng loạt, mở bằng app khác, `TO_ROOT`, Hoàn tác (restore `withParents=false`), Dọn sạch (`DELETE /trash`).
  - Kết quả: **không thấy bug, không sửa code**.
- **Build:** `assembleDebug testDebugUnitTest` → **BUILD SUCCESSFUL**. APK: `app/build/outputs/apk/debug/app-debug.apk` (khoảng 64 MB), build từ code commit `ef86d1b`. Đợt QA chỉ đổi tài liệu, không đổi code.

## 5. Lỗi, blocker, chưa xác minh

- **Backend bị dừng giữa phiên test** (khoảng 04:01) và các tiến trình nền bị dừng sau đó: rất có thể do máy thiếu RAM (16 GB, chạy cùng lúc IDE, Android Studio, emulator, Docker và backend). Không sửa code backend.
- **Chưa xác minh trên máy** (đã rà code, xem mục 4):
  - hủy upload và upload retry khi mất mạng giữa chừng;
  - đăng xuất trong lúc đang upload;
  - tự về màn đăng nhập khi refresh bị từ chối;
  - tóm tắt/hỏi đáp PDF, Word, ảnh;
  - "Dọn sạch" thùng rác, tải hàng loạt, "Mở bằng ứng dụng khác";
  - lựa chọn TO_ROOT trong hộp thoại khôi phục;
  - Hoàn tác bằng Snackbar (snackbar biến mất trước khi script kịp bấm; nó dùng cùng restore API đã test);
  - chạy trên điện thoại thật.
- **Người được chia sẻ không có nút AI:** UI cũ không hiện nút AI cho tệp chỉ xem. Đã giữ nguyên UI. `DocumentChatViewModel` đã dùng `fetchFile` nên sẵn sàng nếu sau này thêm nút.
- **Không còn real-time:** dữ liệu cập nhật bằng polling 15s.
- **Còn thư viện `com.google.firebase:firebase-components/encoders` trong runtime:** chúng đến gián tiếp từ ML Kit (OCR), không phải Firebase Auth/Firestore/Storage, và không cần `google-services.json`.

## 6. Firebase đã gỡ chưa

- Đã gỡ: Auth, Firestore, Storage SDK, plugin google-services, Generative AI SDK, `GEMINI_API_KEY` khỏi BuildConfig.
- Source không còn import nào của `com.google.firebase` hay `generativeai`.
- Firebase project cũ và dữ liệu trên đó không bị đụng tới.

## 7. Yêu cầu cho Backend Agent

Không có thay đổi contract nào bắt buộc; Android dùng đúng `API_CONTRACT.md`. Hai đề xuất tùy chọn:

- Thêm endpoint nhẹ kiểu `GET /sync?since=` để polling bớt tốn.
- Trước demo: tắt bớt IDE/emulator không dùng để backend không bị thiếu RAM.

## 8. Chạy demo

1. Backend (trong `cloufolder-backend`):
   - `docker compose up -d` để chạy MinIO;
   - `$env:JAVA_HOME='C:\Program Files\Java\jdk-21'; .\mvnw.cmd spring-boot:run`;
   - kiểm tra `http://localhost:8080/api/v1/sync` trả 401.
2. Android:
   - mở project bằng Android Studio (JBR 21) và chạy bản debug trên emulator, hoặc `./gradlew installDebug`;
   - điện thoại thật: thêm `API_BASE_URL=http://<IP LAN của PC>:8080/api/v1/` vào `local.properties`, build lại, và mở firewall cho cổng 8080.
3. Đăng ký 2 tài khoản mới, hoặc dùng `demoa035200@demo.test` / `demob035200@demo.test` (mật khẩu `demo123`).
4. Sau khi backend chạy, nên thử nhanh các luồng chưa xác minh ở mục 5 trước khi demo, theo thứ tự: AI trên PDF/DOCX, Hoàn tác, TO_ROOT, Dọn sạch, tải hàng loạt, mở bằng app khác.
