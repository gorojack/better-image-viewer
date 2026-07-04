@file:Suppress("UnstableApiUsage")

package top.gorojack.biv

import com.intellij.platform.project.ProjectId
import com.intellij.platform.rpc.RemoteApiProviderService
import fleet.rpc.RemoteApi
import fleet.rpc.Rpc
import fleet.rpc.remoteApiDescriptor
import kotlinx.serialization.Serializable

@Rpc
interface ImageViewerRpcApi : RemoteApi<Unit> {
    companion object {
        suspend fun getInstance(): ImageViewerRpcApi {
            return RemoteApiProviderService.resolve(remoteApiDescriptor<ImageViewerRpcApi>())
        }
    }

    suspend fun loadImage(projectId: ProjectId, fileUrl: String): RemoteImageDataDto?
}

@Serializable
data class RemoteImageDataDto(
    val bytes: ByteArray,
    val fileSize: Long,
    val extension: String?
)
