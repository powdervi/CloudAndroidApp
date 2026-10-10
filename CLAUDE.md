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

**MVVM.** Each screen has a `@HiltViewModel` (`FolderBrowserViewModel`, `AuthViewModel`, `TrashViewModel`, `StatisticsViewModel`, `AiSearchViewModel`) that talks to the repository and exposes a `StateFlow` UI state plus one-shot events (toasts, dialogs to open) through a `Channel` collected as a `Flow`. Fragments are thin: they render state, show dialogs, handle Activity Result launchers and forward user actions to the ViewModel. ViewModels never hold a `Context`; user-facing messages are `ui/common/UiText` (string resource or plain text) resolved in the fragment. Only `LauncherFragment` uses the repository directly (a single synchronous `currentUserId()` check).

- **`data/FirebaseRepository.kt`** — the entire data layer. Wraps `FirebaseAuth`, `FirebaseFirestore`, and `FirebaseStorage` behind coroutines: one-shot operations are `suspend fun ...(): Result<T>` (business errors such as "not logged in" / "no permission" are `RepositoryException` with a Vietnamese user-facing message), and real-time Firestore listeners are `Flow`s built with `callbackFlow` (`observeFolders`, `observeFiles`, `observeTrashedFolders`, `observeTrashedFiles`) that remove their listener when collection stops. `data/ai/GeminiService` follows the same `suspend fun ...(): Result<T>` style and switches to `Dispatchers.IO` itself. All Firestore/Storage access for the app goes through this one class (plus `CloudSync` for the read-side listeners). Firestore documents map directly to/from the `data/model` data classes via `toObject`/`toObjects`, so field names in `Folder`/`CloudFile` must match Firestore document fields exactly.
- **Offline-first cache (Room)**: `data/local/` holds `FolderEntity`, `FileEntity`, `SyncInfoEntity`, `CloudFolderDao` and `CloudFolderDatabase` (provided by `di/DatabaseModule`, destructive migration since it is only a cache). `data/sync/CloudSync` runs one Firestore snapshot listener for ALL of the signed-in user's folders and one for all files (keyed on auth state via `flatMapLatest`, shared with `shareIn(WhileSubscribed(5_000))`) and replaces the Room rows on each snapshot; it never overwrites Room with an empty from-cache snapshot and skips writes after the user changed. The repository's `observeFolders`/`observeFiles`/`observeTrashed*`/`getAllFolders`/`getAllFiles` read Room (the listener stays alive while they are collected via `CloudSync.whileSyncing`); writes still go straight to Firestore and flow back into Room through the listener. `observeSyncStatus()` exposes offline/last-synced info, shown as a banner in `FolderBrowserFragment`. `logout()` clears Room. Trash operations that walk the folder tree (`collectDescendantFolders`, `getFilesInFolders`) still query Firestore so they act on server truth.
- **Dependency injection (Hilt)**: `CloudFolderApp` is the `@HiltAndroidApp`; `di/FirebaseModule` is the only place that calls `FirebaseAuth/Firestore/Storage.getInstance()`. `FirebaseRepository` and `data/ai/GeminiService` are `@Singleton @Inject constructor` classes. `MainActivity` and every fragment that needs them are `@AndroidEntryPoint` and receive them via `@Inject lateinit var` — never instantiate `FirebaseRepository()`/`GeminiService()` directly, and don't touch injected fields from property initializers (injection happens in `onAttach`).
- **`data/model/`** — `Folder` and `CloudFile` are flat data classes with `id`, `ownerId`, `createdAt`, and a parent reference (`parentFolderId` for folders, `folderId` for files). The root of a user's tree is represented by an **empty string `""`**, not null — `observeFolders("")`/`observeFiles("")` query root-level items. Ownership checks (`ownerId == currentUserId()`) are done client-side in the repository before mutating/deleting.
- **Navigation** is a single Jetpack Navigation graph: `app/src/main/res/navigation/nav_graph.xml`. Flow: `LauncherFragment` (checks `repo.currentUserId()`, delegates to auth or dashboard) → `AuthFragment` (ViewPager2 tabs hosting `LoginFragment`/`RegisterFragment` via `AuthPagerAdapter`) → `dashboardFragment` destination (root folder) → `folderDetailFragment` destination (recursive via `action_folderDetail_to_folderDetail`, receiving `folderId`/`folderName` as nav arguments). Both destinations are the same `FolderBrowserFragment` class.
- **`ui/browser/`** — `FolderBrowserFragment` + `FolderBrowserViewModel` serve BOTH the root folder (nav destination `dashboardFragment`, no args) and any subfolder (destination `folderDetailFragment`, args `folderId`/`folderName`); the ViewModel reads `folderId` from `SavedStateHandle` (`""` = root) and the fragment shows the "My Folders" title + More menu at root, a Back button + folder name otherwise. Search, sort (incl. by size), create/rename/trash, upload, camera capture, download and AI summarize live here once. The combined RecyclerView list uses `FileFolderAdapter` + `FileFolderItem` (sealed type wrapping a `Folder` or `CloudFile`), also reused by the trash and AI search screens. Pure helpers `buildItems` (filter + sort) and `descendantIds` are top-level `internal` functions so they can be unit-tested.
- **Move/organize feature**: `FolderBrowserViewModel.requestMove` lets a user relocate a file or folder by fetching *all* folders (`repo.getAllFolders`) and picking a target; it can also create a new folder inline mid-move. Targets exclude the folder being moved AND all of its descendants (moving a folder into its own subtree would create a cycle and make the subtree disappear). Creating a folder from the move picker moves the item into the new folder. `move` dispatches to `repo.moveFile`/`repo.moveFolder` based on the `FileFolderItem` subtype.
- **File upload/download** goes through Android's Storage Access Framework (`ActivityResultContracts.OpenDocument`/`CreateDocument`) on API 29+, falling back to `DownloadManager` + a registered `BroadcastReceiver` for downloads on older APIs. Camera capture uses `FileProvider` (authority `<applicationId>.provider`).
- **`util/`** holds small stateless helpers (`FormatUtils`, `AnimationUtils`) used across fragments.
- UI is fully View/XML-based with `viewBinding` enabled (no Compose, no data binding expressions despite the generated `data_binding_base_class` — check `buildFeatures` before assuming otherwise).

## Conventions to preserve

- Repository/GeminiService methods are `suspend fun` returning `Result<T>` (use the private `result {}` helper, which rethrows `CancellationException`) or `Flow` for real-time data — never add callback-style methods back. Call them from a ViewModel (`viewModelScope`; expose Firestore Flows with `stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ...)` so listeners stop when the screen is not visible). Fragments collect ViewModel state/events inside `viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED)` and must not call the repository themselves.
- User-facing strings are a mix of hardcoded Vietnamese literals and `R.string` resources; comments in the existing code are also written in Vietnamese. Match the surrounding file's convention rather than forcing English.
- Root-level folder/file scope is denoted by `""`, never `null` — preserve this when adding new queries or navigation arguments.