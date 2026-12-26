package com.smoothnotes.pdf.ui

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.smoothnotes.pdf.model.DrawingTool
import com.smoothnotes.pdf.model.InkStroke
import com.smoothnotes.pdf.model.PalettePresets
import com.smoothnotes.pdf.pdf.PdfRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class NotesUiState(
    val pdfUri: Uri? = null,
    val pageCount: Int = 0,
    val currentPageIndex: Int = 0,
    val currentPageBitmap: Bitmap? = null,
    val isLoadingPage: Boolean = false,
    val activeTool: DrawingTool = DrawingTool.PEN,
    val penColor: Int = PalettePresets.penColors.first(),
    val highlighterColor: Int = PalettePresets.highlighterColors.first(),
    val penWidthRatio: Float = 0.0032f,
    val highlighterWidthRatio: Float = 0.022f,
    val stylusOnlyMode: Boolean = false,
    val strokesByPage: Map<Int, List<InkStroke>> = emptyMap(),
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val activeDisplayHz: Float = 60f,
    val maxSupportedHz: Float = 120f,
    val liveFps: Int = 0,
    val statusMessage: String? = null
) {
    val activeColor: Int
        get() = if (activeTool == DrawingTool.HIGHLIGHTER) highlighterColor else penColor

    val currentPageStrokes: List<InkStroke>
        get() = strokesByPage[currentPageIndex].orEmpty()
}

private sealed interface HistoryAction {
    data class AddStroke(val pageIndex: Int, val stroke: InkStroke) : HistoryAction
    data class RemoveStroke(val pageIndex: Int, val stroke: InkStroke) : HistoryAction
}

class NotesViewModel(application: Application) : AndroidViewModel(application) {

    private val pdfRepository = PdfRepository(application.applicationContext)

    private val _uiState = MutableStateFlow(NotesUiState())
    val uiState: StateFlow<NotesUiState> = _uiState.asStateFlow()

    private val undoStack = ArrayDeque<HistoryAction>()
    private val redoStack = ArrayDeque<HistoryAction>()

    fun updateDisplayTelemetry(activeHz: Float, maxHz: Float) {
        _uiState.update { it.copy(activeDisplayHz = activeHz, maxSupportedHz = maxHz) }
    }

    fun updateLiveFps(fps: Int) {
        _uiState.update { it.copy(liveFps = fps) }
    }

    fun openPdf(uri: Uri) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingPage = true, statusMessage = null) }
            runCatching {
                val count = pdfRepository.openPdf(uri)
                undoStack.clear()
                redoStack.clear()
                _uiState.update {
                    it.copy(
                        pdfUri = uri,
                        pageCount = count,
                        currentPageIndex = 0,
                        strokesByPage = emptyMap(),
                        canUndo = false,
                        canRedo = false
                    )
                }
                if (count > 0) loadPage(0)
            }.onFailure { err ->
                _uiState.update {
                    it.copy(isLoadingPage = false, statusMessage = "Failed to open PDF: ${err.message}")
                }
            }
        }
    }

    fun goToPage(index: Int) {
        val count = _uiState.value.pageCount
        if (index !in 0 until count) return
        loadPage(index)
    }

    private fun loadPage(index: Int) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingPage = true, currentPageIndex = index) }
            val bmp = pdfRepository.renderPage(index)
            _uiState.update { it.copy(currentPageBitmap = bmp, isLoadingPage = false) }
            // Prefetch next page in background for zero-lag turning
            if (index + 1 < _uiState.value.pageCount) {
                launch { pdfRepository.renderPage(index + 1) }
            }
        }
    }

    fun selectTool(tool: DrawingTool) {
        _uiState.update { it.copy(activeTool = tool) }
    }

    fun selectColor(colorInt: Int) {
        _uiState.update { state ->
            if (state.activeTool == DrawingTool.HIGHLIGHTER) {
                state.copy(highlighterColor = colorInt)
            } else {
                state.copy(penColor = colorInt)
            }
        }
    }

    fun updateStrokeWidth(ratio: Float) {
        _uiState.update { state ->
            if (state.activeTool == DrawingTool.HIGHLIGHTER) {
                state.copy(highlighterWidthRatio = ratio)
            } else {
                state.copy(penWidthRatio = ratio)
            }
        }
    }

    fun toggleStylusOnlyMode() {
        _uiState.update { it.copy(stylusOnlyMode = !it.stylusOnlyMode) }
    }

    fun addStroke(stroke: InkStroke) {
        val page = _uiState.value.currentPageIndex
        undoStack.addLast(HistoryAction.AddStroke(page, stroke))
        redoStack.clear()

        _uiState.update { state ->
            val updated = state.strokesByPage.toMutableMap()
            updated[page] = updated[page].orEmpty() + stroke
            state.copy(
                strokesByPage = updated,
                canUndo = undoStack.isNotEmpty(),
                canRedo = false
            )
        }
    }

    fun eraseStroke(strokeId: Long) {
        val page = _uiState.value.currentPageIndex
        val existing = _uiState.value.strokesByPage[page].orEmpty()
        val removed = existing.firstOrNull { it.id == strokeId } ?: return

        undoStack.addLast(HistoryAction.RemoveStroke(page, removed))
        redoStack.clear()

        _uiState.update { state ->
            val updated = state.strokesByPage.toMutableMap()
            updated[page] = updated[page].orEmpty().filterNot { it.id == strokeId }
            state.copy(
                strokesByPage = updated,
                canUndo = undoStack.isNotEmpty(),
                canRedo = false
            )
        }
    }

    fun undo() {
        val action = undoStack.removeLastOrNull() ?: return
        redoStack.addLast(action)

        _uiState.update { state ->
            val updated = state.strokesByPage.toMutableMap()
            when (action) {
                is HistoryAction.AddStroke -> {
                    updated[action.pageIndex] =
                        updated[action.pageIndex].orEmpty().filterNot { it.id == action.stroke.id }
                }
                is HistoryAction.RemoveStroke -> {
                    updated[action.pageIndex] =
                        updated[action.pageIndex].orEmpty() + action.stroke
                }
            }
            state.copy(
                strokesByPage = updated,
                canUndo = undoStack.isNotEmpty(),
                canRedo = redoStack.isNotEmpty()
            )
        }
    }

    fun redo() {
        val action = redoStack.removeLastOrNull() ?: return
        undoStack.addLast(action)

        _uiState.update { state ->
            val updated = state.strokesByPage.toMutableMap()
            when (action) {
                is HistoryAction.AddStroke -> {
                    updated[action.pageIndex] =
                        updated[action.pageIndex].orEmpty() + action.stroke
                }
                is HistoryAction.RemoveStroke -> {
                    updated[action.pageIndex] =
                        updated[action.pageIndex].orEmpty().filterNot { it.id == action.stroke.id }
                }
            }
            state.copy(
                strokesByPage = updated,
                canUndo = undoStack.isNotEmpty(),
                canRedo = redoStack.isNotEmpty()
            )
        }
    }

    fun exportPdf(outputUri: Uri) {
        viewModelScope.launch {
            _uiState.update { it.copy(statusMessage = "Exporting annotated PDF…") }
            val ok = pdfRepository.exportAnnotatedPdf(outputUri, _uiState.value.strokesByPage)
            _uiState.update {
                it.copy(
                    statusMessage = if (ok) "Saved annotated PDF successfully." else "Export failed."
                )
            }
        }
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    override fun onCleared() {
        pdfRepository.close()
        super.onCleared()
    }
}
