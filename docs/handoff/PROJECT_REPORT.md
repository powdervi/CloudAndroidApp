# CloudFolder: Báo cáo bàn giao dự án (Android)

> **Người đọc:** Tech Lead, Solution Architect (SA), thành viên mới nhận dự án.
> **Phạm vi:** app Android `CloudFolder`, nhánh `phase12-rest-backend`. Backend Spring Boot nằm ở repo riêng `cloufolder-backend`, có hợp đồng API trong `API_CONTRACT.md`.
> **Trạng thái migration và kết quả test:** xem [`ANDROID_HANDOFF.md`](../../ANDROID_HANDOFF.md).

## Mục lục

1. [Tóm tắt](#1-tóm-tắt)
2. [Chức năng](#2-chức-năng)
3. [Công nghệ](#3-công-nghệ)
4. [Kiến trúc](#4-kiến-trúc)
5. [Cấu trúc mã nguồn](#5-cấu-trúc-mã-nguồn)
6. [Dữ liệu](#6-dữ-liệu)
7. [Luồng nghiệp vụ chính](#7-luồng-nghiệp-vụ-chính)
8. [Điều hướng và giao diện](#8-điều-hướng-và-giao-diện)
9. [AI](#9-ai)
10. [Bảo mật](#10-bảo-mật)
11. [Kiểm thử](#11-kiểm-thử)
12. [Build và chạy](#12-build-và-chạy)
13. [Quy ước code](#13-quy-ước-code)
14. [Hạn chế và nợ kỹ thuật](#14-hạn-chế-và-nợ-kỹ-thuật)
15. [Phụ lục](#15-phụ-lục)

---

## 1. Tóm tắt

**CloudFolder** là app Android lưu trữ tệp trên đám mây, kiểu một "Google Drive thu nhỏ". Người dùng có thể:
- đăng nhập, tải tệp hoặc ảnh lên, sắp xếp vào thư mục lồng nhau;
- chia sẻ quyền xem cho người khác;
- dùng AI để tìm kiếm bằng câu tự nhiên, tóm tắt hoặc hỏi đáp về nội dung tài liệu.

Từ phase 12, app **không còn dùng Firebase**. Mọi dữ liệu đi qua **REST API của backend Spring Boot** (MySQL, MinIO, JWT). Gemini cũng chỉ được gọi từ server.

| Hạng mục | Giá trị |
|---|---|
| Nền tảng | Android native, Kotlin, một module `:app`, package `necom.eduvn.cloudfolder` |
| SDK | `minSdk 26`, `targetSdk/compileSdk 36` |
| Kiến trúc | MVVM + Repository, Hilt DI, offline-first (Room làm cache, đồng bộ qua `GET /sync`) |
| Backend | Spring Boot REST `…/api/v1/`, xác thực JWT (access token và refresh token xoay vòng), MySQL, MinIO |
| AI | Do backend xử lý (`/ai/*`, Gemini). Trên máy chỉ chạy OCR bằng ML Kit |
| Giao diện | View/XML + ViewBinding, Material 3, thiết kế "Trang nhất" |

**Điểm mạnh:**
- Phân lớp rõ: Fragment chỉ hiển thị, ViewModel giữ trạng thái, Repository là cửa duy nhất ra mạng. Lúc migration, UI và ViewModel gần như không phải sửa.
- Offline-first: UI đọc từ Room, nên mất mạng vẫn duyệt được tệp. Mất mạng **không** làm đăng xuất.
- Phân quyền, luật thùng rác, dọn rác 30 ngày và khóa Gemini đều nằm **phía server**. Đây là các rủi ro lớn nhất của bản Firebase cũ, nay đã hết.
- Upload chạy nền bằng WorkManager, có retry và Idempotency-Key nên retry không tạo tệp trùng.

---

## 2. Chức năng

| Nhóm | Chức năng | Thành phần chính |
|---|---|---|
| Tài khoản | Đăng ký, đăng nhập, đăng xuất (xóa phiên, Room, cache; hủy upload); tự về màn đăng nhập khi phiên hết hạn | `AuthFragment`, `ProfileFragment`, `MainActivity` |
| Trang chủ | Lời chào, ô tìm kiếm AI, dung lượng, "Gần đây", thư mục gốc | `HomeFragment` |
| Quản lý tệp | Thư mục lồng nhau, breadcrumb, sắp xếp, tìm tức thì, danh sách/lưới, kéo để làm mới | `FolderBrowserFragment` |
| | Tạo, đổi tên, di chuyển; chọn nhiều để di chuyển, tải xuống hoặc xóa | `AddNewSheet`, `MovePickerDialog` |
| Tải lên / xuống | Tải lên chạy nền (hàng đợi, hủy, thông báo), chụp ảnh, tải xuống qua SAF, tải cả lô, mở bằng app khác | `UploadWorker`, `FileDetailFragment` |
| Chia sẻ (chỉ xem) | Chia sẻ theo email, gỡ chia sẻ; tab "Với tôi" và "Tôi đã chia sẻ" | `ShareSheet`, `SharedHubFragment`, `SharedBrowserFragment` |
| Thùng rác | Xóa mềm, Hoàn tác, khôi phục (tại chỗ, kèm thư mục cha, hoặc về gốc), xóa vĩnh viễn, dọn sạch | `TrashFragment` |
| AI | Tìm kiếm bằng câu tự nhiên (chip "AI hiểu là"); tóm tắt; hỏi đáp có ngữ cảnh; mô tả ảnh tự động | `AiSearchFragment`, `DocumentChatFragment` |
| Khác | Thống kê theo loại tệp; giao diện Sáng/Tối/Theo hệ thống; banner offline | `StatisticsFragment`, `AppPrefs` |

**Quyền** do backend quyết định theo từng tài nguyên. Chủ sở hữu có toàn quyền. Người được chia sẻ chỉ được xem và tải; quyền này áp dụng cho cả cây con của thư mục được chia sẻ.

---

## 3. Công nghệ

| Lớp | Công nghệ | Phiên bản |
|---|---|---|
| Ngôn ngữ / build | Kotlin 2.0.21, AGP 8.13, KSP | JVM target 11 |
| Mạng | Retrofit + converter-gson, OkHttp | 2.11.0 / 4.12.0 |
| DI | Hilt (+ hilt-work) | 2.52 |
| Bất đồng bộ | Coroutines + Flow | |
| Cache | Room | 2.6.1 (DB version 4) |
| Tác vụ nền | WorkManager | 2.9.1 |
| Điều hướng | Navigation Component | 2.8.4 |
| Ảnh | Coil, dùng chung OkHttpClient có JWT | 2.5.0 |
| OCR | ML Kit Text Recognition (trên máy) | 16.0.1 |
| Biểu đồ | MPAndroidChart | |

Firebase Auth, Firestore, Storage, plugin `google-services` và Generative AI SDK **đã gỡ hết**.

---

## 4. Kiến trúc

### 4.1. Sơ đồ

```mermaid
flowchart TB
    subgraph UI["UI (ui/*)"]
        F[Fragment] --> VM[ViewModel<br/>StateFlow + Channel]
    end
    subgraph DATA["Data (data/*)"]
        REPO[CloudRepository<br/>ShareRepository<br/>AiService]
        SYNC[CloudSync<br/>GET /sync → Room]
        ROOM[(Room)]
        WORK[UploadScheduler<br/>UploadWorker]
        NET[data/remote<br/>ApiService · SessionStore<br/>AuthInterceptor · TokenAuthenticator]
    end
    subgraph SERVER["Backend Spring Boot"]
        API[REST /api/v1]
        DB[(MySQL)]
        S3[(MinIO)]
        GEM[Gemini]
    end
    VM --> REPO
    VM --> WORK
    WORK --> REPO
    REPO -- đọc --> ROOM
    REPO -- ghi --> NET
    SYNC --> NET
    SYNC -- replaceAll --> ROOM
    NET -- HTTP + Bearer JWT --> API
    API --> DB
    API --> S3
    API --> GEM
```

### 4.2. Nguyên tắc

| Nguyên tắc | Cách làm |
|---|---|
| Fragment mỏng | Fragment chỉ vẽ `uiState`, mở dialog và xử lý Activity Result; không gọi Repository. |
| Một nguồn sự thật | UI đọc từ **Room**. Thao tác ghi gọi API, sau đó `syncAfterWrite()` gọi `/sync` và Room phát lại cho UI. ViewModel không tự sửa danh sách. |
| `Result<T>` / `Flow` | Thao tác một lần là `suspend fun …(): Result<T>` (helper `apiResult {}`). Lỗi HTTP được chuyển thành `ApiException` mang thông báo tiếng Việt từ server; lỗi mạng thành `NetworkException`. |
| ViewModel không giữ Context | Thông báo dạng `UiText`, Fragment mới chuyển thành chuỗi. |
| Đồng bộ chỉ chạy khi cần | `CloudSync.whileSyncing` cùng `shareIn(WhileSubscribed(5_000))`: màn hình ẩn quá 5 giây thì ngừng polling. |
| Hàm thuần để test | `TrashRules`, `buildItems`, `descendantIds`, `crumbsFor`, `SearchText`. |

### 4.3. Ví dụ: đổi tên thư mục

```mermaid
sequenceDiagram
    participant VM as FolderBrowserViewModel
    participant R as CloudRepository
    participant API as Backend
    participant S as CloudSync
    participant DB as Room
    VM->>R: updateFolderName(id, name)
    R->>API: PATCH /folders/{id}/rename
    API-->>R: Folder
    R->>DB: ghi bản mới ngay
    R->>S: syncNow()
    S->>API: GET /sync
    S->>DB: replaceAll (1 transaction)
    DB-->>VM: Flow phát lại → UI cập nhật
```

### 4.4. Đồng bộ (`data/sync/CloudSync`)

- `syncNow()` gọi `GET /sync`, trả về toàn bộ folder và file của user, kể cả đã xóa. Kết quả được ghi bằng `dao.replaceAll` trong **một transaction**, kèm thời điểm sync.
- Sync được gọi khi:
  - đăng nhập;
  - mở app hoặc quay lại foreground;
  - sau mỗi thao tác ghi;
  - kéo để làm mới;
  - **mỗi 15 giây** khi có màn hình đang hiển thị.
- **Request lỗi thì không xóa Room.** Gặp lỗi mạng thì bật cờ `offline` (banner "Đang offline — dữ liệu cập nhật lúc …"); sync thành công thì tắt cờ.
- Có mutex ghi: nếu user đã đổi giữa chừng (đăng xuất hoặc đổi tài khoản) thì bỏ kết quả, không ghi dữ liệu của tài khoản cũ.
- Dữ liệu **được chia sẻ cho mình** không ghi vào Room. `ShareRepository` đọc trực tiếp `/shares/*` (polling 15 giây, cập nhật ngay sau mỗi lần chia sẻ hoặc gỡ chia sẻ).

### 4.5. Phiên đăng nhập (`data/remote`)

- `SessionStore` lưu `uid, email, accessToken, refreshToken`, mã hóa AES-256-GCM bằng khóa trong **Android Keystore**. `allowBackup=false`.
- `AuthInterceptor` chỉ gắn `Authorization: Bearer` cho đúng host:port của backend đã cấu hình. Không gắn cho `/auth/*` (trừ `/auth/me`) và không gửi JWT tới host khác.
- `TokenAuthenticator` xử lý khi gặp 401:
  - gọi `/auth/refresh` **một lần** rồi gửi lại request. Khối `synchronized` đảm bảo các request đồng thời không dùng lại refresh token đã bị xoay;
  - refresh bị từ chối (401/400): xóa phiên, `MainActivity` về màn đăng nhập;
  - lỗi mạng hoặc 5xx: **giữ phiên**.
- `ApiConfig.absolute()` chuyển `downloadUrl` tương đối (`/api/v1/files/{id}/download`) thành URL đầy đủ theo origin của base URL, không lặp `/api/v1`.

---

## 5. Cấu trúc mã nguồn

```
app/src/main/java/necom/eduvn/cloudfolder/
├── CloudFolderApp.kt        # @HiltAndroidApp; WorkManager (HiltWorkerFactory); Coil ImageLoader dùng OkHttp có JWT
├── MainActivity.kt          # NavHost + bottom nav; theo dõi phiên hết hạn
├── di/
│   ├── NetworkModule.kt     # OkHttpClient (interceptor + authenticator), Retrofit ApiService
│   └── DatabaseModule.kt    # Room
├── data/
│   ├── CloudRepository.kt   # Auth, thư mục/tệp, upload, download, di chuyển, thùng rác
│   ├── ShareRepository.kt   # /shares/*
│   ├── TrashRules.kt        # Luật thùng rác dạng hàm thuần (server cũng theo luật này); UI dùng để hiện "nơi ở cũ"
│   ├── remote/              # ApiService, ApiModels, ApiErrors, SessionStore, AuthInterceptors
│   ├── ai/AiService.kt      # /ai/search, /ai/files/{id}/summary, /ai/files/{id}/chat
│   ├── sync/CloudSync.kt    # GET /sync → Room, trạng thái offline, polling
│   ├── local/               # Room: Entities, DAO (replaceAll), Database
│   ├── upload/              # UploadScheduler, UploadWorker, UploadNotifier
│   ├── model/               # Folder, CloudFile, Share (khớp JSON của API)
│   └── prefs/AppPrefs.kt
├── ui/                      # Mỗi màn = Fragment + ViewModel (auth, home, browser, detail, shared, share,
│                            # trash, statistics, ai, chat, profile, move, add, common)
└── util/                    # SearchText, FormatUtils, DocumentTextExtractor (isWordDocument)
```

---

## 6. Dữ liệu

### 6.1. Model (theo `API_CONTRACT.md`)

- **Folder**: `id, name, ownerId, parentFolderId, isDeleted, deletedAt, sharedWith, createdAt`.
- **CloudFile**: `id, name, folderId, ownerId, downloadUrl, mimeType, sizeBytes, isDeleted, deletedAt, extractedText, summary, imageDescription, sharedWith, createdAt`.
- **Share**: `id` là UUID của server, cùng tài nguyên, chủ sở hữu và người nhận.

**Quy ước:**
- Gốc là **chuỗi rỗng `""`**, không phải `null`. **Không được đổi.**
- `deletedAt > 0` nghĩa là gốc thùng rác (một dòng trong màn Thùng rác).
- `deletedAt = 0` cùng `isDeleted` nghĩa là bị xóa kéo theo thư mục cha.
- Tệp lưu trên MinIO; app **không bao giờ** truy cập MinIO hay URL công khai mà luôn đi qua `downloadUrl` của backend (có JWT).

### 6.2. Room (cache, DB version 4)

| Bảng | Nội dung |
|---|---|
| `folders`, `files` | Bản sao dữ liệu của chính user (index theo owner + parent) |
| `sync_info` | Thời điểm sync cuối |

Room dùng destructive migration vì chỉ là cache. Đăng xuất thì xóa sạch.

---

## 7. Luồng nghiệp vụ chính

### 7.1. Khởi động và xác thực

1. `MainActivity.buildGraph()`: nếu có phiên đã lưu thì vào `home_graph`, không thì `authFragment`.
2. Đăng nhập hoặc đăng ký (`/auth/login`, `/auth/register`): lưu phiên, `requestSync()`, rồi `AppChrome.openMain()`.
3. Đăng xuất thực hiện lần lượt:
   - hủy và dọn hàng đợi upload;
   - xóa phiên, Room, `cache/open` và cache ảnh của Coil;
   - gọi `/auth/logout` (best-effort, timeout 10 giây).

### 7.2. Tải lên

```mermaid
sequenceDiagram
    participant S as AddNewSheet
    participant Q as UploadScheduler
    participant W as UploadWorker
    participant R as CloudRepository
    participant API as Backend
    S->>Q: enqueue(uri, folderId) (giữ quyền URI lâu dài)
    Q->>W: OneTimeWork (cần mạng, backoff), gắn uid người tạo
    W->>W: uid khác user hiện tại → hủy
    W->>R: uploadFile(folderId, uri, key = work id)
    R->>R: OCR ML Kit nếu là ảnh
    R->>API: POST /files (multipart file, folderId, extractedText)<br/>Idempotency-Key
    API-->>R: CloudFile (server tự mô tả ảnh bằng Gemini)
    W->>W: syncNow (+ sync lại sau 10 giây và 30 giây nếu là ảnh)
```

- **Có retry** (tối đa 5 lần) khi lỗi mạng, 500/502/503/504, hoặc 401 mà phiên vẫn còn.
- **Không retry** khi lỗi dữ liệu không hợp lệ (400), quá lớn (413), hết dung lượng (507), hoặc không có quyền.
- Retry dùng cùng Idempotency-Key, nên server không tạo bản trùng.
- Tiến độ, thông báo hệ thống và hủy upload giữ như bản cũ.

### 7.3. Tải xuống, xem trước, mở bằng app khác

- Tải xuống: OkHttp (có JWT) gọi `downloadUrl` rồi ghi vào URI do SAF trả về. Tải cả lô ghi vào thư mục chọn bằng `OpenDocumentTree`.
- Xem trước ảnh: Coil dùng chung OkHttpClient đó.
- Mở bằng app khác: tải về `cacheDir/open/<id>/` rồi chia sẻ qua `FileProvider` (`content://`). App khác không có JWT nên không thể dùng link backend.

### 7.4. Thùng rác

Luật thùng rác do server thực thi (`/trash/*`):
- Xóa một mục: mục đó thành gốc thùng rác, cây con bị đánh dấu xóa kéo theo.
- Khôi phục: server trả `mode` và `restoredParentNames`.
  - `IN_PLACE`: thư mục cha còn bình thường, mục về chỗ cũ.
  - `WITH_PARENTS`: cha cũng đang trong thùng rác và người dùng chọn khôi phục kèm cha.
  - `TO_ROOT`: cha đang trong thùng rác, mục được đưa ra "Tệp của tôi".
  - Hộp thoại hỏi chọn giữa `WITH_PARENTS` và `TO_ROOT` vẫn ở app, dựa trên dữ liệu Room.
- Hoàn tác (Snackbar) gọi restore API.
- Server tự dọn mục quá 30 ngày (03:00 hằng ngày). App **không còn** `purgeExpiredTrash`.

### 7.5. Di chuyển và chia sẻ

- **Di chuyển**: `POST /resources/move` cho nhiều mục, theo kiểu "tất cả hoặc không". Server chặn trường hợp chuyển một thư mục vào chính nó hoặc vào thư mục con. `MovePickerDialog` cũng ẩn các thư mục đích không hợp lệ. Quyền xem tự đi theo vị trí mới.
- **Chia sẻ**: `POST /shares` với email người nhận. Người nhận phải đã có tài khoản; nếu chưa, server trả lỗi tiếng Việt và app hiển thị nguyên văn.
  - Chia sẻ thư mục áp dụng cho cả cây con, kể cả mục tạo hoặc chuyển vào sau này.
  - Người nhận duyệt thư mục qua `/shares/folders/{id}/children` và mở tệp ở chế độ chỉ đọc.

---

## 8. Điều hướng và giao diện

Không thay đổi so với phase 11, ngoài việc thêm kéo-xuống-để-làm-mới ở danh sách tệp.

- Một graph `nav_graph.xml`. Bốn tab (`home_graph`, `files_graph`, `shared_graph`, `profile_graph`), mỗi tab là một nested graph có back stack riêng.
- Các màn dùng chung nằm ở root graph và mở bằng global action:
  - `folderDetailFragment`, `sharedFolderFragment`;
  - `fileDetailFragment`, `documentChatFragment`;
  - `aiSearchFragment`, `statisticsFragment`, `trashFragment`.
- **Không gọi thẳng `action_global_folder`**, phải dùng `AppChrome.openFolder()` (tránh crash khi điều hướng sang graph của tab khác).
- Thiết kế "Trang nhất":
  - font Source Serif 4; màu token `cf_*` có bản tối;
  - xanh `cf_accent*` cho phần tử bấm được, hồng `cf_ai*` chỉ cho nội dung AI;
  - style `Widget.CF.*` / `TextAppearance.CF.*`; không dùng màu cứng trong layout.

---

## 9. AI

| Tính năng | Android gọi | Ghi chú |
|---|---|---|
| OCR ảnh | ML Kit trên máy | Gửi kèm khi upload (`extractedText`) |
| Mô tả ảnh | (server tự làm sau upload) | App sync lại để hiện `imageDescription` |
| Tìm kiếm AI | `POST /ai/search` | Trả `keywords`, `fileCategory`, `daysAgo`, hiển thị thành chip có thể gỡ |
| Tóm tắt | `POST /ai/files/{id}/summary` | Server cache vào `CloudFile.summary` |
| Hỏi đáp | `POST /ai/files/{id}/chat` | `history` = các lượt trước (role `user`/`model`), không gồm câu đang hỏi; lịch sử chỉ nằm trong ViewModel |

- Server đọc nội dung tệp theo thứ tự:
  1. văn bản OCR;
  2. mô tả ảnh;
  3. nội dung PDF hoặc `text/*`;
  4. văn bản trích từ Word/RTF.
- Không đọc được thì trả 422; tệp quá 15MB trả 413.
- App không gửi byte tài liệu lên AI và không giữ khóa Gemini.

---

## 10. Bảo mật

| Hạng mục | Hiện trạng |
|---|---|
| Xác thực | JWT: access token ngắn hạn, refresh token xoay vòng; mật khẩu do backend băm |
| Lưu phiên | AES-256-GCM, khóa trong Android Keystore; `allowBackup=false` |
| Phân quyền | **Phía server** (chủ sở hữu / người được chia sẻ); app không tự quyết quyền |
| Bí mật | APK **không chứa khóa API nào**; Gemini key chỉ có ở server |
| Truyền tải | Cleartext HTTP **chỉ bật ở bản debug** (để dùng `10.0.2.2`). Bản release yêu cầu HTTPS |
| Phạm vi gửi JWT | Chỉ gửi tới host:port backend đã cấu hình (cả API, tải xuống và Coil) |
| Cache cục bộ | Room không mã hóa (chứa tên tệp, OCR). Đăng xuất thì xóa |
| Chia sẻ tệp ra app khác | Qua `FileProvider` (`content://`), không đưa link backend |

---

## 11. Kiểm thử

- **Unit test JVM (23 `@Test`):**
  - `SearchAndTreeTest`;
  - `TrashRulesTest`;
  - `DocumentTextExtractorTest` (dùng fixtures trong `app/src/test/resources/word`);
  - `ExampleUnitTest`.
- **Test tay trên emulator với backend thật:** danh sách luồng đã chạy và chưa chạy nằm trong `ANDROID_HANDOFF.md`.
- **Chưa có:** test ViewModel, test Repository với MockWebServer, test UI tự động.

---

## 12. Build và chạy

**Yêu cầu:**
- Android Studio có JBR 21 (Gradle 8.13 không chạy trên JDK 25).
- `local.properties` có `sdk.dir`. Tùy chọn thêm `API_BASE_URL=…`, mặc định `http://10.0.2.2:8080/api/v1/` cho emulator.
- Không còn cần `google-services.json` hay `GEMINI_API_KEY`.

```bash
./gradlew assembleDebug testDebugUnitTest   # APK: app/build/outputs/apk/debug/app-debug.apk
./gradlew installDebug
```

**Backend:** chạy theo README của repo `cloufolder-backend` (MinIO bằng Docker, MySQL local, `mvnw spring-boot:run` với JDK 21, cổng 8080). Khi chạy trên điện thoại thật, đặt `API_BASE_URL=http://<IP LAN của PC>:8080/api/v1/` và mở firewall cổng 8080.

| Sự cố | Cách xử lý |
|---|---|
| Banner "Đang offline" không tắt | Kiểm tra backend còn chạy (`curl localhost:8080/api/v1/sync` phải trả 401); với emulator thì cold boot |
| Build lỗi `25.0.x` | Trỏ `JAVA_HOME` về JBR 21 của Android Studio |
| AI báo "chưa cấu hình" (503) | Backend thiếu `GEMINI_API_KEY` |
| Máy chậm hoặc backend tự tắt | Thiếu RAM khi chạy cùng lúc IDE, emulator, Docker và backend; tắt bớt |

---

## 13. Quy ước code

1. Repository và `AiService` trả `Result<T>` (helper `apiResult {}`, rethrow `CancellationException`) hoặc `Flow`. Không dùng callback.
2. ViewModel expose Flow bằng `stateIn(viewModelScope, WhileSubscribed(5_000), …)`. Fragment collect trong `repeatOnLifecycle(STARTED)` và không gọi Repository.
3. Mọi đối tượng được tiêm qua Hilt; không tự tạo `CloudRepository()`, `ApiService` hay `OkHttpClient` mới. Tải file và ảnh phải dùng client đã có interceptor.
4. Gốc là `""`, không phải `null`. Tìm kiếm dùng `util/SearchText`.
5. Không gọi Gemini, MinIO hay URL công khai từ app. Không tự đổi API contract.
6. Layout chỉ dùng token `cf_*` và style `Widget.CF.*`. Comment và chuỗi giao diện viết tiếng Việt theo tệp xung quanh.
7. Mở thư mục bằng `AppChrome.openFolder()`.

Chi tiết kỹ thuật cho lập trình viên: [`CLAUDE.md`](../../CLAUDE.md).

---

## 14. Hạn chế và nợ kỹ thuật

| # | Vấn đề | Mức độ |
|---|---|---|
| 1 | Không còn cập nhật tức thì: polling 15 giây (dữ liệu của chính mình cập nhật ngay sau mỗi thao tác) | Thấp |
| 2 | `/sync` trả toàn bộ dữ liệu mỗi lần; với tài khoản nhiều tệp nên có sync tăng dần (`since=`) | Trung bình |
| 3 | Room không mã hóa | Trung bình |
| 4 | `isMinifyEnabled = false`; APK debug khoảng 64MB vì vẫn còn Apache POI (giờ chỉ unit test dùng, việc trích Word đã chuyển sang server) | Trung bình |
| 5 | Người được chia sẻ không có nút AI (UI cũ không có; API đã cho phép) | Thấp |
| 6 | Lịch sử chat AI không lưu | Thấp (theo thiết kế) |
| 7 | Thiếu test tự động cho ViewModel, Repository và UI; chưa có CI | Trung bình |
| 8 | `com.google.firebase:firebase-components/encoders` vẫn có trong APK, đi kèm gián tiếp từ ML Kit (không phải Firebase backend) | Thấp |

**Đề xuất tiếp theo:**
- Bật R8 và gỡ POI khỏi runtime.
- Thêm CI (`assembleDebug` + `testDebugUnitTest`).
- Viết test Repository bằng MockWebServer.
- Sync tăng dần.
- Mã hóa Room (SQLCipher).

---

## 15. Phụ lục

### 15.1. Muốn sửa X thì mở file nào?

| Muốn sửa | Mở |
|---|---|
| Base URL, timeout, header | `app/build.gradle.kts` (`API_BASE_URL`), `di/NetworkModule.kt` |
| Endpoint / DTO | `data/remote/ApiService.kt`, `ApiModels.kt` |
| Token, refresh, hết phiên | `data/remote/SessionStore.kt`, `AuthInterceptors.kt`, `MainActivity.kt` |
| Thông báo lỗi | `data/remote/ApiErrors.kt`, `ui/common/UiText.kt` |
| Đồng bộ / offline | `data/sync/CloudSync.kt` |
| Tải lên | `data/upload/UploadWorker.kt`, `CloudRepository.uploadFile` |
| Thùng rác | `CloudRepository.trash*/restore*`, `ui/trash/*` |
| Chia sẻ | `data/ShareRepository.kt`, `ui/share/*`, `ui/shared/*` |
| AI | `data/ai/AiService.kt`, `ui/chat/*`, `ui/ai/*` |
| Danh sách tệp, chọn nhiều | `ui/browser/FolderBrowserViewModel.kt` |

### 15.2. Lịch sử

- `phase0` → `phase10`: bản Firebase. Gồm MVVM/Hilt, Room offline-first, WorkManager, chia sẻ, thùng rác và AI gọi Gemini trực tiếp.
- `phase11-redesign`: giao diện "Trang nhất" và sửa lỗi sau QA.
- `phase12-rest-backend`: chuyển sang backend Spring Boot, gỡ Firebase và Gemini SDK khỏi app.
