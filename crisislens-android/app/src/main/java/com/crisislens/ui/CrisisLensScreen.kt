package com.crisislens.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.activity.compose.BackHandler
import coil.compose.AsyncImage
import com.crisislens.AppSettings
import com.crisislens.engine.AnalysisResult
import com.crisislens.engine.LocationHelper
import com.crisislens.engine.ScanHistoryManager
import com.crisislens.engine.StandaloneEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

val DarkSurface = Color(0xFF121212)
val DarkSurfaceElevated = Color(0xFF1E1E1E)
val PrimaryAccent = Color(0xFF3DDC84)
val ErrorAccent = Color(0xFFFF5252)
val TextPrimary = Color(0xFFE0E0E0)
val TextSecondary = Color(0xFFA0A0A0)

val JsonKeyColor = Color(0xFF64B5F6)
val JsonStringColor = Color(0xFFAED581)
val JsonNumberColor = Color(0xFFFFB74D)

sealed class ModelStatus {
    object Valid : ModelStatus()
    data class Invalid(val reason: String) : ModelStatus()
}

sealed class PermissionStatus {
    object Granted : PermissionStatus()
    object Denied : PermissionStatus()
}

/**
 * Validates whether the given model path points to a usable .litertlm file.
 */
private fun validateModel(path: String): ModelStatus {
    if (path.isBlank()) {
        return ModelStatus.Invalid("No model selected")
    }
    val file = File(path)
    return when {
        !file.exists() -> ModelStatus.Invalid("Model file not found")
        !file.canRead() -> ModelStatus.Invalid("Model file is not readable")
        file.length() < 1_000_000_000L -> ModelStatus.Invalid("Selected file is too small to be a valid model")
        else -> ModelStatus.Valid
    }
}

/**
 * Returns a path to a local internal-storage copy of the model.
 * If the original path is already inside the app's filesDir, returns it as-is.
 * Otherwise copies the file (once) into filesDir/selected_model.litertlm for fast mmap access.
 * This dramatically improves inference speed compared to models on /sdcard or external storage.
 */
private suspend fun ensureFastModelCopy(
    context: android.content.Context,
    sourcePath: String,
    settings: AppSettings
): String = withContext(Dispatchers.IO) {
    val filesDir = context.filesDir
    val destFile = File(filesDir, "selected_model.litertlm")

    // If user already selected via Browse, or we previously copied it, use the fast internal copy.
    if (sourcePath == destFile.absolutePath && destFile.exists()) {
        return@withContext destFile.absolutePath
    }

    val sourceFile = File(sourcePath)
    if (!sourceFile.exists()) {
        return@withContext sourcePath // will fail later with a clear error
    }

    // If the source is already inside our internal storage, just use it.
    if (sourceFile.absolutePath.startsWith(filesDir.absolutePath)) {
        return@withContext sourcePath
    }

    // Otherwise, copy from external storage (/sdcard, Downloads, etc.) into fast internal storage.
    // Only copy if the destination doesn't exist or has a different size.
    if (!destFile.exists() || destFile.length() != sourceFile.length()) {
        sourceFile.inputStream().use { input ->
            FileOutputStream(destFile).use { output ->
                input.copyTo(output)
            }
        }
    }

    // Persist the fast internal path so future runs are fast automatically.
    settings.modelPath = destFile.absolutePath
    destFile.absolutePath
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CrisisLensApp(settings: AppSettings) {
    var imageUri by remember { mutableStateOf<Uri?>(null) }
    var isAnalyzing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<AnalysisResult?>(null) }
    var showSettings by remember { mutableStateOf(false) }
    var showHistory by remember { mutableStateOf(false) }
    var analysisJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var showExitConfirm by remember { mutableStateOf(false) }
    var gpsStatus by remember { mutableStateOf("GPS: acquiring...") }
    var currentLat by remember { mutableStateOf<Double?>(null) }
    var currentLng by remember { mutableStateOf<Double?>(null) }
    var showOnboarding by remember { mutableStateOf(!settings.hasSeenOnboarding) }
    var elapsedSeconds by remember { mutableStateOf(0) }
    var modelStatus by remember { mutableStateOf<ModelStatus>(ModelStatus.Invalid("Checking...")) }
    var gpsPermissionStatus by remember { mutableStateOf<PermissionStatus>(PermissionStatus.Denied) }
    var allFilesAccessStatus by remember { mutableStateOf<PermissionStatus>(PermissionStatus.Denied) }

    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val standaloneEngine = remember { StandaloneEngine() }

    fun refreshStatuses() {
        modelStatus = validateModel(settings.modelPath)

        val hasFineLocation = androidx.core.content.ContextCompat.checkSelfPermission(
            context, android.Manifest.permission.ACCESS_FINE_LOCATION
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        gpsPermissionStatus = if (hasFineLocation) PermissionStatus.Granted else PermissionStatus.Denied

        val hasAllFiles = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            android.os.Environment.isExternalStorageManager()
        } else {
            true // Pre-Android 11, WRITE_EXTERNAL_STORAGE was enough
        }
        allFilesAccessStatus = if (hasAllFiles) PermissionStatus.Granted else PermissionStatus.Denied
    }

    // Cancel any running analysis when the screen is disposed (app closed / activity destroyed)
    DisposableEffect(Unit) {
        onDispose {
            analysisJob?.cancel()
        }
    }

    // Global analysis timer that survives screen switches (History / Settings)
    LaunchedEffect(isAnalyzing) {
        if (isAnalyzing) {
            elapsedSeconds = 0
            while (isAnalyzing) {
                delay(1000)
                elapsedSeconds++
            }
        }
    }

    // Re-check model and permissions when returning from Settings or after onboarding
    LaunchedEffect(showSettings, showOnboarding) {
        if (!showSettings && !showOnboarding) {
            refreshStatuses()
        }
    }

    // Initial status check
    LaunchedEffect(Unit) {
        refreshStatuses()
    }

    // Try to acquire GPS immediately if permission was already granted previously
    LaunchedEffect(Unit) {
        val hasFineLocation = androidx.core.content.ContextCompat.checkSelfPermission(
            context, android.Manifest.permission.ACCESS_FINE_LOCATION
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED

        if (hasFineLocation && currentLat == null) {
            gpsStatus = "GPS: acquiring..."
            LocationHelper.getLocation(
                context,
                onResult = { lat, lng ->
                    currentLat = lat
                    currentLng = lng
                    gpsStatus = "GPS: ${"%.4f,%.4f".format(lat, lng)}"
                },
                onFail = { gpsStatus = "GPS: unavailable" }
            )
        }
    }

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val fineGranted = permissions[android.Manifest.permission.ACCESS_FINE_LOCATION] == true
        if (fineGranted) {
            gpsStatus = "GPS: acquiring..."
            LocationHelper.getLocation(
                context,
                onResult = { lat, lng ->
                    currentLat = lat
                    currentLng = lng
                    gpsStatus = "GPS: ${"%.4f,%.4f".format(lat, lng)}"
                },
                onFail = { gpsStatus = "GPS: unavailable" }
            )
        } else {
            gpsStatus = "GPS: permission denied"
        }
    }

    val manageStorageLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { }

    // Quick Camera declarations (must be before permission launcher that references them)
    var cameraImageUri by remember { mutableStateOf<Uri?>(null) }

    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { success ->
        if (success && cameraImageUri != null) {
            imageUri = cameraImageUri
            result = null
        }
    }

    // Camera permission launcher
    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            val photoFile = File(context.cacheDir, "camera_${System.currentTimeMillis()}.jpg")
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", photoFile)
            cameraImageUri = uri
            cameraLauncher.launch(uri)
        }
    }

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            imageUri = uri
            result = null
        }
    }

    Scaffold(
        containerColor = DarkSurface,
        topBar = {
            TopAppBar(
                title = { Text("CRISISLENS", letterSpacing = 2.sp, fontWeight = FontWeight.Bold) },
                actions = {
                     IconButton(onClick = { showHistory = true }) {
                         Icon(Icons.Filled.History, contentDescription = "History", tint = TextPrimary)
                     }
                     IconButton(onClick = { showSettings = true }) {
                         Icon(Icons.Filled.Settings, contentDescription = "Settings", tint = TextPrimary)
                     }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = DarkSurface,
                    titleContentColor = TextPrimary
                )
            )
        }
    ) { padding ->
        BackHandler(enabled = showSettings) {
            showSettings = false
        }

        // Warn before exiting if analysis is running
        BackHandler(enabled = isAnalyzing && !showSettings && !showHistory) {
            showExitConfirm = true
        }

        if (showExitConfirm) {
            val activity = LocalContext.current as? android.app.Activity
            AlertDialog(
                onDismissRequest = { showExitConfirm = false },
                title = { Text("Analysis in progress") },
                text = { Text("Closing the app now will cancel the current analysis.") },
                confirmButton = {
                    TextButton(onClick = {
                        analysisJob?.cancel()
                        showExitConfirm = false
                        activity?.finish()
                    }) {
                        Text("Exit anyway")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showExitConfirm = false }) {
                        Text("Stay")
                    }
                }
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Proactive status warnings (model + permissions)
            val showModelWarning = modelStatus !is ModelStatus.Valid
            val showGpsWarning = gpsPermissionStatus is PermissionStatus.Denied
            val showAllFilesWarning = allFilesAccessStatus is PermissionStatus.Denied

            if (showModelWarning || showGpsWarning || showAllFilesWarning) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp)
                        .clickable { showSettings = true },
                    colors = CardDefaults.cardColors(containerColor = ErrorAccent.copy(alpha = 0.15f))
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text("Setup required", color = ErrorAccent, fontWeight = FontWeight.Bold)
                        Spacer(modifier = Modifier.height(4.dp))
                        if (showModelWarning) {
                            val reason = (modelStatus as? ModelStatus.Invalid)?.reason ?: "Model issue"
                            Text("• Model: $reason", color = TextPrimary, fontSize = 13.sp)
                        }
                        if (showGpsWarning) {
                            Text("• Location permission needed for accurate GPS tagging", color = TextPrimary, fontSize = 13.sp)
                        }
                        if (showAllFilesWarning) {
                            Text("• All Files Access needed to read large models from Downloads", color = TextPrimary, fontSize = 13.sp)
                        }
                        Text("Tap here to open Settings", color = PrimaryAccent, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }

            if (showOnboarding) {
                OnboardingScreen(
                    onContinue = {
                        settings.hasSeenOnboarding = true
                        showOnboarding = false
                        locationPermissionLauncher.launch(
                            arrayOf(
                                android.Manifest.permission.ACCESS_FINE_LOCATION,
                                android.Manifest.permission.ACCESS_COARSE_LOCATION
                            )
                        )
                        val intent = android.content.Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
                        intent.data = android.net.Uri.parse("package:${context.packageName}")
                        manageStorageLauncher.launch(intent)
                    }
                )
            } else if (showHistory) {
                HistoryBottomSheet(
                    settings = settings,
                    onDismiss = { showHistory = false }
                )
            } else if (showSettings) {
                SettingsPanel(settings) { showSettings = false }
            } else {
                MainContent(
                    imageUri = imageUri,
                    isAnalyzing = isAnalyzing,
                    result = result,
                    gpsStatus = gpsStatus,
                    elapsedSeconds = elapsedSeconds,
                    isModelValid = modelStatus is ModelStatus.Valid,
                    onPickImage = { imagePicker.launch("image/*") },
                     onQuickCamera = {
                         val hasCameraPermission = androidx.core.content.ContextCompat.checkSelfPermission(
                             context, android.Manifest.permission.CAMERA
                         ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                         if (hasCameraPermission) {
                             val photoFile = File(context.cacheDir, "camera_${System.currentTimeMillis()}.jpg")
                             val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", photoFile)
                             cameraImageUri = uri
                             cameraLauncher.launch(uri)
                         } else {
                             cameraPermissionLauncher.launch(android.Manifest.permission.CAMERA)
                         }
                     },
                     onAnalyze = {
                         imageUri?.let { uri ->
                             isAnalyzing = true
                             result = null
                             analysisJob?.cancel()
                             analysisJob = coroutineScope.launch {
                                 try {
                                     if (currentLat == null && gpsStatus.contains("acquiring", ignoreCase = true)) {
                                         locationPermissionLauncher.launch(
                                             arrayOf(
                                                 android.Manifest.permission.ACCESS_FINE_LOCATION,
                                                 android.Manifest.permission.ACCESS_COARSE_LOCATION
                                             )
                                         )
                                     }
                                     if (currentLat == null || currentLng == null) {
                                         gpsStatus = "GPS: acquiring..."
                                         LocationHelper.getLocation(
                                             context,
                                             onResult = { lat, lng ->
                                                 currentLat = lat
                                                 currentLng = lng
                                                 gpsStatus = "GPS: ${"%.4f,%.4f".format(lat, lng)}"
                                             },
                                             onFail = { gpsStatus = "GPS: unavailable" }
                                         )
                                     }

                                      val rawModelPath = settings.modelPath
                                      if (rawModelPath.isEmpty()) {
                                          result = AnalysisResult.Error("No model path configured in settings.")
                                      } else {
                                          // Ensure we always use a fast internal copy for best inference performance
                                          // (models on /sdcard or external storage have poor mmap characteristics).
                                          val modelPath = ensureFastModelCopy(context, rawModelPath, settings)
                                          val analysisResult = standaloneEngine.analyzeImage(
                                              context = context,
                                              imageUri = uri,
                                              modelPath = modelPath,
                                              lat = currentLat,
                                              lng = currentLng
                                          )
                                         if (analysisResult is AnalysisResult.Success) {
                                             ScanHistoryManager.saveScan(
                                                 settings,
                                                 com.crisislens.engine.ScanRecord(
                                                     timestamp = System.currentTimeMillis(),
                                                     payload = analysisResult.payload,
                                                     bytes = analysisResult.bytes
                                                 )
                                             )
                                         }
                                         result = analysisResult
                                     }
                                 } catch (e: kotlinx.coroutines.CancellationException) {
                                     // User left the screen or closed the app during inference
                                     result = AnalysisResult.Error("Analysis cancelled")
                                 } finally {
                                     isAnalyzing = false
                                 }
                             }
                         }
                     },
                     onReset = {
                         analysisJob?.cancel()
                         imageUri = null
                         result = null
                     }
                )
            }
        }
    }
}

@Composable
fun OnboardingScreen(onContinue: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            "Welcome to CrisisLens",
            style = MaterialTheme.typography.headlineMedium,
            color = TextPrimary,
            fontWeight = FontWeight.Bold
        )
        Spacer(modifier = Modifier.height(24.dp))
        Text(
            "CrisisLens runs 100% offline using Gemma 4 on your device. It needs two permissions:",
            color = TextSecondary,
            fontSize = 14.sp
        )
        Spacer(modifier = Modifier.height(16.dp))

        Column(modifier = Modifier.fillMaxWidth()) {
            Text("📍 Location Access", color = PrimaryAccent, fontWeight = FontWeight.Medium)
            Text("Used to embed precise GPS coordinates into every emergency report.", color = TextSecondary, fontSize = 12.sp)
            Spacer(modifier = Modifier.height(12.dp))
            Text("📁 All Files Access", color = PrimaryAccent, fontWeight = FontWeight.Medium)
            Text("Required to read the Gemma 4 model file (.litertlm) you downloaded.", color = TextSecondary, fontSize = 12.sp)
        }

        Spacer(modifier = Modifier.height(32.dp))
        Button(
            onClick = onContinue,
            modifier = Modifier.fillMaxWidth().height(56.dp),
            shape = RoundedCornerShape(8.dp),
            colors = ButtonDefaults.buttonColors(containerColor = PrimaryAccent, contentColor = DarkSurface)
        ) {
            Text("Grant Permissions & Continue", fontWeight = FontWeight.Bold, fontSize = 16.sp)
        }
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            "You can change permissions anytime in Android Settings.",
            color = TextSecondary,
            fontSize = 11.sp
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun HistoryBottomSheet(settings: AppSettings, onDismiss: () -> Unit) {
    var history by remember { mutableStateOf(ScanHistoryManager.loadHistory(settings)) }
    val clipboardManager = LocalClipboardManager.current
    val context = LocalContext.current

    var itemToDelete by remember { mutableStateOf<Int?>(null) }
    var showClearAllConfirm by remember { mutableStateOf(false) }

    // Delete confirmation dialog
    if (itemToDelete != null) {
        AlertDialog(
            onDismissRequest = { itemToDelete = null },
            icon = { Icon(Icons.Filled.DeleteOutline, contentDescription = null, tint = ErrorAccent) },
            title = { Text("Delete entry?", color = TextPrimary) },
            text = {
                val record = history.getOrNull(itemToDelete!!)
                Text(
                    record?.let {
                        "Remove scan from ${formatHistoryDate(it.timestamp)} (${it.bytes} B). This cannot be undone."
                    } ?: "Remove this scan entry? This cannot be undone.",
                    color = TextSecondary
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    itemToDelete?.let { index ->
                        val newHistory = history.toMutableList().apply { removeAt(index) }
                        history = newHistory
                        val jsonArray = org.json.JSONArray()
                        newHistory.forEach { jsonArray.put(it.toJson()) }
                        settings.scanHistoryJson = jsonArray.toString()
                    }
                    itemToDelete = null
                }) {
                    Text("Delete", color = ErrorAccent)
                }
            },
            dismissButton = {
                TextButton(onClick = { itemToDelete = null }) {
                    Text("Cancel")
                }
            },
            containerColor = DarkSurfaceElevated
        )
    }

    // Clear all confirmation dialog
    if (showClearAllConfirm) {
        AlertDialog(
            onDismissRequest = { showClearAllConfirm = false },
            icon = { Icon(Icons.Filled.DeleteOutline, contentDescription = null, tint = ErrorAccent) },
            title = { Text("Clear all history?", color = TextPrimary) },
            text = {
                Text(
                    "You have ${history.size} scan${if (history.size == 1) "" else "s"}. This action cannot be undone.",
                    color = TextSecondary
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    history = emptyList()
                    ScanHistoryManager.clearHistory(settings)
                    showClearAllConfirm = false
                }) {
                    Text("Clear all", color = ErrorAccent)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearAllConfirm = false }) {
                    Text("Cancel")
                }
            },
            containerColor = DarkSurfaceElevated
        )
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = DarkSurface,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        "Scan History",
                        style = MaterialTheme.typography.headlineSmall,
                        color = TextPrimary,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        "${history.size} saved scan${if (history.size == 1) "" else "s"}",
                        color = TextSecondary,
                        fontSize = 13.sp
                    )
                }

                Row {
                    if (history.isNotEmpty()) {
                        IconButton(onClick = { showClearAllConfirm = true }) {
                            Icon(
                                Icons.Filled.DeleteOutline,
                                contentDescription = "Clear all",
                                tint = ErrorAccent.copy(alpha = 0.8f)
                            )
                        }
                        IconButton(onClick = {
                            val exportJson = buildHistoryExport(history)
                            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_SUBJECT, "CrisisLens Scan History")
                                putExtra(Intent.EXTRA_TEXT, exportJson)
                            }
                            context.startActivity(Intent.createChooser(shareIntent, "Export History"))
                        }) {
                            Icon(
                                Icons.Filled.Share,
                                contentDescription = "Export",
                                tint = PrimaryAccent
                            )
                        }
                    }
                }
            }

            HorizontalDivider(
                modifier = Modifier.padding(vertical = 12.dp),
                color = TextSecondary.copy(alpha = 0.15f)
            )

            if (history.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 48.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            Icons.Filled.History,
                            contentDescription = null,
                            modifier = Modifier.size(48.dp),
                            tint = TextSecondary.copy(alpha = 0.3f)
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            "No scans yet",
                            color = TextSecondary,
                            fontWeight = FontWeight.Medium,
                            fontSize = 15.sp
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            "Analyze a scene to start building history.",
                            color = TextSecondary.copy(alpha = 0.7f),
                            fontSize = 13.sp
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    itemsIndexed(history, key = { _, item -> item.timestamp }) { index, record ->
                        HistoryItemCard(
                            record = record,
                            onCopy = { clipboardManager.setText(AnnotatedString(record.payload)) },
                            onDelete = { itemToDelete = index },
                            onShare = {
                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_SUBJECT, "CrisisLens Scan")
                                    putExtra(Intent.EXTRA_TEXT, record.payload)
                                }
                                context.startActivity(Intent.createChooser(shareIntent, "Share Scan"))
                            }
                        )
                    }
                    item { Spacer(modifier = Modifier.height(24.dp)) }
                }
            }
        }
    }
}

@Composable
private fun HistoryItemCard(
    record: com.crisislens.engine.ScanRecord,
    onCopy: () -> Unit,
    onDelete: () -> Unit,
    onShare: () -> Unit
) {
    val dateStr = formatHistoryDate(record.timestamp)
    val timeStr = formatHistoryTime(record.timestamp)

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = DarkSurfaceElevated),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(PrimaryAccent.copy(alpha = 0.12f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "${record.bytes}",
                            color = PrimaryAccent,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(dateStr, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text(timeStr, color = TextSecondary, fontSize = 12.sp)
                    }
                }

                var menuExpanded by remember { mutableStateOf(false) }
                Box {
                    IconButton(onClick = { menuExpanded = true }, modifier = Modifier.size(32.dp)) {
                        Icon(
                            Icons.Filled.MoreVert,
                            contentDescription = "More actions",
                            tint = TextSecondary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                        modifier = Modifier.background(DarkSurfaceElevated, RoundedCornerShape(10.dp))
                    ) {
                        DropdownMenuItem(
                            text = { Text("Copy payload", fontSize = 14.sp) },
                            leadingIcon = {
                                Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                            },
                            onClick = { menuExpanded = false; onCopy() }
                        )
                        DropdownMenuItem(
                            text = { Text("Share", fontSize = 14.sp) },
                            leadingIcon = {
                                Icon(Icons.Filled.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                            },
                            onClick = { menuExpanded = false; onShare() }
                        )
                        HorizontalDivider(color = TextSecondary.copy(alpha = 0.15f))
                        DropdownMenuItem(
                            text = { Text("Delete", color = ErrorAccent, fontSize = 14.sp) },
                            leadingIcon = {
                                Icon(Icons.Filled.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp), tint = ErrorAccent)
                            },
                            onClick = { menuExpanded = false; onDelete() }
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            Surface(
                color = Color.Black.copy(alpha = 0.25f),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = record.payload,
                    color = TextPrimary,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    modifier = Modifier.padding(12.dp),
                    maxLines = 4
                )
            }
        }
    }
}

private fun formatHistoryDate(timestamp: Long): String {
    return java.text.SimpleDateFormat("MMM dd, yyyy", java.util.Locale.getDefault())
        .format(java.util.Date(timestamp))
}

private fun formatHistoryTime(timestamp: Long): String {
    return java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
        .format(java.util.Date(timestamp))
}

private fun buildHistoryExport(history: List<com.crisislens.engine.ScanRecord>): String {
    return history.joinToString(separator = "\n\n---\n\n") { record ->
        val date = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault())
            .format(java.util.Date(record.timestamp))
        "[$date] ${record.bytes} bytes\n${record.payload}"
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsPanel(settings: AppSettings, onClose: () -> Unit) {
    var modelPath by remember { mutableStateOf(settings.modelPath) }
    var testResult by remember { mutableStateOf<String?>(null) }

    val context = LocalContext.current

    var isCopyingModel by remember { mutableStateOf(false) }
    val panelCoroutineScope = rememberCoroutineScope()

    val docPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            isCopyingModel = true
            testResult = "Copying model (this may take 30–90 seconds)..."

            panelCoroutineScope.launch {
                val destFile = File(context.filesDir, "selected_model.litertlm")
                try {
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            FileOutputStream(destFile).use { output ->
                                input.copyTo(output)
                            }
                        }
                    }
                    modelPath = destFile.absolutePath
                    settings.modelPath = destFile.absolutePath
                    testResult = "✓ Model copied successfully (${destFile.length() / 1024 / 1024} MB)"
                } catch (e: Exception) {
                    testResult = "✗ Failed to copy model: ${e.message}"
                }
                isCopyingModel = false
            }
        }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Text("Configuration", style = MaterialTheme.typography.titleLarge, color = TextPrimary, fontWeight = FontWeight.SemiBold)
        Spacer(modifier = Modifier.height(24.dp))

        Column(modifier = Modifier.fillMaxWidth()) {
            Text("Model Path (.litertlm)", color = TextPrimary, fontWeight = FontWeight.Medium, fontSize = 14.sp)
            Spacer(modifier = Modifier.height(8.dp))

            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = modelPath,
                    onValueChange = {
                        modelPath = it
                        settings.modelPath = it
                        testResult = null
                    },
                    label = { Text("Absolute path or use Browse", color = TextSecondary, fontSize = 11.sp) },
                    placeholder = { Text("/sdcard/Download/gemma-4-E2B-it.litertlm", fontSize = 11.sp) },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = PrimaryAccent,
                        unfocusedBorderColor = TextSecondary,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary
                    ),
                    modifier = Modifier.weight(1f),
                    singleLine = true
                )
                Spacer(modifier = Modifier.width(8.dp))
                Button(
                    onClick = { docPicker.launch(arrayOf("application/octet-stream", "*/*")) },
                    enabled = !isCopyingModel,
                    colors = ButtonDefaults.buttonColors(containerColor = DarkSurfaceElevated, contentColor = TextPrimary)
                ) {
                    Text(if (isCopyingModel) "Copying..." else "Browse", fontSize = 12.sp)
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Button(
                onClick = {
                    val file = File(modelPath)
                    testResult = if (file.exists() && file.canRead()) {
                        "✓ File found (${file.length() / 1024 / 1024} MB)"
                    } else {
                        "✗ File not found or not readable"
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = DarkSurfaceElevated, contentColor = TextPrimary)
            ) {
                Text("Test Model Path", fontWeight = FontWeight.Medium)
            }

            testResult?.let { msg ->
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    msg,
                    color = if (msg.startsWith("✓")) PrimaryAccent else ErrorAccent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(DarkSurfaceElevated)
                    .padding(12.dp)
            ) {
                Text("Which model should I download?", color = PrimaryAccent, fontWeight = FontWeight.Medium, fontSize = 13.sp)
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    "Recommended: gemma-4-E2B-it.litertlm (2.59 GB)\n" +
                    "Download from: huggingface.co/litert-community\n\n" +
                    "Avoid files ending in -web, -intel, or -qualcomm unless you have that exact hardware.",
                    color = TextSecondary,
                    fontSize = 11.sp
                )
            }
        }

        Spacer(modifier = Modifier.height(32.dp))
        Button(
            onClick = onClose,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = PrimaryAccent, contentColor = DarkSurface)
        ) {
            Text("Done", fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
fun ColumnScope.MainContent(
    imageUri: Uri?,
    isAnalyzing: Boolean,
    result: AnalysisResult?,
    gpsStatus: String,
    elapsedSeconds: Int,
    isModelValid: Boolean,
    onPickImage: () -> Unit,
    onQuickCamera: () -> Unit,
    onAnalyze: () -> Unit,
    onReset: () -> Unit
) {
    val clipboardManager = LocalClipboardManager.current

    if (imageUri == null) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(vertical = 32.dp)
                .clickable { onPickImage() },
            contentAlignment = Alignment.Center
        ) {
            androidx.compose.foundation.Canvas(modifier = Modifier.fillMaxSize()) {
                val stroke = Stroke(
                    width = 4f,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(20f, 20f), 0f)
                )
                drawRoundRect(color = TextSecondary.copy(alpha = 0.5f), style = stroke, cornerRadius = androidx.compose.ui.geometry.CornerRadius(32f))
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Filled.AddPhotoAlternate, contentDescription = null, modifier = Modifier.size(64.dp), tint = TextSecondary)
                Spacer(modifier = Modifier.height(16.dp))
                Text("Capture or select disaster scene", color = TextSecondary, fontWeight = FontWeight.Medium)
                Spacer(modifier = Modifier.height(20.dp))

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = { onPickImage() },
                        modifier = Modifier.widthIn(max = 260.dp).fillMaxWidth().height(44.dp),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Icon(Icons.Filled.AddPhotoAlternate, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Gallery", fontWeight = FontWeight.Medium)
                    }
                    Button(
                        onClick = onQuickCamera,
                        modifier = Modifier.widthIn(max = 260.dp).fillMaxWidth().height(44.dp),
                        shape = RoundedCornerShape(8.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = PrimaryAccent, contentColor = DarkSurface)
                    ) {
                        Icon(Icons.Filled.PhotoCamera, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Camera", fontWeight = FontWeight.Bold)
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.LocationOn, contentDescription = null, modifier = Modifier.size(14.dp), tint = TextSecondary)
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(gpsStatus, color = TextSecondary, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                }
            }
        }
    } else {
        AsyncImage(
            model = imageUri,
            contentDescription = "Selected Scene",
            modifier = Modifier
                .fillMaxWidth()
                .height(280.dp)
                .clip(RoundedCornerShape(12.dp)),
            contentScale = ContentScale.Crop
        )

        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Filled.LocationOn, contentDescription = null, modifier = Modifier.size(14.dp), tint = PrimaryAccent)
            Spacer(modifier = Modifier.width(4.dp))
            Text(gpsStatus, color = TextSecondary, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
        }

        Spacer(modifier = Modifier.height(16.dp))

        if (isAnalyzing) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(2.dp),
                    color = PrimaryAccent,
                    trackColor = DarkSurfaceElevated
                )
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = "Analyzing scene... ${elapsedSeconds}s",
                    color = TextSecondary,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 14.sp
                )
            }
        } else if (result == null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedButton(
                    onClick = onReset,
                    modifier = Modifier.weight(1f).height(52.dp),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Retake", fontWeight = FontWeight.Medium)
                }
                Button(
                    onClick = onAnalyze,
                    enabled = isModelValid,
                    modifier = Modifier.weight(1f).height(52.dp),
                    shape = RoundedCornerShape(8.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = PrimaryAccent, contentColor = DarkSurface)
                ) {
                    Text("Analyze on Device", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                }
            }
        }

        result?.let { res ->
            when (res) {
                is AnalysisResult.Success -> {
                    val isPayloadValid = res.bytes <= 200

                    // Extract confidence for color coding
                    val confColor = try {
                        val conf = res.payload.substringAfter("\"conf\":\"").substringBefore("\"")
                        when (conf.lowercase()) {
                            "high" -> Color(0xFF4CAF50)      // Green
                            "med" -> Color(0xFFFFB74D)       // Orange
                            "low" -> Color(0xFFE57373)       // Red
                            else -> DarkSurfaceElevated
                        }
                    } catch (e: Exception) {
                        DarkSurfaceElevated
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color.Black)
                                .border(2.dp, confColor, RoundedCornerShape(8.dp))
                                .padding(16.dp)
                        ) {
                            Column {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("PAYLOAD", color = TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(if (isPayloadValid) PrimaryAccent.copy(alpha=0.2f) else ErrorAccent.copy(alpha=0.2f))
                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                    ) {
                                        Text(
                                            "${res.bytes} / 200 B",
                                            color = if (isPayloadValid) PrimaryAccent else ErrorAccent,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.height(12.dp))
                                Text(
                                    text = buildSyntaxHighlightedJson(res.payload),
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 13.sp,
                                    lineHeight = 20.sp
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(16.dp))

                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            OutlinedButton(
                                onClick = onReset,
                                modifier = Modifier.weight(1f).height(50.dp),
                                shape = RoundedCornerShape(8.dp),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = TextPrimary),
                                border = androidx.compose.foundation.BorderStroke(1.dp, TextSecondary)
                            ) {
                                Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("New Scan")
                            }
                            Spacer(modifier = Modifier.width(16.dp))
                            Button(
                                onClick = { clipboardManager.setText(AnnotatedString(res.payload)) },
                                modifier = Modifier.weight(1f).height(50.dp),
                                shape = RoundedCornerShape(8.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = PrimaryAccent, contentColor = DarkSurface)
                            ) {
                                Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Copy", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
                is AnalysisResult.Error -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(ErrorAccent.copy(alpha = 0.1f))
                            .border(1.dp, ErrorAccent.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                            .padding(16.dp)
                    ) {
                        Text("ERROR", color = ErrorAccent, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(res.message, color = TextPrimary, fontSize = 14.sp)
                    }
                    Spacer(modifier = Modifier.height(16.dp))
                    Button(
                        onClick = onReset,
                        modifier = Modifier.fillMaxWidth().height(56.dp),
                        shape = RoundedCornerShape(8.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = DarkSurfaceElevated, contentColor = TextPrimary)
                    ) {
                        Text("Try Again")
                    }
                }
            }
        }
    }
}

fun buildSyntaxHighlightedJson(json: String): AnnotatedString {
    return buildAnnotatedString {
        var inString = false
        var isKey = false
        var currentToken = StringBuilder()

        for (i in json.indices) {
            val char = json[i]

            if (char == '"') {
                inString = !inString
                if (inString) {
                    isKey = false
                    for (j in i + 1 until json.length) {
                        if (json[j] == '"') {
                            var k = j + 1
                            while (k < json.length && json[k].isWhitespace()) k++
                            if (k < json.length && json[k] == ':') {
                                isKey = true
                            }
                            break
                        }
                    }
                    withStyle(style = SpanStyle(color = if (isKey) JsonKeyColor else JsonStringColor)) {
                        append(char)
                    }
                } else {
                    withStyle(style = SpanStyle(color = if (isKey) JsonKeyColor else JsonStringColor)) {
                        append(char)
                    }
                }
            } else if (inString) {
                withStyle(style = SpanStyle(color = if (isKey) JsonKeyColor else JsonStringColor)) {
                    append(char)
                }
            } else if (char.isDigit() || char == '.') {
                withStyle(style = SpanStyle(color = JsonNumberColor)) {
                    append(char)
                }
            } else {
                withStyle(style = SpanStyle(color = TextPrimary)) {
                    append(char)
                }
            }
        }
    }
}
