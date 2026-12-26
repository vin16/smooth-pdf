package com.smoothnotes.pdf

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.smoothnotes.pdf.display.LiveFpsMonitor
import com.smoothnotes.pdf.display.RefreshRateManager
import com.smoothnotes.pdf.ui.NotesViewModel
import com.smoothnotes.pdf.ui.PdfNotesScreen

class MainActivity : ComponentActivity() {

    private val viewModel: NotesViewModel by viewModels()
    private lateinit var fpsMonitor: LiveFpsMonitor

    private val openPdfLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            viewModel.openPdf(uri)
        }
    }

    private val exportPdfLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/pdf")
    ) { uri ->
        if (uri != null) {
            viewModel.exportPdf(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // Force the tablet out of 60Hz adaptive throttling into its highest supported Display.Mode
        val refreshInfo = RefreshRateManager.lockHighestRefreshRate(this)
        viewModel.updateDisplayTelemetry(refreshInfo.activeHz, refreshInfo.maxSupportedHz)

        fpsMonitor = LiveFpsMonitor { fps ->
            viewModel.updateLiveFps(fps)
        }

        // Handle PDFs opened directly from Files / Drive
        intent?.data?.let { incomingUri ->
            viewModel.openPdf(incomingUri)
        }

        setContent {
            MaterialTheme {
                val uiState by viewModel.uiState.collectAsState()
                PdfNotesScreen(
                    uiState = uiState,
                    onOpenPdfClick = { openPdfLauncher.launch(arrayOf("application/pdf")) },
                    onExportPdfClick = { exportPdfLauncher.launch("annotated_notes.pdf") },
                    onSelectTool = viewModel::selectTool,
                    onSelectColor = viewModel::selectColor,
                    onStrokeWidthChange = viewModel::updateStrokeWidth,
                    onToggleStylusOnly = viewModel::toggleStylusOnlyMode,
                    onUndo = viewModel::undo,
                    onRedo = viewModel::redo,
                    onPrevPage = { viewModel.goToPage(uiState.currentPageIndex - 1) },
                    onNextPage = { viewModel.goToPage(uiState.currentPageIndex + 1) },
                    onStrokeCommitted = viewModel::addStroke,
                    onStrokeErased = viewModel::eraseStroke,
                    onDismissMessage = viewModel::clearStatusMessage
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val info = RefreshRateManager.lockHighestRefreshRate(this)
        viewModel.updateDisplayTelemetry(info.activeHz, info.maxSupportedHz)
        fpsMonitor.start()
    }

    override fun onPause() {
        fpsMonitor.stop()
        super.onPause()
    }
}
