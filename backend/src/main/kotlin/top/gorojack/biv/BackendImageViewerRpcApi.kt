@file:Suppress("UnstableApiUsage")

package top.gorojack.biv

import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.platform.project.ProjectId
import com.intellij.platform.project.findProjectOrNull

class BackendImageViewerRpcApi : ImageViewerRpcApi {
    override suspend fun loadImage(projectId: ProjectId, fileUrl: String): RemoteImageDataDto? {
        projectId.findProjectOrNull() ?: return null
        val file = VirtualFileManager.getInstance().findFileByUrl(fileUrl) ?: return null
        if (!file.isValid || file.isDirectory) return null

        return RemoteImageDataDto(
            bytes = file.contentsToByteArray(),
            fileSize = file.length,
            extension = file.extension
        )
    }
}
