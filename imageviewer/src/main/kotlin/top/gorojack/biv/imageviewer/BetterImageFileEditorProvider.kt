package top.gorojack.biv.imageviewer

import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorPolicy
import com.intellij.openapi.fileEditor.FileEditorProvider
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile

class BetterImageFileEditorProvider : FileEditorProvider, DumbAware {
    override fun accept(project: Project, file: VirtualFile): Boolean {
        val extension = file.extension?.lowercase() ?: return false
        return extension in SUPPORTED_EXTENSIONS
    }

    override fun createEditor(project: Project, file: VirtualFile): FileEditor {
        return BetterImageFileEditor(project, file)
    }

    override fun getEditorTypeId(): String = "better-image-viewer"

    override fun getPolicy(): FileEditorPolicy = FileEditorPolicy.PLACE_BEFORE_DEFAULT_EDITOR

    override fun disposeEditor(editor: FileEditor) {
        Disposer.dispose(editor)
    }

    companion object {
        val SUPPORTED_EXTENSIONS = setOf(
            "png",
            "jpg",
            "jpeg",
            "gif",
            "bmp",
            "wbmp",
            "tif",
            "tiff"
        )
    }
}
