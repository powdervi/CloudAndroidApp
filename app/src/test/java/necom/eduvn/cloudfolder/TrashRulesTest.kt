package necom.eduvn.cloudfolder

import necom.eduvn.cloudfolder.data.TrashTree
import necom.eduvn.cloudfolder.data.descendantFolderIds
import necom.eduvn.cloudfolder.data.locate
import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.data.model.Folder
import necom.eduvn.cloudfolder.data.orphanRoots
import necom.eduvn.cloudfolder.data.restoreSetForFolder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Quy tắc Thùng rác. Kịch bản chính (lỗi người dùng báo): A chứa B, B chứa tệp X.
// Xóa X trước (X là gốc thùng rác), rồi xóa A (A là gốc, B bị kéo theo, X giữ deletedAt của nó).
class TrashRulesTest {

    private fun folder(id: String, parent: String = "", deletedAt: Long? = null) =
        Folder(id = id, name = id, parentFolderId = parent, isDeleted = deletedAt != null, deletedAt = deletedAt ?: 0L)

    private fun file(id: String, folderId: String, deletedAt: Long? = null) =
        CloudFile(id = id, name = id, folderId = folderId, isDeleted = deletedAt != null, deletedAt = deletedAt ?: 0L)

    // Trạng thái sau "xóa X rồi xóa A": B bị kéo theo (deletedAt = 0).
    private val scenario = TrashTree(
        folders = listOf(folder("A", deletedAt = 200), folder("B", parent = "A", deletedAt = 0)),
        files = listOf(file("X", folderId = "B", deletedAt = 100), file("Y", folderId = "B", deletedAt = 0))
    )

    @Test
    fun restoringFileWhoseFolderIsTrashed_cannotBeInPlace() {
        val location = locate("B", scenario)
        assertFalse("X không được bật lại tại chỗ khi B/A đang ở thùng rác", location.inPlace)
        assertEquals(listOf("A"), location.trashedAncestors.map { it.id })
        assertEquals(listOf("A", "B"), location.path.map { it.id })
        assertFalse(location.brokenPath)
    }

    @Test
    fun restoringFolderA_keepsSeparatelyTrashedFileInTrash() {
        val set = restoreSetForFolder("A", scenario)
        assertEquals(setOf("A", "B"), set.folderIds)
        // Y bị xóa kéo theo -> về cùng A; X được xóa riêng trước đó -> vẫn ở thùng rác (dòng riêng).
        assertEquals(setOf("Y"), set.fileIds)
    }

    @Test
    fun restoringWithParents_bringsBackWholePath() {
        // "Khôi phục cả A" cho X = khôi phục các gốc thùng rác trên đường đi (A) + chính X.
        val location = locate("B", scenario)
        val folders = location.trashedAncestors.flatMap { restoreSetForFolder(it.id, scenario).folderIds }.toSet()
        assertEquals(setOf("A", "B"), folders)
    }

    @Test
    fun separatelyTrashedSubfolder_isNotRevivedWithItsContents() {
        // Xóa riêng B (gốc) rồi xóa A: khôi phục A không được bật lại tệp bên trong B (sẽ thành tệp vô hình).
        val tree = TrashTree(
            folders = listOf(folder("A", deletedAt = 200), folder("B", parent = "A", deletedAt = 100)),
            files = listOf(file("X", folderId = "B", deletedAt = 0))
        )
        val set = restoreSetForFolder("A", tree)
        assertEquals(setOf("A"), set.folderIds)
        assertTrue(set.fileIds.isEmpty())
    }

    @Test
    fun activeParent_restoresInPlace() {
        val tree = TrashTree(listOf(folder("A"), folder("B", parent = "A")), listOf(file("X", "B", deletedAt = 100)))
        assertTrue(locate("B", tree).inPlace)
        assertTrue(locate("", tree).inPlace)
    }

    @Test
    fun missingParent_isBrokenPath() {
        val tree = TrashTree(listOf(folder("B", parent = "gone")), emptyList())
        val location = locate("B", tree)
        assertTrue(location.brokenPath)
        assertFalse(location.inPlace)
    }

    @Test
    fun orphans_areActiveItemsUnderDeletedOrMissingFolders() {
        // Dữ liệu hỏng do lỗi cũ: X đã "khôi phục" nhưng vẫn nằm trong B đã xóa; Z nằm trong thư mục không còn.
        val tree = TrashTree(
            folders = listOf(folder("A", deletedAt = 200), folder("B", parent = "A", deletedAt = 0), folder("C", parent = "B")),
            files = listOf(file("X", "B"), file("Z", "gone"), file("W", "C"), file("ok", ""))
        )
        val orphans = orphanRoots(tree)
        assertEquals(setOf("C"), orphans.folderIds) // W đi theo C, không cần chuyển riêng
        assertEquals(setOf("X", "Z"), orphans.fileIds)
    }

    @Test
    fun descendants_coverWholeSubtree() {
        val tree = TrashTree(
            listOf(folder("A"), folder("B", "A"), folder("C", "B"), folder("D", "A"), folder("E")),
            emptyList()
        )
        assertEquals(setOf("B", "C", "D"), descendantFolderIds("A", tree).toSet())
    }
}
