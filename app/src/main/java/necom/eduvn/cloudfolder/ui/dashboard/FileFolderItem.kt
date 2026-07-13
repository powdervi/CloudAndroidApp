package necom.eduvn.cloudfolder.ui.dashboard

import necom.eduvn.cloudfolder.data.model.CloudFile
import necom.eduvn.cloudfolder.data.model.Folder

sealed class FileFolderItem {
    data class FolderItem(val folder: Folder) : FileFolderItem()
    data class FileItem(val file: CloudFile) : FileFolderItem()
}

