@file:Suppress("UnstableApiUsage")

package top.gorojack.biv.imageviewer

import com.intellij.ide.structureView.StructureViewBuilder
import com.intellij.codeHighlighting.BackgroundEditorHighlighter
import com.intellij.ide.CopyPasteDelegator
import com.intellij.ide.DataManager
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorLocation
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.Balloon
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.project.projectId
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.EditorColors
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys
import com.intellij.openapi.actionSystem.PlatformDataKeys
import com.intellij.openapi.actionSystem.ToggleAction
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.ui.JBColor
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBPanel
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import fleet.rpc.client.durable
import java.awt.BorderLayout
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Cursor
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Point
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.datatransfer.StringSelection
import java.awt.event.ActionEvent
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import java.beans.PropertyChangeListener
import java.io.ByteArrayInputStream
import java.nio.file.Path
import java.text.DecimalFormat
import javax.imageio.ImageIO
import javax.imageio.stream.ImageInputStream
import javax.swing.AbstractAction
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.KeyStroke
import javax.swing.JPopupMenu
import javax.swing.SwingUtilities
import javax.swing.Timer
import javax.swing.UIManager
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.cancel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import top.gorojack.biv.ImageViewerRpcApi
import top.gorojack.biv.RemoteImageDataDto
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager

class BetterImageFileEditor(
    private val project: Project,
    private val file: VirtualFile
) : UserDataHolderBase(), FileEditor {
    private lateinit var imageData: ImageData
    private lateinit var canvas: ImageCanvas
    private val editorScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val statusLabel = JBLabel(" ")
    private val resolutionLabel = JBLabel()
    private val formatLabel = JBLabel()
    private val bitDepthLabel = JBLabel()
    private val sizeLabel = JBLabel()
    private val component = JBPanel<JBPanel<*>>(BorderLayout()).apply {
        border = JBUI.Borders.customLine(JBColor.border(), 1, 0, 0, 0)
    }

    init {
        component.add(createLoadingPanel(), BorderLayout.CENTER)
        loadImage()
    }

    override fun getComponent(): JComponent = component

    override fun getPreferredFocusedComponent(): JComponent = if (::canvas.isInitialized) canvas else component

    override fun getName(): String = "Better Image Viewer"

    override fun setState(state: FileEditorState) = Unit

    override fun isModified(): Boolean = false

    override fun isValid(): Boolean = file.isValid

    override fun addPropertyChangeListener(listener: PropertyChangeListener) = Unit

    override fun removePropertyChangeListener(listener: PropertyChangeListener) = Unit

    override fun getCurrentLocation(): FileEditorLocation? = null

    override fun getBackgroundHighlighter(): BackgroundEditorHighlighter? = null

    override fun getStructureViewBuilder(): StructureViewBuilder? = null

    override fun getFile(): VirtualFile = file

    override fun dispose() {
        editorScope.cancel()
    }

    private fun loadImage() {
        editorScope.launch {
            val loadedImage = runCatching {
                val remoteImage = durable {
                    ImageViewerRpcApi.getInstance().loadImage(project.projectId(), file.url)
                }
                requireNotNull(remoteImage) { "The image file was not found in the backend project." }
                ImageData.load(remoteImage)
            }

            SwingUtilities.invokeLater {
                component.removeAll()
                val loadedImageData = loadedImage.getOrNull()
                if (loadedImageData == null) {
                    component.add(createErrorPanel(loadedImage.exceptionOrNull()), BorderLayout.CENTER)
                } else {
                    showImage(loadedImageData)
                }
                component.revalidate()
                component.repaint()
            }
        }
    }

    private fun showImage(loadedImageData: ImageData) {
        imageData = loadedImageData
        canvas = ImageCanvas(project, file, imageData.image, imageData.hasAlpha)
        resolutionLabel.text = "${imageData.image.width} x ${imageData.image.height}"
        formatLabel.text = imageData.format
        bitDepthLabel.text = "${imageData.image.colorModel.pixelSize}-bit"
        sizeLabel.text = formatFileSize(imageData.fileSize)
        canvas.onPixelHover = { pixel -> updatePixelStatus(pixel) }
        canvas.onViewportChanged = { updateZoomButtons() }
        canvas.contextMenuFactory = { createCanvasContextMenu() }

        component.add(createToolbar(), BorderLayout.NORTH)
        component.add(canvas, BorderLayout.CENTER)
        component.add(createStatusBar(), BorderLayout.SOUTH)
    }

    private fun createLoadingPanel(): JComponent {
        return JBPanel<JBPanel<*>>(BorderLayout()).apply {
            background = UIUtil.getPanelBackground()
            border = JBUI.Borders.empty(24)
            add(JBLabel("Loading image..."), BorderLayout.NORTH)
        }
    }

    private fun createErrorPanel(error: Throwable?): JComponent {
        return JBPanel<JBPanel<*>>(BorderLayout()).apply {
            background = UIUtil.getPanelBackground()
            border = JBUI.Borders.empty(24)
            add(
                JBLabel(
                    "<html><b>Unable to load image.</b><br>${error?.message ?: "The file content is not supported by ImageIO."}</html>"
                ),
                BorderLayout.NORTH
            )
        }
    }

    private fun createToolbar(): JComponent {
        val toolbar = JBPanel<JBPanel<*>>(BorderLayout()).apply {
            border = JBUI.Borders.empty(2, 2)
            background = UIUtil.getPanelBackground()
        }
        val controls = createActionToolbar()

        val info = JBPanel<JBPanel<*>>(FlowLayout(FlowLayout.RIGHT, 12, 0)).apply {
            isOpaque = false
            add(infoItem("Resolution", resolutionLabel))
            add(infoItem("Format", formatLabel))
            add(infoItem("Color", bitDepthLabel))
            add(infoItem("Size", sizeLabel))
        }
        val infoWrapper = JBPanel<JBPanel<*>>(GridBagLayout()).apply {
            isOpaque = false
            add(info, GridBagConstraints().apply {
                anchor = GridBagConstraints.CENTER
            })
        }

        toolbar.add(controls, BorderLayout.WEST)
        toolbar.add(infoWrapper, BorderLayout.EAST)
        return toolbar
    }

    private fun createActionToolbar(): JComponent {
        val group = DefaultActionGroup().apply {
            add(object : ImageViewerToggleAction("Normal mode", icon("normal.svg")) {
                override fun isSelected(e: AnActionEvent): Boolean = !canvas.dragMode

                override fun setSelected(e: AnActionEvent, state: Boolean) {
                    if (state) canvas.dragMode = false
                }
            })
            add(object : ImageViewerToggleAction("Drag mode", icon("drag.svg")) {
                override fun update(e: AnActionEvent) {
                    super.update(e)
                    e.presentation.isEnabled = !canvas.colorPickerMode
                }

                override fun isSelected(e: AnActionEvent): Boolean = canvas.dragMode

                override fun setSelected(e: AnActionEvent, state: Boolean) {
                    if (state && !canvas.colorPickerMode) canvas.dragMode = true
                }
            })
            addSeparator()
            add(object : ImageViewerToggleAction("Chessboard", icon("chessboard.svg")) {
                override fun isSelected(e: AnActionEvent): Boolean = canvas.showChessboard

                override fun setSelected(e: AnActionEvent, state: Boolean) {
                    canvas.showChessboard = state
                }
            })
            add(object : ImageViewerToggleAction("Pixel grid", icon("grid.svg")) {
                override fun isSelected(e: AnActionEvent): Boolean = canvas.showPixelGrid

                override fun setSelected(e: AnActionEvent, state: Boolean) {
                    canvas.showPixelGrid = state
                }
            })
            add(createChannelActionGroup())
            add(object : ImageViewerToggleAction("Color picker", icon("colorPicker.svg")) {
                override fun isSelected(e: AnActionEvent): Boolean = canvas.colorPickerMode

                override fun setSelected(e: AnActionEvent, state: Boolean) {
                    canvas.colorPickerMode = state
                }
            })
            addSeparator()
            add(ImageViewerAction("Zoom in", icon("zoomIn.svg")) { canvas.zoomBy(1.25) })
            add(ImageViewerAction("Zoom out", icon("zoomOut.svg")) { canvas.zoomBy(0.8) })
            add(ImageViewerAction("Actual size", icon("actualSize.svg")) { canvas.actualSize() })
            add(ImageViewerAction("Fit image to window", icon("fit.svg")) { canvas.fitToWindow() })
            addSeparator()
            add(ImageViewerAction("Rotate left 90°", icon("rotateLeft90.svg")) {
                canvas.rotateCounterclockwise()
            })
            add(ImageViewerAction("Rotate right 90°", icon("rotateRight90.svg")) {
                canvas.rotateClockwise()
            })
            add(ImageViewerAction("Rotate 180°", icon("rotate180.svg")) {
                canvas.rotate180()
            })
            add(ImageViewerAction("Reset rotation", icon("resetRotation.svg")) {
                canvas.resetRotation()
            })
            add(object : ImageViewerToggleAction("Flip horizontally", icon("flipHorizontal.svg")) {
                override fun isSelected(e: AnActionEvent): Boolean = canvas.flipHorizontal

                override fun setSelected(e: AnActionEvent, state: Boolean) {
                    canvas.flipHorizontal = state
                }
            })
            add(object : ImageViewerToggleAction("Flip vertically", icon("flipVertical.svg")) {
                override fun isSelected(e: AnActionEvent): Boolean = canvas.flipVertical

                override fun setSelected(e: AnActionEvent, state: Boolean) {
                    canvas.flipVertical = state
                }
            })
            addSeparator()
            add(object : DumbAwareAction("Help", null, icon("help.svg")) {
                override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

                override fun actionPerformed(e: AnActionEvent) {
                    showHelpPopup(e)
                }
            })
        }

        return ActionManager.getInstance()
            .createActionToolbar("BetterImageViewer.Toolbar", group, true)
            .apply {
                targetComponent = this@BetterImageFileEditor.component
                canvas.onColorPickerModeChanged = { updateActionsImmediately() }
                component.isOpaque = false
            }
            .component
    }

    private fun createCanvasContextMenu(): JPopupMenu {
        val group = DefaultActionGroup().apply {
            add(ImageViewerAction("Cut", null) { canvas.cutFile() })
            add(ImageViewerAction("Copy", null) { canvas.copyFile() })
            add(DefaultActionGroup("Copy path", true).apply {
                add(ImageViewerAction("Absolute path", null) { copyTextToClipboard(file.path) })
                add(ImageViewerAction("Relative path", null) { copyTextToClipboard(relativeFilePath()) })
            })
            addSeparator()
            add(ImageViewerAction("Normal mode", icon("normal.svg")) {
                canvas.dragMode = false
            })
            add(object : ImageViewerAction("Drag mode", icon("drag.svg"), { canvas.dragMode = true }) {
                override fun update(e: AnActionEvent) {
                    super.update(e)
                    e.presentation.isEnabled = !canvas.colorPickerMode
                }
            })
            addSeparator()
            add(object : ImageViewerToggleAction("Chessboard", icon("chessboard.svg")) {
                override fun isSelected(e: AnActionEvent): Boolean = canvas.showChessboard

                override fun setSelected(e: AnActionEvent, state: Boolean) {
                    canvas.showChessboard = state
                }
            })
            add(object : ImageViewerToggleAction("Pixel grid", icon("grid.svg")) {
                override fun isSelected(e: AnActionEvent): Boolean = canvas.showPixelGrid

                override fun setSelected(e: AnActionEvent, state: Boolean) {
                    canvas.showPixelGrid = state
                }
            })
            add(createChannelActionGroup())
            add(ImageViewerAction("Color picker", icon("colorPicker.svg")) {
                canvas.colorPickerMode = true
            })
            addSeparator()
            add(ImageViewerAction("Zoom in", icon("zoomIn.svg")) { canvas.zoomBy(1.25) })
            add(ImageViewerAction("Zoom out", icon("zoomOut.svg")) { canvas.zoomBy(0.8) })
            add(ImageViewerAction("Actual size", icon("actualSize.svg")) { canvas.actualSize() })
            add(ImageViewerAction("Fit image to window", icon("fit.svg")) { canvas.fitToWindow() })
            addSeparator()
            add(ImageViewerAction("Rotate left 90°", icon("rotateLeft90.svg")) {
                canvas.rotateCounterclockwise()
            })
            add(ImageViewerAction("Rotate right 90°", icon("rotateRight90.svg")) {
                canvas.rotateClockwise()
            })
            add(ImageViewerAction("Rotate 180°", icon("rotate180.svg")) {
                canvas.rotate180()
            })
            add(ImageViewerAction("Reset rotation", icon("resetRotation.svg")) {
                canvas.resetRotation()
            })
            add(object : ImageViewerToggleAction("Flip horizontally", icon("flipHorizontal.svg")) {
                override fun isSelected(e: AnActionEvent): Boolean = canvas.flipHorizontal

                override fun setSelected(e: AnActionEvent, state: Boolean) {
                    canvas.flipHorizontal = state
                }
            })
            add(object : ImageViewerToggleAction("Flip vertically", icon("flipVertical.svg")) {
                override fun isSelected(e: AnActionEvent): Boolean = canvas.flipVertical

                override fun setSelected(e: AnActionEvent, state: Boolean) {
                    canvas.flipVertical = state
                }
            })
        }
        return ActionManager.getInstance()
            .createActionPopupMenu("BetterImageViewer.ContextMenu", group)
            .component
    }

    private fun copyTextToClipboard(text: String) {
        CopyPasteManager.getInstance().setContents(StringSelection(text))
    }

    private fun relativeFilePath(): String {
        val basePath = project.basePath ?: return file.path
        return runCatching {
            Path.of(basePath).relativize(Path.of(file.path)).toString()
        }.getOrDefault(file.path)
    }

    private fun createChannelActionGroup(): DefaultActionGroup {
        return DefaultActionGroup("Color channels", true).apply {
            templatePresentation.icon = icon("channels.svg")
            add(channelAction("Alpha", enabled = imageData.hasAlpha) { channels, state -> channels.copy(alpha = state) })
            add(channelAction("Red", enabled = true) { channels, state -> channels.copy(red = state) })
            add(channelAction("Green", enabled = true) { channels, state -> channels.copy(green = state) })
            add(channelAction("Blue", enabled = true) { channels, state -> channels.copy(blue = state) })
        }
    }

    private fun channelAction(
        text: String,
        enabled: Boolean,
        updateChannels: (Channels, Boolean) -> Channels
    ): ToggleAction {
        return object : ImageViewerToggleAction(text, null) {
            override fun update(e: AnActionEvent) {
                super.update(e)
                e.presentation.isEnabled = enabled
            }

            override fun isSelected(e: AnActionEvent): Boolean {
                return when (text) {
                    "Alpha" -> canvas.channels.alpha
                    "Red" -> canvas.channels.red
                    "Green" -> canvas.channels.green
                    "Blue" -> canvas.channels.blue
                    else -> false
                }
            }

            override fun setSelected(e: AnActionEvent, state: Boolean) {
                if (!enabled) return
                canvas.channels = updateChannels(canvas.channels, state)
            }
        }
    }

    private fun showHelpPopup(e: AnActionEvent) {
        val panel = JBPanel<JBPanel<*>>(GridBagLayout()).apply {
            border = JBUI.Borders.empty(10, 12)
            background = UIUtil.getPanelBackground()
        }
        val constraints = GridBagConstraints().apply {
            gridx = 0
            anchor = GridBagConstraints.WEST
            fill = GridBagConstraints.HORIZONTAL
            weightx = 1.0
        }

        helpSection(panel, constraints, "Mouse")
        helpItem(panel, constraints, "Normal mode", "Inspect pixels without moving the image.")
        helpItem(panel, constraints, "Drag mode", "Left-drag to move a zoomed image.")
        helpItem(panel, constraints, "Middle mouse", "Hold and drag to move the image in any mode.")
        helpItem(panel, constraints, "Ctrl + wheel", "Zoom in or out around the cursor.")

        helpSection(panel, constraints, "Keyboard")
        helpItem(panel, constraints, "Arrow keys", "Move the viewport.")
        helpItem(panel, constraints, "Shift + arrows", "Move the viewport faster.")

        helpSection(panel, constraints, "Image")
        helpItem(panel, constraints, "Rotate", "Rotate the displayed image without changing the file.")
        helpItem(panel, constraints, "Flip", "Mirror the displayed image horizontally or vertically.")

        helpSection(panel, constraints, "Color Picker")
        helpItem(panel, constraints, "Left click", "Copy the current color and exit picker mode.")
        helpItem(panel, constraints, "Right click", "Cancel picker mode.")
        helpItem(panel, constraints, "R", "Switch between HEX and RGB/RGBA.")

        val popup = JBPopupFactory.getInstance()
            .createComponentPopupBuilder(panel, null)
            .setTitle("Better Image Viewer Help")
            .setResizable(false)
            .setMovable(true)
            .setRequestFocus(false)
            .createPopup()
        val preferredSize = panel.preferredSize
        val x = ((component.width - preferredSize.width) / 2).coerceAtLeast(0)
        val y = ((component.height - preferredSize.height) / 2).coerceAtLeast(0)
        popup.show(RelativePoint(component, Point(x, y)))
    }

    private fun helpSection(panel: JBPanel<*>, constraints: GridBagConstraints, title: String) {
        constraints.gridy++
        constraints.insets = JBUI.insets(8, 0, 3, 0)
        panel.add(JBLabel(title).apply {
            foreground = ImageViewerTheme.primaryTextColor()
        }, constraints)
    }

    private fun helpItem(panel: JBPanel<*>, constraints: GridBagConstraints, action: String, description: String) {
        constraints.gridy++
        constraints.insets = JBUI.insets(2, 0)
        panel.add(JBPanel<JBPanel<*>>(FlowLayout(FlowLayout.LEFT, 8, 0)).apply {
            isOpaque = false
            add(JBLabel(action).apply {
                foreground = ImageViewerTheme.primaryTextColor()
            })
            add(JBLabel(description).apply {
                foreground = ImageViewerTheme.secondaryTextColor()
            })
        }, constraints)
    }

    private fun createStatusBar(): JComponent {
        return JBPanel<JBPanel<*>>(BorderLayout()).apply {
            border = JBUI.Borders.empty(4, 8)
            background = UIUtil.getPanelBackground()
            add(statusLabel, BorderLayout.WEST)
        }
    }

    private fun updatePixelStatus(pixel: PixelInfo?) {
        statusLabel.text = when (pixel) {
            null -> " "
            else -> {
                val color = Color(pixel.argb, true)
                val hex = if (imageData.hasAlpha) {
                    "#%02X%02X%02X%02X".format(color.red, color.green, color.blue, color.alpha)
                } else {
                    "#%02X%02X%02X".format(color.red, color.green, color.blue)
                }
                val rgb = if (imageData.hasAlpha) {
                    "RGBA(${color.red}, ${color.green}, ${color.blue}, ${color.alpha})"
                } else {
                    "RGB(${color.red}, ${color.green}, ${color.blue})"
                }
                "Pixel ${pixel.x + 1}, ${pixel.y + 1}    $hex    $rgb"
            }
        }
    }

    private fun updateZoomButtons() = Unit

    private fun infoItem(label: String, value: JBLabel): JComponent {
        return JBPanel<JBPanel<*>>(FlowLayout(FlowLayout.LEFT, 4, 0)).apply {
            isOpaque = false
            add(JBLabel("$label:").apply { foreground = ImageViewerTheme.secondaryTextColor() })
            add(value)
        }
    }

    private fun icon(name: String): Icon {
        return com.intellij.openapi.util.IconLoader.getIcon("/icons/imageViewer/$name", javaClass)
    }
}

private class ImageCanvas(
    private val project: Project,
    private val file: VirtualFile,
    private val source: BufferedImage,
    private val sourceHasAlpha: Boolean
) : JBPanel<ImageCanvas>(), UiDataProvider {
    private val copyPasteSupport = CopyPasteDelegator(project, this)
    var onPixelHover: ((PixelInfo?) -> Unit)? = null
    var onViewportChanged: (() -> Unit)? = null
    var onColorPickerModeChanged: (() -> Unit)? = null
    var dragMode: Boolean = false
        set(value) {
            field = value
            if (!middleButtonDragging) {
                cursor = interactionCursor()
            }
        }
    var showChessboard: Boolean = true
        set(value) {
            field = value
            repaint()
        }
    var showPixelGrid: Boolean = false
        set(value) {
            field = value
            repaint()
        }
    var channels: Channels = Channels()
        set(value) {
            field = value
            filteredImage = null
            transformedImage = null
            repaint()
        }
    var flipHorizontal: Boolean = false
        set(value) {
            if (field == value) return
            transformKeepingCenter {
                field = value
                transformedImage = null
            }
        }
    var flipVertical: Boolean = false
        set(value) {
            if (field == value) return
            transformKeepingCenter {
                field = value
                transformedImage = null
            }
        }
    var colorPickerMode: Boolean = false
        set(value) {
            field = value
            if (value) {
                dragMode = false
                stopPanAnimation()
                dragStart = null
                middleButtonDragging = false
                requestFocusInWindow()
            } else {
                colorPickerPoint = null
                colorPickerPixel = null
            }
            cursor = interactionCursor()
            onColorPickerModeChanged?.invoke()
            repaint()
        }
    var contextMenuFactory: (() -> JPopupMenu)? = null

    private var scale = 1.0
    private var offsetX = 0.0
    private var offsetY = 0.0
    private var fittedOnce = false
    private var userChangedViewport = false
    private var dragStart: Point? = null
    private var dragOffsetX = 0.0
    private var dragOffsetY = 0.0
    private var middleButtonDragging = false
    private var filteredImage: BufferedImage? = null
    private var transformedImage: BufferedImage? = null
    private var rotationQuadrants = 0
    private var suppressContextMenuRelease = false
    private var panAnimation: Timer? = null
    private val activePanDirections = mutableMapOf<PanDirection, Boolean>()
    private var colorPickerPoint: Point? = null
    private var colorPickerPixel: PixelInfo? = null
    private var colorPickerRgbFormat = false

    init {
        background = ImageViewerTheme.canvasBackground()
        isFocusable = true
        addComponentListener(object : ComponentAdapter() {
            override fun componentResized(e: ComponentEvent) {
                if (!fittedOnce || !userChangedViewport) {
                    fitWidth()
                    fittedOnce = true
                } else {
                    clampOffsets()
                    repaint()
                }
            }
        })
        val mouseHandler = object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) {
                requestFocusInWindow()
                if (colorPickerMode) {
                    updateColorPicker(e)
                    when (e.button) {
                        MouseEvent.BUTTON1 -> {
                            copyPickedColor()?.let { copied ->
                                showCopiedToast(copied, e.point)
                            }
                            colorPickerMode = false
                        }
                        MouseEvent.BUTTON3 -> {
                            suppressContextMenuRelease = true
                            colorPickerMode = false
                        }
                    }
                    e.consume()
                    return
                }
                if (showContextMenuIfNeeded(e)) return
                if ((dragMode && e.button == MouseEvent.BUTTON1) || e.button == MouseEvent.BUTTON2) {
                    stopPanAnimation()
                    dragStart = e.point
                    dragOffsetX = offsetX
                    dragOffsetY = offsetY
                    middleButtonDragging = e.button == MouseEvent.BUTTON2
                    cursor = interactionCursor()
                }
            }

            override fun mouseDragged(e: MouseEvent) {
                if (colorPickerMode) {
                    updateColorPicker(e)
                    return
                }
                val start = dragStart ?: return
                if (!dragMode && !middleButtonDragging) return
                offsetX = dragOffsetX + e.x - start.x
                offsetY = dragOffsetY + e.y - start.y
                userChangedViewport = true
                clampOffsets()
                publishPixel(e)
                repaint()
            }

            override fun mouseReleased(e: MouseEvent) {
                if (suppressContextMenuRelease) {
                    suppressContextMenuRelease = false
                    if (e.isPopupTrigger) {
                        e.consume()
                        return
                    }
                }
                if (colorPickerMode) return
                if (showContextMenuIfNeeded(e)) return
                dragStart = null
                middleButtonDragging = false
                cursor = interactionCursor()
            }

            override fun mouseMoved(e: MouseEvent) {
                if (colorPickerMode) {
                    updateColorPicker(e)
                    return
                }
                publishPixel(e)
            }

            override fun mouseExited(e: MouseEvent) {
                colorPickerPoint = null
                colorPickerPixel = null
                repaint()
                onPixelHover?.invoke(null)
            }
        }
        addMouseListener(mouseHandler)
        addMouseMotionListener(mouseHandler)
        addFocusListener(object : FocusAdapter() {
            override fun focusLost(e: FocusEvent) {
                stopPanAnimation()
            }
        })
        addMouseWheelListener { event ->
            if (!event.isControlDown) return@addMouseWheelListener
            val factor = if (event.preciseWheelRotation < 0) 1.15 else 1.0 / 1.15
            zoomAt(event.x.toDouble(), event.y.toDouble(), factor)
            publishPixel(event)
            event.consume()
        }
        bindKeyboardPanning()
        bindColorPickerKeys()
    }

    override fun uiDataSnapshot(sink: DataSink) {
        sink.set(CommonDataKeys.PROJECT, project)
        sink.set(CommonDataKeys.VIRTUAL_FILE, file)
        sink.set(CommonDataKeys.VIRTUAL_FILE_ARRAY, arrayOf(file))
        sink.set(PlatformDataKeys.CUT_PROVIDER, copyPasteSupport.cutProvider)
        sink.set(PlatformDataKeys.COPY_PROVIDER, copyPasteSupport.copyProvider)
        sink.lazy(CommonDataKeys.PSI_FILE) {
            findPsiFile()
        }
        sink.lazy(CommonDataKeys.PSI_ELEMENT) {
            findPsiFile()
        }
        sink.lazy(PlatformCoreDataKeys.PSI_ELEMENT_ARRAY) {
            findPsiFile()?.let { arrayOf(it) } ?: PsiElement.EMPTY_ARRAY
        }
    }

    fun cutFile() {
        val dataContext = DataManager.getInstance().getDataContext(this)
        val cutProvider = copyPasteSupport.cutProvider
        if (cutProvider.isCutEnabled(dataContext)) {
            cutProvider.performCut(dataContext)
        }
    }

    fun copyFile() {
        val dataContext = DataManager.getInstance().getDataContext(this)
        val copyProvider = copyPasteSupport.copyProvider
        if (copyProvider.isCopyEnabled(dataContext)) {
            copyProvider.performCopy(dataContext)
        }
    }

    private fun findPsiFile(): PsiFile? {
        return if (file.isValid) PsiManager.getInstance(project).findFile(file) else null
    }

    private fun showContextMenuIfNeeded(e: MouseEvent): Boolean {
        if (!e.isPopupTrigger) return false
        contextMenuFactory?.invoke()?.show(this, e.x, e.y)
        e.consume()
        return true
    }

    private fun bindKeyboardPanning() {
        bindPanKey(PanDirection.LEFT, "pressed LEFT", pressed = true, fast = false)
        bindPanKey(PanDirection.LEFT, "shift pressed LEFT", pressed = true, fast = true)
        bindPanKey(PanDirection.LEFT, "released LEFT", pressed = false, fast = false)
        bindPanKey(PanDirection.LEFT, "shift released LEFT", pressed = false, fast = false)

        bindPanKey(PanDirection.RIGHT, "pressed RIGHT", pressed = true, fast = false)
        bindPanKey(PanDirection.RIGHT, "shift pressed RIGHT", pressed = true, fast = true)
        bindPanKey(PanDirection.RIGHT, "released RIGHT", pressed = false, fast = false)
        bindPanKey(PanDirection.RIGHT, "shift released RIGHT", pressed = false, fast = false)

        bindPanKey(PanDirection.UP, "pressed UP", pressed = true, fast = false)
        bindPanKey(PanDirection.UP, "shift pressed UP", pressed = true, fast = true)
        bindPanKey(PanDirection.UP, "released UP", pressed = false, fast = false)
        bindPanKey(PanDirection.UP, "shift released UP", pressed = false, fast = false)

        bindPanKey(PanDirection.DOWN, "pressed DOWN", pressed = true, fast = false)
        bindPanKey(PanDirection.DOWN, "shift pressed DOWN", pressed = true, fast = true)
        bindPanKey(PanDirection.DOWN, "released DOWN", pressed = false, fast = false)
        bindPanKey(PanDirection.DOWN, "shift released DOWN", pressed = false, fast = false)
    }

    private fun bindPanKey(direction: PanDirection, keyStroke: String, pressed: Boolean, fast: Boolean) {
        val actionKey = "betterImageViewer.pan.$keyStroke"
        inputMap.put(KeyStroke.getKeyStroke(keyStroke), actionKey)
        actionMap.put(actionKey, object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent) {
                setPanDirection(direction, pressed, fast)
            }
        })
    }

    private fun bindColorPickerKeys() {
        bindColorPickerFormatKey("pressed R")
    }

    private fun bindColorPickerFormatKey(keyStroke: String) {
        val actionKey = "betterImageViewer.colorPickerFormat.$keyStroke"
        inputMap.put(KeyStroke.getKeyStroke(keyStroke), actionKey)
        actionMap.put(actionKey, object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent) {
                if (!colorPickerMode) return
                colorPickerRgbFormat = !colorPickerRgbFormat
                repaint()
            }
        })
    }

    fun zoomBy(factor: Double) {
        zoomAt(width / 2.0, height / 2.0, factor)
    }

    fun actualSize() {
        setScaleKeepingCenter(1.0)
    }

    fun fitToWindow() {
        if (width <= 0 || height <= 0) return
        stopPanAnimation()
        scale = min(width.toDouble() / imageWidth(), height.toDouble() / imageHeight())
        centerImage()
        userChangedViewport = true
        onViewportChanged?.invoke()
        repaint()
    }

    fun rotateClockwise() {
        transformKeepingCenter {
            rotationQuadrants = Math.floorMod(rotationQuadrants + 1, 4)
            transformedImage = null
        }
    }

    fun rotateCounterclockwise() {
        transformKeepingCenter {
            rotationQuadrants = Math.floorMod(rotationQuadrants + 3, 4)
            transformedImage = null
        }
    }

    fun rotate180() {
        transformKeepingCenter {
            rotationQuadrants = Math.floorMod(rotationQuadrants + 2, 4)
            transformedImage = null
        }
    }

    fun resetRotation() {
        if (rotationQuadrants == 0) return
        transformKeepingCenter {
            rotationQuadrants = 0
            transformedImage = null
        }
    }

    private fun setPanDirection(direction: PanDirection, pressed: Boolean, fast: Boolean) {
        if (pressed) {
            activePanDirections[direction] = fast
            startPanAnimation()
        } else {
            activePanDirections.remove(direction)
            if (activePanDirections.isEmpty()) {
                stopPanAnimation()
            }
        }
    }

    private fun startPanAnimation() {
        if (panAnimation == null) {
            panAnimation = Timer(PAN_ANIMATION_FRAME_MS) {
                updatePanAnimation()
            }.apply {
                isCoalesce = true
            }
        }
        if (panAnimation?.isRunning != true) {
            panAnimation?.start()
        }
    }

    private fun fitWidth() {
        if (width <= 0 || imageWidth() <= 0) return
        scale = width.toDouble() / imageWidth()
        offsetX = 0.0
        offsetY = (height - imageHeight() * scale) / 2.0
        clampOffsets()
        onViewportChanged?.invoke()
        repaint()
    }

    private fun setScaleKeepingCenter(newScale: Double) {
        stopPanAnimation()
        val centerX = width / 2.0
        val centerY = height / 2.0
        val imageX = (centerX - offsetX) / scale
        val imageY = (centerY - offsetY) / scale
        scale = newScale.coerceIn(MIN_SCALE, MAX_SCALE)
        offsetX = centerX - imageX * scale
        offsetY = centerY - imageY * scale
        userChangedViewport = true
        clampOffsets()
        onViewportChanged?.invoke()
        repaint()
    }

    private fun zoomAt(viewX: Double, viewY: Double, factor: Double) {
        stopPanAnimation()
        val imageX = (viewX - offsetX) / scale
        val imageY = (viewY - offsetY) / scale
        scale = (scale * factor).coerceIn(MIN_SCALE, MAX_SCALE)
        offsetX = viewX - imageX * scale
        offsetY = viewY - imageY * scale
        userChangedViewport = true
        clampOffsets()
        onViewportChanged?.invoke()
        repaint()
    }

    private fun centerImage() {
        offsetX = (width - imageWidth() * scale) / 2.0
        offsetY = (height - imageHeight() * scale) / 2.0
        clampOffsets()
    }

    private fun transformKeepingCenter(updateTransform: () -> Unit) {
        stopPanAnimation()
        val centerSource = sourcePixelAt(width / 2.0, height / 2.0)
        updateTransform()
        if (centerSource == null) {
            centerImage()
        } else {
            val imagePoint = sourceToImagePixel(centerSource.x, centerSource.y)
            offsetX = width / 2.0 - (imagePoint.x + 0.5) * scale
            offsetY = height / 2.0 - (imagePoint.y + 0.5) * scale
            clampOffsets()
        }
        userChangedViewport = true
        onViewportChanged?.invoke()
        repaint()
    }

    private fun clampOffsets() {
        val clamped = clampedOffsets(offsetX, offsetY)
        offsetX = clamped.first
        offsetY = clamped.second
    }

    private fun clampedOffsets(x: Double, y: Double): Pair<Double, Double> {
        val scaledWidth = imageWidth() * scale
        val scaledHeight = imageHeight() * scale
        return Pair(
            clamp(x, width - scaledWidth - EDGE_BUFFER, EDGE_BUFFER),
            clamp(y, height - scaledHeight - EDGE_BUFFER, EDGE_BUFFER)
        )
    }

    private fun updatePanAnimation() {
        if (activePanDirections.isEmpty()) {
            stopPanAnimation()
            return
        }

        var dx = 0.0
        var dy = 0.0
        activePanDirections.forEach { (direction, fast) ->
            val step = if (fast) KEYBOARD_FAST_PAN_STEP else KEYBOARD_PAN_STEP
            dx += direction.x * step
            dy += direction.y * step
        }
        val clamped = clampedOffsets(offsetX + dx, offsetY + dy)
        offsetX = clamped.first
        offsetY = clamped.second
        userChangedViewport = true
        onViewportChanged?.invoke()
        repaint()
    }

    private fun stopPanAnimation() {
        activePanDirections.clear()
        panAnimation?.stop()
    }

    override fun paintComponent(g: Graphics) {
        super.paintComponent(g)
        val graphics = g.create() as Graphics2D
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, interpolationHint())
            val imageBounds = scaledImageBounds()
            if (showChessboard) {
                paintChessboard(graphics, imageBounds)
            }
            graphics.drawImage(
                displayImage(),
                imageBounds.x,
                imageBounds.y,
                imageBounds.x + imageBounds.width,
                imageBounds.y + imageBounds.height,
                0,
                0,
                imageWidth(),
                imageHeight(),
                null
            )
            if (showPixelGrid) {
                paintPixelGrid(graphics)
            }
            paintColorPicker(graphics)
        } finally {
            graphics.dispose()
        }
    }

    private fun scaledImageBounds(): Rectangle {
        val x1 = floor(offsetX).toInt()
        val y1 = floor(offsetY).toInt()
        val x2 = ceil(offsetX + imageWidth() * scale).toInt()
        val y2 = ceil(offsetY + imageHeight() * scale).toInt()
        return Rectangle(x1, y1, max(1, x2 - x1), max(1, y2 - y1))
    }

    private fun paintChessboard(g: Graphics2D, bounds: Rectangle) {
        val light = ImageViewerTheme.chessboardLight()
        val dark = ImageViewerTheme.chessboardDark()
        val tile = 12
        val clip = g.clipBounds
        val startX = max(bounds.x, clip.x)
        val startY = max(bounds.y, clip.y)
        val endX = min(bounds.x + bounds.width, clip.x + clip.width)
        val endY = min(bounds.y + bounds.height, clip.y + clip.height)
        var cy = startY - Math.floorMod(startY - bounds.y, tile)
        while (cy < endY) {
            var cx = startX - Math.floorMod(startX - bounds.x, tile)
            while (cx < endX) {
                val even = ((cx - bounds.x) / tile + (cy - bounds.y) / tile) % 2 == 0
                g.color = if (even) light else dark
                g.fillRect(cx, cy, min(tile, endX - cx), min(tile, endY - cy))
                cx += tile
            }
            cy += tile
        }
    }

    private fun paintPixelGrid(g: Graphics2D) {
        if (scale < 6.0) return
        g.color = ImageViewerTheme.pixelGridColor()
        val left = max(0, floor((-offsetX) / scale).toInt())
        val top = max(0, floor((-offsetY) / scale).toInt())
        val right = min(imageWidth(), ceil((width - offsetX) / scale).toInt())
        val bottom = min(imageHeight(), ceil((height - offsetY) / scale).toInt())
        for (x in left..right) {
            val viewX = (offsetX + x * scale).roundToInt()
            g.drawLine(viewX, (offsetY + top * scale).roundToInt(), viewX, (offsetY + bottom * scale).roundToInt())
        }
        for (y in top..bottom) {
            val viewY = (offsetY + y * scale).roundToInt()
            g.drawLine((offsetX + left * scale).roundToInt(), viewY, (offsetX + right * scale).roundToInt(), viewY)
        }
    }

    private fun interpolationHint(): Any {
        return if (scale >= 8.0) {
            RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR
        } else {
            RenderingHints.VALUE_INTERPOLATION_BILINEAR
        }
    }

    private fun displayImage(): BufferedImage {
        if (!hasTransform()) return channelImage()
        transformedImage?.let { return it }
        val base = channelImage()
        val output = BufferedImage(imageWidth(), imageHeight(), BufferedImage.TYPE_INT_ARGB)
        for (y in 0 until output.height) {
            for (x in 0 until output.width) {
                val sourcePoint = imageToSourcePixel(x, y)
                output.setRGB(x, y, base.getRGB(sourcePoint.x, sourcePoint.y))
            }
        }
        transformedImage = output
        return output
    }

    private fun channelImage(): BufferedImage {
        if (channels == Channels()) return source
        filteredImage?.let { return it }
        val output = BufferedImage(source.width, source.height, BufferedImage.TYPE_INT_ARGB)
        for (y in 0 until source.height) {
            for (x in 0 until source.width) {
                val argb = source.getRGB(x, y)
                val alpha = if (channels.alpha) (argb ushr 24) and 0xFF else 0xFF
                val red = if (channels.red) (argb ushr 16) and 0xFF else 0
                val green = if (channels.green) (argb ushr 8) and 0xFF else 0
                val blue = if (channels.blue) argb and 0xFF else 0
                output.setRGB(x, y, (alpha shl 24) or (red shl 16) or (green shl 8) or blue)
            }
        }
        filteredImage = output
        return output
    }

    private fun hasTransform(): Boolean {
        return rotationQuadrants != 0 || flipHorizontal || flipVertical
    }

    private fun imageWidth(): Int {
        return if (rotationQuadrants % 2 == 0) source.width else source.height
    }

    private fun imageHeight(): Int {
        return if (rotationQuadrants % 2 == 0) source.height else source.width
    }

    private fun sourcePixelAt(viewX: Double, viewY: Double): Point? {
        val imageX = floor((viewX - offsetX) / scale).toInt()
        val imageY = floor((viewY - offsetY) / scale).toInt()
        if (imageX !in 0 until imageWidth() || imageY !in 0 until imageHeight()) return null
        return imageToSourcePixel(imageX, imageY)
    }

    private fun imageToSourcePixel(imageX: Int, imageY: Int): Point {
        val rotatedWidth = if (rotationQuadrants % 2 == 0) source.width else source.height
        val rotatedHeight = if (rotationQuadrants % 2 == 0) source.height else source.width
        val rotatedX = if (flipHorizontal) rotatedWidth - 1 - imageX else imageX
        val rotatedY = if (flipVertical) rotatedHeight - 1 - imageY else imageY
        return when (rotationQuadrants) {
            1 -> Point(rotatedY, source.height - 1 - rotatedX)
            2 -> Point(source.width - 1 - rotatedX, source.height - 1 - rotatedY)
            3 -> Point(source.width - 1 - rotatedY, rotatedX)
            else -> Point(rotatedX, rotatedY)
        }
    }

    private fun sourceToImagePixel(sourceX: Int, sourceY: Int): Point {
        val rotatedWidth = if (rotationQuadrants % 2 == 0) source.width else source.height
        val rotatedPoint = when (rotationQuadrants) {
            1 -> Point(source.height - 1 - sourceY, sourceX)
            2 -> Point(source.width - 1 - sourceX, source.height - 1 - sourceY)
            3 -> Point(sourceY, source.width - 1 - sourceX)
            else -> Point(sourceX, sourceY)
        }
        val imageX = if (flipHorizontal) rotatedWidth - 1 - rotatedPoint.x else rotatedPoint.x
        val imageY = if (flipVertical) imageHeight() - 1 - rotatedPoint.y else rotatedPoint.y
        return Point(imageX, imageY)
    }

    private fun publishPixel(e: MouseEvent) {
        val pixel = pixelAt(e)
        onPixelHover?.invoke(pixel)
    }

    private fun updateColorPicker(e: MouseEvent) {
        colorPickerPoint = e.point
        colorPickerPixel = pixelAt(e)
        onPixelHover?.invoke(colorPickerPixel)
        repaint()
    }

    private fun pixelAt(e: MouseEvent): PixelInfo? {
        val imageX = floor((e.x - offsetX) / scale).toInt()
        val imageY = floor((e.y - offsetY) / scale).toInt()
        return if (imageX in 0 until imageWidth() && imageY in 0 until imageHeight()) {
            val sourcePoint = imageToSourcePixel(imageX, imageY)
            PixelInfo(sourcePoint.x, sourcePoint.y, source.getRGB(sourcePoint.x, sourcePoint.y))
        } else {
            null
        }
    }

    private fun copyPickedColor(): String? {
        val pixel = colorPickerPixel ?: return null
        val value = formatColor(pixel, colorPickerRgbFormat)
        CopyPasteManager.getInstance().setContents(StringSelection(value))
        return value
    }

    private fun showCopiedToast(value: String, location: Point) {
        val label = JBLabel("Copied $value").apply {
            border = JBUI.Borders.empty(5, 10)
            foreground = ImageViewerTheme.primaryTextColor()
        }
        val balloon = JBPopupFactory.getInstance()
            .createBalloonBuilder(label)
            .setFillColor(ImageViewerTheme.colorPickerBubbleBackground())
            .setBorderColor(ImageViewerTheme.colorPickerBubbleBorder())
            .setHideOnClickOutside(true)
            .setHideOnKeyOutside(true)
            .setFadeoutTime(COPY_TOAST_FADEOUT_MS)
            .createBalloon()
        balloon.show(RelativePoint(this, location), Balloon.Position.above)
    }

    private fun paintColorPicker(g: Graphics2D) {
        if (!colorPickerMode) return
        val point = colorPickerPoint ?: return
        val pixel = colorPickerPixel ?: return
        val color = Color(pixel.argb, true)
        val text = formatColor(pixel, colorPickerRgbFormat)
        val ringSize = 44
        val ringStroke = 10f
        val textGap = 8
        val textPaddingX = 8
        val textPaddingY = 4
        val oldStroke = g.stroke
        val oldFont = g.font
        val oldAntialiasing = g.getRenderingHint(RenderingHints.KEY_ANTIALIASING)
        val oldTextAntialiasing = g.getRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING)
        val oldFractionalMetrics = g.getRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS)
        g.font = oldFont.deriveFont(Font.PLAIN)
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_OFF)

        val metrics = g.fontMetrics
        val textWidth = metrics.stringWidth(text)
        val textContainerWidth = textWidth + textPaddingX * 2
        val textContainerHeight = metrics.height + textPaddingY * 2
        val ringX = point.x - ringSize / 2
        val ringY = point.y - ringSize / 2
        val textContainerX = (point.x - textContainerWidth / 2).coerceIn(0, max(0, width - textContainerWidth))
        val textContainerY = (ringY + ringSize + textGap).coerceAtMost(max(0, height - textContainerHeight))
        val textX = textContainerX + textPaddingX
        val textBaseline = textContainerY + textPaddingY + metrics.ascent

        g.stroke = BasicStroke(ringStroke, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.color = color
        g.drawOval(ringX, ringY, ringSize, ringSize)

        g.color = ImageViewerTheme.colorPickerBubbleBackground()
        g.fillRoundRect(textContainerX, textContainerY, textContainerWidth, textContainerHeight, 8, 8)
        g.color = ImageViewerTheme.primaryTextColor()
        g.drawString(text, textX, textBaseline)

        g.stroke = oldStroke
        g.font = oldFont
        g.setRenderingHint(
            RenderingHints.KEY_ANTIALIASING,
            oldAntialiasing ?: RenderingHints.VALUE_ANTIALIAS_DEFAULT
        )
        g.setRenderingHint(
            RenderingHints.KEY_TEXT_ANTIALIASING,
            oldTextAntialiasing ?: RenderingHints.VALUE_TEXT_ANTIALIAS_DEFAULT
        )
        g.setRenderingHint(
            RenderingHints.KEY_FRACTIONALMETRICS,
            oldFractionalMetrics ?: RenderingHints.VALUE_FRACTIONALMETRICS_DEFAULT
        )
    }

    private fun formatColor(pixel: PixelInfo, rgbFormat: Boolean): String {
        val color = Color(pixel.argb, true)
        return if (rgbFormat) {
            if (sourceHasAlpha) {
                "RGBA(${color.red}, ${color.green}, ${color.blue}, ${color.alpha})"
            } else {
                "RGB(${color.red}, ${color.green}, ${color.blue})"
            }
        } else if (sourceHasAlpha) {
            "#%02X%02X%02X%02X".format(color.red, color.green, color.blue, color.alpha)
        } else {
            "#%02X%02X%02X".format(color.red, color.green, color.blue)
        }
    }

    private fun clamp(value: Double, minValue: Double, maxValue: Double): Double {
        return when {
            minValue <= maxValue -> value.coerceIn(minValue, maxValue)
            else -> (minValue + maxValue) / 2.0
        }
    }

    private fun interactionCursor(): Cursor {
        return if (colorPickerMode) {
            Cursor.getPredefinedCursor(Cursor.CROSSHAIR_CURSOR)
        } else if (dragMode || middleButtonDragging) {
            Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR)
        } else {
            Cursor.getDefaultCursor()
        }
    }

    companion object {
        private const val EDGE_BUFFER = 96.0
        private const val MIN_SCALE = 0.02
        private const val MAX_SCALE = 64.0
        private const val KEYBOARD_PAN_STEP = 8.0
        private const val KEYBOARD_FAST_PAN_STEP = 32.0
        private const val PAN_ANIMATION_FRAME_MS = 16
        private const val COPY_TOAST_FADEOUT_MS = 1200L
    }
}

private enum class PanDirection(val x: Double, val y: Double) {
    LEFT(1.0, 0.0),
    RIGHT(-1.0, 0.0),
    UP(0.0, 1.0),
    DOWN(0.0, -1.0)
}

private data class Channels(
    val alpha: Boolean = true,
    val red: Boolean = true,
    val green: Boolean = true,
    val blue: Boolean = true,
)

private data class PixelInfo(val x: Int, val y: Int, val argb: Int)

private open class ImageViewerAction(
    text: String,
    icon: Icon?,
    private val action: () -> Unit
) : DumbAwareAction(text, null, icon) {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

    override fun actionPerformed(e: AnActionEvent) {
        action()
    }
}

private abstract class ImageViewerToggleAction(
    text: String,
    icon: Icon?
) : ToggleAction(text, null, icon), DumbAware {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
}

private object ImageViewerTheme {
    fun canvasBackground(): Color {
        return namedColor(
            "ImageViewer.canvas.background",
            "EditorPane.background",
            "Panel.background",
            fallback = UIUtil.getPanelBackground()
        )
    }

    fun chessboardLight(): Color {
        val base = namedColor(
            "ImageViewer.chessboard.light",
            "EditorPane.background",
            "Panel.background",
            fallback = canvasBackground()
        )
        return mix(base, contrastTarget(), 0.06)
    }

    fun chessboardDark(): Color {
        val base = namedColor(
            "ImageViewer.chessboard.dark",
            "EditorPane.background",
            "Panel.background",
            fallback = canvasBackground()
        )
        return mix(base, contrastTarget(), 0.16)
    }

    fun pixelGridColor(): Color {
        val configured = namedColorOrNull("ImageViewer.grid.color", "Editor.gridColor")
        if (configured != null) return withAlpha(configured, 112)

        val editorScheme = EditorColorsManager.getInstance().globalScheme
        val editorGridColor = editorScheme.getColor(EditorColors.CARET_ROW_COLOR)
        if (editorGridColor != null) return withAlpha(editorGridColor, 96)

        return withAlpha(contrastTarget(), 96)
    }

    fun secondaryTextColor(): Color {
        return namedColor(
            "Label.disabledForeground",
            "Label.disabledText",
            "ContextHelp.foreground",
            fallback = UIUtil.getLabelDisabledForeground()
        )
    }

    fun primaryTextColor(): Color {
        return namedColor(
            "Label.foreground",
            "EditorPane.foreground",
            fallback = UIUtil.getLabelForeground()
        )
    }

    fun colorPickerBubbleBackground(): Color {
        return namedColor(
            "ImageViewer.colorPicker.background",
            "PopupMenu.background",
            "Panel.background",
            fallback = UIUtil.getPanelBackground()
        )
    }

    fun colorPickerBubbleBorder(): Color {
        return namedColor(
            "ImageViewer.colorPicker.border",
            "Component.borderColor",
            "Borders.color",
            fallback = withAlpha(contrastTarget(), 80)
        )
    }

    private fun namedColor(vararg keys: String, fallback: Color): Color {
        return namedColorOrNull(*keys) ?: fallback
    }

    private fun namedColorOrNull(vararg keys: String): Color? {
        for (key in keys) {
            val color = UIManager.getColor(key)
            if (color != null) return color
        }
        return null
    }

    private fun contrastTarget(): Color {
        return if (UIUtil.isUnderDarcula()) Color.WHITE else Color.BLACK
    }

    private fun mix(base: Color, overlay: Color, amount: Double): Color {
        val alpha = amount.coerceIn(0.0, 1.0)
        return Color(
            blend(base.red, overlay.red, alpha),
            blend(base.green, overlay.green, alpha),
            blend(base.blue, overlay.blue, alpha),
            base.alpha
        )
    }

    private fun blend(base: Int, overlay: Int, amount: Double): Int {
        return (base + (overlay - base) * amount).roundToInt().coerceIn(0, 255)
    }

    private fun withAlpha(color: Color, alpha: Int): Color {
        return Color(color.red, color.green, color.blue, alpha.coerceIn(0, 255))
    }
}

private data class ImageData(
    val image: BufferedImage,
    val format: String,
    val hasAlpha: Boolean,
    val fileSize: Long
) {
    companion object {
        fun load(remoteImage: RemoteImageDataDto): ImageData {
            val bytes = remoteImage.bytes
            val format = ByteArrayInputStream(bytes).use { input ->
                val imageInput = ImageIO.createImageInputStream(input)
                requireNotNull(imageInput) { "Unable to read image stream" }
                imageInput.use { detectFormat(it, remoteImage.extension) }
            }
            val image = ByteArrayInputStream(bytes).use { input ->
                ImageIO.read(input)
            }
            requireNotNull(image) { "Unsupported image content" }
            return ImageData(image, format, image.colorModel.hasAlpha(), remoteImage.fileSize)
        }

        private fun detectFormat(stream: ImageInputStream, extension: String?): String {
            val readers = ImageIO.getImageReaders(stream)
            return if (readers.hasNext()) {
                val reader = readers.next()
                try {
                    reader.formatName.uppercase()
                } finally {
                    reader.dispose()
                }
            } else {
                extension?.uppercase() ?: "IMAGE"
            }
        }
    }
}

private fun formatFileSize(size: Long): String {
    if (size < 1024) return "$size B"
    val units = arrayOf("KB", "MB", "GB")
    var value = size.toDouble() / 1024.0
    var unit = 0
    while (value >= 1024.0 && unit < units.lastIndex) {
        value /= 1024.0
        unit += 1
    }
    return "${DecimalFormat("#,##0.#").format(value)} ${units[unit]}"
}
