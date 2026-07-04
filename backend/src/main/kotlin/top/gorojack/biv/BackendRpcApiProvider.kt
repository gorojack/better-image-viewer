@file:Suppress("UnstableApiUsage")

package top.gorojack.biv

import com.intellij.platform.rpc.backend.RemoteApiProvider
import fleet.rpc.remoteApiDescriptor

internal class BackendRpcApiProvider : RemoteApiProvider {
    override fun RemoteApiProvider.Sink.remoteApis() {
        remoteApi(remoteApiDescriptor<ImageViewerRpcApi>()) {
            BackendImageViewerRpcApi()
        }
    }
}
