package necom.eduvn.cloudfolder

import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.data.model.Folder
import necom.eduvn.cloudfolder.ui.browser.FileFolderItem
import necom.eduvn.cloudfolder.ui.browser.SortType
import necom.eduvn.cloudfolder.ui.browser.buildItems
import necom.eduvn.cloudfolder.ui.browser.descendantIds
import necom.eduvn.cloudfolder.util.SearchText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// Unit test (JVM, không cần thiết bị) cho các hàm thuần: tìm kiếm không dấu và duyệt cây thư mục.
class SearchAndTreeTest {

    @Test
    fun normalize_removesVietnameseDiacriticsAndCase() {
        assertEquals("mat troi", SearchText.normalize("Mặt Trời"))
        assertEquals("hoa don dien", SearchText.normalize("Hóa đơn ĐIỆN"))
        assertEquals("ngoi nha", SearchText.normalize("ngôi nhà"))
    }

    @Test
    fun buildItems_matchesWithoutDiacriticsInNameOcrAndImageDescription() {
        val files = listOf(
            CloudFile(id = "1", name = "Hóa đơn tháng 9.pdf"),
            CloudFile(id = "2", name = "IMG_001.jpg", imageDescription = "Ngôi nhà đỏ dưới mặt trời"),
            CloudFile(id = "3", name = "scan.png", extractedText = "Tổng tiền: 500.000đ"),
            CloudFile(id = "4", name = "khac.txt")
        )
        fun search(query: String) = buildItems(emptyList(), files, query, SortType.NAME_ASC)
            .map { (it as FileFolderItem.FileItem).file.id }

        assertEquals(listOf("1"), search("hoa don"))
        assertEquals(listOf("2"), search("mat troi"))
        assertEquals(listOf("3"), search("tong tien"))
        assertEquals(listOf("2"), search("Mặt Trời"))
    }

    @Test
    fun buildItems_putsFoldersBeforeFilesAndSortsByName() {
        val folders = listOf(Folder(id = "b", name = "Beta"), Folder(id = "a", name = "alpha"))
        val files = listOf(CloudFile(id = "z", name = "zeta.txt"), CloudFile(id = "y", name = "Ann.txt"))

        val keys = buildItems(folders, files, "", SortType.NAME_ASC).map { it.key }

        assertEquals(listOf("folder:a", "folder:b", "file:y", "file:z"), keys)
    }

    @Test
    fun descendantIds_returnsWholeSubtreeButNotRootOrSiblings() {
        val folders = listOf(
            Folder(id = "root", parentFolderId = ""),
            Folder(id = "child", parentFolderId = "root"),
            Folder(id = "grandchild", parentFolderId = "child"),
            Folder(id = "sibling", parentFolderId = "")
        )

        val result = descendantIds(folders, "root")

        assertEquals(setOf("child", "grandchild"), result)
        assertTrue("Không chứa chính nó", "root" !in result)
    }
}
