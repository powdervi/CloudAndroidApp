package necom.eduvn.cloudfolder.data

import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.data.model.Folder

// Quy tắc nghiệp vụ của Thùng rác (hàm thuần, unit test được).
//
// Mô hình: một mục chỉ HIỆN khi chính nó và mọi thư mục tổ tiên đều chưa bị xóa.
// - Xóa (trash) một mục: mục đó là "gốc thùng rác" (isDeleted = true, deletedAt > 0, hiện thành một dòng
//   trong Thùng rác); cả cây con bị xóa kéo theo (isDeleted = true). Con cháu đã bị xóa riêng từ trước
//   giữ nguyên deletedAt của chúng nên vẫn là một dòng riêng.
// - Bất biến: không có mục "còn sống" nằm dưới một thư mục đã xóa (nếu có thì nó vô hình ở mọi nơi).
//   Khôi phục vì vậy phải: hoặc khôi phục luôn các thư mục tổ tiên đang ở thùng rác, hoặc đưa mục ra
//   "Tệp của tôi"; không bao giờ chỉ bật isDeleted = false cho một mục có cha đang bị xóa.

// Mục đã được khôi phục về đâu (để báo cho người dùng).
enum class RestoreMode {
    IN_PLACE,       // về đúng thư mục cũ
    WITH_PARENTS,   // khôi phục kèm các thư mục chứa nó đang ở thùng rác
    TO_ROOT         // thư mục cũ không dùng được -> đưa ra "Tệp của tôi"
}

data class RestoreResult(val mode: RestoreMode, val restoredParentNames: List<String> = emptyList())

// Toàn bộ thư mục/tệp của người dùng (kể cả đã xóa), đọc từ Firestore để thao tác trên dữ liệu thật.
data class TrashTree(val folders: List<Folder>, val files: List<CloudFile>) {
    val foldersById: Map<String, Folder> = folders.associateBy { it.id }
    val foldersByParent: Map<String, List<Folder>> = folders.groupBy { it.parentFolderId }
    val filesByFolder: Map<String, List<CloudFile>> = files.groupBy { it.folderId }
}

// Tình trạng "nơi ở cũ" của một mục trong Thùng rác.
data class RestoreLocation(
    // Các thư mục từ gốc tới thư mục cha trực tiếp (để hiện "Tệp của tôi › A › B").
    val path: List<Folder>,
    // Các gốc thùng rác trên đường đi (ngoài cùng trước): khôi phục "cả thư mục" là khôi phục những mục này.
    val trashedAncestors: List<Folder>,
    // Có thư mục tổ tiên không còn tồn tại (dữ liệu cũ bị lỗi): chỉ có thể đưa về "Tệp của tôi".
    val brokenPath: Boolean
) {
    // Khôi phục tại chỗ được không (mọi tổ tiên đều còn và chưa bị xóa).
    val inPlace: Boolean get() = !brokenPath && path.none { it.isDeleted }
}

internal fun locate(parentId: String, tree: TrashTree): RestoreLocation {
    val path = ArrayList<Folder>()
    var broken = false
    var id = parentId
    val seen = HashSet<String>()
    while (id.isNotEmpty()) {
        val folder = tree.foldersById[id]
        if (folder == null || !seen.add(id)) {
            broken = true
            break
        }
        path += folder
        id = folder.parentFolderId
    }
    path.reverse()
    val trashedRoots = path.filter { it.isDeleted && it.deletedAt > 0 }
    // Thư mục bị xóa ngoài cùng phải là một gốc thùng rác; nếu nó chỉ "bị kéo theo" mà trên nó không còn
    // gốc nào (dữ liệu lỗi) thì không khôi phục được cả đường đi.
    val firstDeleted = path.firstOrNull { it.isDeleted }
    val danglingDeleted = firstDeleted != null && firstDeleted.deletedAt == 0L
    return RestoreLocation(path, trashedRoots, broken || danglingDeleted)
}

// Những gì được bật lại khi khôi phục một gốc thùng rác: chính nó + các mục bị xóa KÉO THEO (deletedAt == 0)
// trong cây con. Dừng ở các mục con đã bị xóa riêng (deletedAt > 0): chúng và cây con của chúng ở lại thùng rác.
internal data class RestoreSet(val folderIds: Set<String>, val fileIds: Set<String>)

internal fun restoreSetForFolder(rootId: String, tree: TrashTree): RestoreSet {
    val folderIds = LinkedHashSet<String>()
    val fileIds = LinkedHashSet<String>()
    val queue = ArrayDeque(listOf(rootId))
    while (queue.isNotEmpty()) {
        val id = queue.removeFirst()
        if (!folderIds.add(id)) continue
        tree.filesByFolder[id].orEmpty().filter { it.deletedAt == 0L }.forEach { fileIds += it.id }
        tree.foldersByParent[id].orEmpty().filter { it.deletedAt == 0L }.forEach { queue += it.id }
    }
    return RestoreSet(folderIds, fileIds)
}

// Mục còn sống nhưng thư mục cha đã bị xóa hoặc không còn tồn tại (vô hình ở mọi nơi) — do lỗi cũ.
// Chỉ trả về mục ngoài cùng của mỗi nhánh mồ côi: chuyển nó ra "Tệp của tôi" là cả nhánh hiện lại.
internal fun orphanRoots(tree: TrashTree): RestoreSet {
    fun badParent(parentId: String): Boolean =
        parentId.isNotEmpty() && (tree.foldersById[parentId]?.isDeleted ?: true)
    return RestoreSet(
        tree.folders.filter { !it.isDeleted && badParent(it.parentFolderId) }.map { it.id }.toSet(),
        tree.files.filter { !it.isDeleted && badParent(it.folderId) }.map { it.id }.toSet()
    )
}

// Cây con của một thư mục (không gồm chính nó), duyệt trên dữ liệu đã tải.
internal fun descendantFolderIds(rootId: String, tree: TrashTree): List<String> {
    val result = ArrayList<String>()
    val queue = ArrayDeque(tree.foldersByParent[rootId].orEmpty().map { it.id })
    val seen = HashSet<String>()
    while (queue.isNotEmpty()) {
        val id = queue.removeFirst()
        if (!seen.add(id)) continue
        result += id
        tree.foldersByParent[id].orEmpty().forEach { queue += it.id }
    }
    return result
}
