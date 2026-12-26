package com.smoothnotes.pdf.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.smoothnotes.pdf.ink.LowLatencyInkView
import com.smoothnotes.pdf.model.DrawingTool
import com.smoothnotes.pdf.model.PalettePresets
import kotlin.math.roundToInt

@Composable
fun PdfNotesScreen(
    uiState: NotesUiState,
    onOpenPdfClick: () -> Unit,
    onExportPdfClick: () -> Unit,
    onSelectTool: (DrawingTool) -> Unit,
    onSelectColor: (Int) -> Unit,
    onStrokeWidthChange: (Float) -> Unit,
    onToggleStylusOnly: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onPrevPage: () -> Unit,
    onNextPage: () -> Unit,
    onStrokeCommitted: (com.smoothnotes.pdf.model.InkStroke) -> Unit,
    onStrokeErased: (Long) -> Unit,
    onDismissMessage: () -> Unit
) {
    var zoomScale by remember { mutableFloatStateOf(1f) }
    var panOffset by remember { mutableStateOf(Offset.Zero) }

    // Reset zoom when switching pages
    LaunchedEffect(uiState.currentPageIndex, uiState.pdfUri) {
        zoomScale = 1f
        panOffset = Offset.Zero
    }

    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(uiState.statusMessage) {
        uiState.statusMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            onDismissMessage()
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = Color(0xFFE5E7EB)
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            // Main PDF + Ultra-Low-Latency Front-Buffer Ink Workspace
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(uiState.activeTool, uiState.stylusOnlyMode) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val allowTransform =
                                uiState.activeTool == DrawingTool.PAN_ZOOM || uiState.stylusOnlyMode
                            if (allowTransform) {
                                zoomScale = (zoomScale * zoom).coerceIn(1f, 4f)
                                panOffset = if (zoomScale > 1f) panOffset + pan else Offset.Zero
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                val bitmap = uiState.currentPageBitmap
                if (bitmap == null) {
                    EmptyPdfPrompt(onOpenPdfClick = onOpenPdfClick)
                } else {
                    val pageAspect = bitmap.width.toFloat() / bitmap.height.toFloat().coerceAtLeast(1f)
                    Box(
                        modifier = Modifier
                            .padding(top = 84.dp, bottom = 72.dp, start = 20.dp, end = 20.dp)
                            .fillMaxHeight()
                            .aspectRatio(pageAspect)
                            .graphicsLayer(
                                scaleX = zoomScale,
                                scaleY = zoomScale,
                                translationX = panOffset.x,
                                translationY = panOffset.y
                            )
                            .shadow(10.dp, RoundedCornerShape(6.dp))
                            .background(Color.White)
                    ) {
                        // Layer 1: Stationary pre-rendered high-DPI PDF page
                        Image(
                            bitmap = bitmap.asImageBitmap(),
                            contentDescription = "PDF Page ${uiState.currentPageIndex + 1}",
                            contentScale = ContentScale.FillBounds,
                            modifier = Modifier.fillMaxSize()
                        )

                        // Layer 2: Hardware Front-Buffer Low-Latency Stylus Overlay
                        AndroidView(
                            factory = { ctx ->
                                LowLatencyInkView(ctx).apply {
                                    onStrokeCommitted = onStrokeCommitted
                                    onStrokeErased = onStrokeErased
                                }
                            },
                            update = { inkView ->
                                inkView.activeTool = uiState.activeTool
                                inkView.activeColor = uiState.activeColor
                                inkView.activePenWidthRatio = uiState.penWidthRatio
                                inkView.activeHighlighterWidthRatio = uiState.highlighterWidthRatio
                                inkView.stylusOnlyPalmRejection = uiState.stylusOnlyMode
                                inkView.targetRefreshRateHz = uiState.maxSupportedHz
                                inkView.onStrokeCommitted = onStrokeCommitted
                                inkView.onStrokeErased = onStrokeErased
                                inkView.setPageStrokes(uiState.currentPageStrokes)
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }

            // Top Floating Freenotes-Style Toolbar
            FloatingTopToolbar(
                uiState = uiState,
                onOpenPdfClick = onOpenPdfClick,
                onExportPdfClick = onExportPdfClick,
                onSelectTool = onSelectTool,
                onSelectColor = onSelectColor,
                onStrokeWidthChange = onStrokeWidthChange,
                onToggleStylusOnly = onToggleStylusOnly,
                onUndo = onUndo,
                onRedo = onRedo,
                onResetZoom = {
                    zoomScale = 1f
                    panOffset = Offset.Zero
                },
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 12.dp, start = 16.dp, end = 16.dp)
            )

            // Bottom Floating Page Navigator & Refresh-Rate Telemetry Badge
            if (uiState.pageCount > 0) {
                BottomPageBar(
                    currentPage = uiState.currentPageIndex + 1,
                    totalPages = uiState.pageCount,
                    onPrev = onPrevPage,
                    onNext = onNextPage,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 14.dp)
                )
            }
        }
    }
}

@Composable
private fun FloatingTopToolbar(
    uiState: NotesUiState,
    onOpenPdfClick: () -> Unit,
    onExportPdfClick: () -> Unit,
    onSelectTool: (DrawingTool) -> Unit,
    onSelectColor: (Int) -> Unit,
    onStrokeWidthChange: (Float) -> Unit,
    onToggleStylusOnly: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onResetZoom: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.shadow(8.dp, RoundedCornerShape(20.dp)),
        shape = RoundedCornerShape(20.dp),
        color = Color.White.copy(alpha = 0.96f)
    ) {
        Row(
            modifier = Modifier
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            IconButton(onClick = onOpenPdfClick) {
                Icon(Icons.Default.FolderOpen, contentDescription = "Open PDF")
            }
            IconButton(onClick = onExportPdfClick, enabled = uiState.pageCount > 0) {
                Icon(Icons.Default.SaveAlt, contentDescription = "Export Annotated PDF")
            }

            VerticalDivider(modifier = Modifier.height(24.dp))

            ToolChip(
                icon = Icons.Default.Edit,
                label = "Pen",
                selected = uiState.activeTool == DrawingTool.PEN,
                onClick = { onSelectTool(DrawingTool.PEN) }
            )
            ToolChip(
                icon = Icons.Default.BorderColor,
                label = "Highlight",
                selected = uiState.activeTool == DrawingTool.HIGHLIGHTER,
                onClick = { onSelectTool(DrawingTool.HIGHLIGHTER) }
            )
            ToolChip(
                icon = Icons.Default.AutoFixOff,
                label = "Eraser",
                selected = uiState.activeTool == DrawingTool.STROKE_ERASER,
                onClick = { onSelectTool(DrawingTool.STROKE_ERASER) }
            )
            ToolChip(
                icon = Icons.Default.PanTool,
                label = "Pan",
                selected = uiState.activeTool == DrawingTool.PAN_ZOOM,
                onClick = { onSelectTool(DrawingTool.PAN_ZOOM) }
            )

            VerticalDivider(modifier = Modifier.height(24.dp))

            // Color swatches matching active tool
            val palette = if (uiState.activeTool == DrawingTool.HIGHLIGHTER) {
                PalettePresets.highlighterColors
            } else {
                PalettePresets.penColors
            }
            palette.forEach { colorInt ->
                val selected = uiState.activeColor == colorInt
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(Color(colorInt))
                        .border(
                            width = if (selected) 3.dp else 1.dp,
                            color = if (selected) Color(0xFF111827) else Color.LightGray,
                            shape = CircleShape
                        )
                        .clickable { onSelectColor(colorInt) }
                )
            }

            // Stroke thickness slider
            if (uiState.activeTool == DrawingTool.PEN || uiState.activeTool == DrawingTool.HIGHLIGHTER) {
                val range = if (uiState.activeTool == DrawingTool.HIGHLIGHTER) {
                    0.012f..0.045f
                } else {
                    0.0015f..0.010f
                }
                val value = if (uiState.activeTool == DrawingTool.HIGHLIGHTER) {
                    uiState.highlighterWidthRatio
                } else {
                    uiState.penWidthRatio
                }
                Slider(
                    value = value,
                    onValueChange = onStrokeWidthChange,
                    valueRange = range,
                    modifier = Modifier.width(96.dp)
                )
            }

            VerticalDivider(modifier = Modifier.height(24.dp))

            // Palm Rejection (Stylus Only) toggle
            FilterChip(
                selected = uiState.stylusOnlyMode,
                onClick = onToggleStylusOnly,
                label = { Text("Stylus Only", fontSize = 12.sp) },
                leadingIcon = {
                    Icon(
                        Icons.Default.Draw,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                }
            )

            IconButton(onClick = onUndo, enabled = uiState.canUndo) {
                Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "Undo")
            }
            IconButton(onClick = onRedo, enabled = uiState.canRedo) {
                Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = "Redo")
            }
            IconButton(onClick = onResetZoom) {
                Icon(Icons.Default.CenterFocusStrong, contentDescription = "Reset Zoom")
            }

            // Live 120Hz Verification Pill
            val isHighHz = uiState.activeDisplayHz >= 90f
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = if (isHighHz) Color(0xFFDCFCE7) else Color(0xFFFEF3C7)
            ) {
                Text(
                    text = "${uiState.activeDisplayHz.roundToInt()}Hz | ${uiState.liveFps}fps",
                    color = if (isHighHz) Color(0xFF166534) else Color(0xFF92400E),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }
    }
}

@Composable
private fun ToolChip(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = if (selected) Color(0xFF1E3A8A) else Color.Transparent
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (selected) Color.White else Color(0xFF374151),
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = label,
                fontSize = 12.sp,
                color = if (selected) Color.White else Color(0xFF374151),
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
            )
        }
    }
}

@Composable
private fun BottomPageBar(
    currentPage: Int,
    totalPages: Int,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.shadow(6.dp, RoundedCornerShape(24.dp)),
        shape = RoundedCornerShape(24.dp),
        color = Color.White.copy(alpha = 0.96f)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onPrev, enabled = currentPage > 1) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Previous Page")
            }
            Text(
                text = "Page $currentPage / $totalPages",
                fontWeight = FontWeight.Medium,
                fontSize = 14.sp,
                modifier = Modifier.padding(horizontal = 8.dp)
            )
            IconButton(onClick = onNext, enabled = currentPage < totalPages) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Next Page")
            }
        }
    }
}

@Composable
private fun EmptyPdfPrompt(onOpenPdfClick: () -> Unit) {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        elevation = CardDefaults.cardElevation(defaultElevation = 4.dp)
    ) {
        Column(
            modifier = Modifier.padding(36.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Icon(
                imageVector = Icons.Default.PictureAsPdf,
                contentDescription = null,
                tint = Color(0xFF1D4ED8),
                modifier = Modifier.size(56.dp)
            )
            Text(
                text = "Open a PDF to start annotating",
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "Tuned for 120Hz Android tablets with front-buffer low-latency ink & stylus prediction.",
                fontSize = 14.sp,
                color = Color(0xFF6B7280)
            )
            Button(onClick = onOpenPdfClick) {
                Icon(Icons.Default.FolderOpen, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Select PDF File")
            }
        }
    }
}
