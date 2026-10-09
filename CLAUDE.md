# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project overview

CloudFolder is a native Android app (Kotlin) that lets a signed-in user upload files/photos to Firebase Storage and organize them into nested folders backed by Firestore. Package/namespace: `necom.eduvn.cloudfolder`. Single `:app` module.

## Commands

Run from the repo root using the Gradle wrapper (`gradlew.bat` on Windows / `./gradlew` in bash):

- Build debug APK: `./gradlew assembleDebug`
- Install on connected device/emulator: `./gradlew installDebug`
- Run unit tests (`app/src/test`): `./gradlew testDebugUnitTest`
- Run a single unit test class: `./gradlew testDebugUnitTest --tests "necom.eduvn.cloudfolder.SomeTest"`
- Run instrumented tests (`app/src/androidTest`, needs a device/emulator): `./gradlew connectedDebugAndroidTest`
- Lint: `./gradlew lint`
- Clean: `./gradlew clean`

There are no linting/formatting configs beyond Android Lint (no ktlint/detekt configured).

## Setup requirements

- The app depends on Firebase (Auth, Firestore, Storage) via `google-services` plugin. `app/google-services.json` must be present (it already is, tied to the Firebase project) for the app to build/run against the correct backend.
- `minSdk 26`, `targetSdk`/`compileSdk 36`, Kotlin `2.0.21`, JVM target 11.

## Architecture

**No ViewModel/MVVM layer.** Fragments talk directly to a single repository class and manage their own UI state as fields. When modifying data flow, follow this existing pattern rather than introducing new architecture (e.g. a ViewModel) unless asked.

- **`data/FirebaseRepository.kt`** — the entire data layer. Wraps `FirebaseAuth`, `FirebaseFirestore`, and `FirebaseStorage` behind coroutines: one-shot operations are `suspend fun ...(): Result<T>` (business errors such as "not logged in" / "no permission" are `RepositoryException` with a Vietnamese user-facing message), and real-time Firestore listeners are `Flow`s built with `callbackFlow` (`observeFolders`, `observeFiles`, `observeTrashedFolders`, `observeTrashedFiles`) that remove their listener when collection stops. `data/ai/GeminiService` follows the same `suspend fun ...(): Result<T>` style and switches to `Dispatchers.IO` itself. All Firestore/Storage access for the app goes through this one class. Firestore documents map directly to/from the `data/model` data classes via `toObject`/`toObjects`, so field names in `Folder`/`CloudFile` must match Firestore document fields exactly.
- **Dependency injection (Hilt)**: `CloudFolderApp` is the `@HiltAndroidApp`; `di/FirebaseModule` is the only place that calls `FirebaseAuth/Firestore/Storage.getInstance()`. `FirebaseRepository` and `data/ai/GeminiService` are `@Singleton @Inject constructor` classes. `MainActivity` and every fragment that needs them are `@AndroidEntryPoint` and receive them via `@Inject lateinit var` — never instantiate `FirebaseRepository()`/`GeminiService()` directly, and don't touch injected fields from property initializers (injection happens in `onAttach`).
- **`data/model/`** — `Folder` and `CloudFile` are flat data classes with `id`, `ownerId`, `createdAt`, and a parent reference (`parentFolderId` for folders, `folderId` for files). The root of a user's tree is represented by an **empty string `""`**, not null — `observeFolders("")`/`observeFiles("")` query root-level items. Ownership checks (`ownerId == currentUserId()`) are done client-side in the repository before mutating/deleting.
- **Navigation** is a single Jetpack Navigation graph: `app/src/main/res/navigation/nav_graph.xml`. Flow: `LauncherFragment` (checks `repo.currentUserId()`, delegates to auth or dashboard) → `AuthFragment` (ViewPager2 tabs hosting `LoginFragment`/`RegisterFragment` via `AuthPagerAdapter`) → `DashboardFragment` (root-level folder/file browser) → `FolderDetailFragment` (recursive: navigates to itself via `action_folderDetail_to_folderDetail` for nested folders, receiving `folderId`/`folderName` as nav arguments).
- **`ui/dashboard/DashboardFragment`** and **`ui/folder/FolderDetailFragment`** are near-duplicates of each other (root view vs. a specific folder) — both independently implement search, sort, create/upload/move dialogs, and download-to-`Uri`/`DownloadManager` logic against a shared `FileFolderAdapter` + `FileFolderItem` (sealed type wrapping either a `Folder` or `CloudFile` for the combined RecyclerView list). When fixing a bug or changing behavior in one, check whether the same logic is duplicated in the other.
- **Move/organize feature**: `showMovePickerDialog` (in both dashboard and folder-detail fragments) lets a user relocate a file or folder by fetching *all* folders (`repo.getAllFolders`) and picking a target; it can also create a new folder inline mid-move. `performMove` dispatches to `repo.moveFile`/`repo.moveFolder` based on the runtime type of the item (`CloudFile` vs `Folder`).
- **File upload/download** goes through Android's Storage Access Framework (`ActivityResultContracts.OpenDocument`/`CreateDocument`) on API 29+, falling back to `DownloadManager` + a registered `BroadcastReceiver` for downloads on older APIs. Camera capture uses `FileProvider` (authority `<applicationId>.provider`).
- **`util/`** holds small stateless helpers (`FormatUtils`, `AnimationUtils`) used across fragments.
- UI is fully View/XML-based with `viewBinding` enabled (no Compose, no data binding expressions despite the generated `data_binding_base_class` — check `buildFeatures` before assuming otherwise).

## Conventions to preserve

- Repository/GeminiService methods are `suspend fun` returning `Result<T>` (use the private `result {}` helper, which rethrows `CancellationException`) or `Flow` for real-time data — never add callback-style methods back. In fragments, call them from `viewLifecycleOwner.lifecycleScope` (not the fragment's own `lifecycleScope`, so work is cancelled with the view and never touches a null binding), and collect Flows inside `viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED)`.
- User-facing strings are a mix of hardcoded Vietnamese literals and `R.string` resources; comments in the existing code are also written in Vietnamese. Match the surrounding file's convention rather than forcing English.
- Root-level folder/file scope is denoted by `""`, never `null` — preserve this when adding new queries or navigation arguments.