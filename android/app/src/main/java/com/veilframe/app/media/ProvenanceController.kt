@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package com.veilframe.app.media

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.veilframe.app.R
import com.veilframe.app.databinding.LayoutProvenanceBinding
import com.veilframe.app.navigation.ToolWorkStateContract
import com.veilframe.app.storage.SafStorageManager
import com.veilframe.app.ui.compose.theme.VeilFrameExpressiveTheme
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class ProvenanceStatusTone { IDLE, WORKING, VERIFIED, FAILED }

private data class ProvenanceUiState(
    val fileName: String = "No file selected",
    val fileSizeLabel: String = "Select any file or archive to compute hash and verify signature",
    val sha256: String = "No artifact selected",
    val hasHash: Boolean = false,
    val isAuditing: Boolean = false,
    val manifestTitle: String = "No manifest audited",
    val manifestDetails: String = "Awaiting artifact inspection",
    val statusTone: ProvenanceStatusTone = ProvenanceStatusTone.IDLE,
    val statusTitle: String = "Awaiting Artifact",
    val statusDesc: String = "Select a file to perform cryptographic audit and signature verification",
)

/**
 * Controller orchestrating the Provenance & Verify workspace (Compose + M3 Expressive `1.5.0-beta02`):
 * - Streaming SHA-256 hash computation over user artifacts
 * - Ed25519 signature validation and manifest forensics
 * - Clipboard copy actions and honest integrity status display
 */
class ProvenanceController(
    private val activity: AppCompatActivity,
    private val binding: LayoutProvenanceBinding,
    private val safStorageManager: SafStorageManager,
    private val scope: CoroutineScope,
    private val onPickFileRequest: () -> Unit,
    private val onNavigateBack: () -> Unit,
) : ToolWorkStateContract {
    private var currentSha256: String = ""
    var currentSourceUri: Uri? = null
        private set
    private var auditJob: Job? = null
    private var generation = 0L
    private var uiState by mutableStateOf(ProvenanceUiState())

    override fun hasPickedMedia(): Boolean = currentSourceUri != null
    override fun hasUnsavedWork(): Boolean = false
    override val isProcessing: Boolean get() = auditJob?.isActive == true
    override fun discardAndReleaseAllResources() = reset()

    fun init() {
        binding.composeProvenance.apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                VeilFrameExpressiveTheme(context = activity) {
                    ProvenanceScreen(
                        state = uiState,
                        onNavigateBack = onNavigateBack,
                        onPickFile = onPickFileRequest,
                        onCopyHash = {
                            if (currentSha256.isNotEmpty()) {
                                val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                clipboard.setPrimaryClip(ClipData.newPlainText("SHA-256 Hash", currentSha256))
                                Toast.makeText(activity, "SHA-256 copied to clipboard", Toast.LENGTH_SHORT).show()
                            }
                        },
                    )
                }
            }
        }
        reset()
    }

    fun reset() {
        generation++
        auditJob?.cancel()
        auditJob = null
        currentSha256 = ""
        currentSourceUri = null
        uiState = ProvenanceUiState()
    }

    fun handleFileSelected(uri: Uri) {
        reset()
        val gen = generation
        currentSourceUri = uri
        val name = safStorageManager.getDisplayName(uri)
        val sizeBytes = safStorageManager.queryFileSize(uri)

        uiState = ProvenanceUiState(
            fileName = name,
            fileSizeLabel = "Size: ${safStorageManager.formatBytes(sizeBytes)} • Computing hash…",
            sha256 = "Computing SHA-256…",
            hasHash = false,
            isAuditing = true,
            manifestTitle = "Auditing manifest structure…",
            manifestDetails = "Scanning artifact headers for cryptographic envelope…",
            statusTone = ProvenanceStatusTone.WORKING,
            statusTitle = "Auditing Artifact",
            statusDesc = "Streaming SHA-256 digest and inspecting archive manifest.",
        )

        auditJob = scope.launch(Dispatchers.IO) {
            val hash = try {
                val stream = activity.contentResolver.openInputStream(uri)
                    ?: throw java.io.FileNotFoundException("Cannot open stream for URI: $uri")
                val digest = MessageDigest.getInstance("SHA-256")
                var totalBytesRead = 0L
                stream.use { s ->
                    val buffer = ByteArray(8192)
                    var read: Int
                    while (s.read(buffer).also { read = it } > 0) {
                        ensureActive()
                        digest.update(buffer, 0, read)
                        totalBytesRead += read
                    }
                }
                if (totalBytesRead == 0L) {
                    throw java.io.IOException("Artifact is empty (0 bytes read)")
                }
                digest.digest().joinToString("") { "%02x".format(it) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                "Error computing checksum: ${e.message}"
            }

            val isSuccess = !hash.startsWith("Error")
            val isVeilFrameArchive = name.endsWith(".vfp", ignoreCase = true) ||
                name.endsWith(".zip", ignoreCase = true) ||
                name.endsWith(".aibundle", ignoreCase = true)

            var manifestFound = false
            var manifestHasSignature = false
            var manifestSignatureValid: Boolean? = null
            var archiveInspectionError: String? = null

            if (isVeilFrameArchive && isSuccess) {
                try {
                    val input = activity.contentResolver.openInputStream(uri)
                        ?: throw java.io.IOException("Cannot reopen archive")
                    java.util.zip.ZipInputStream(input).use { zis ->
                        val buffer = ByteArray(8192)
                        var totalInflated = 0L
                        var entries = 0
                        while (true) {
                            ensureActive()
                            val entry = zis.nextEntry ?: break
                            if (++entries > 4096) throw java.io.IOException("Archive entry limit reached")
                            val isManifest = !entry.isDirectory && (
                                entry.name.equals("manifest.json", ignoreCase = true) ||
                                    entry.name.endsWith("/manifest.json", ignoreCase = true)
                                )
                            val manifest = if (isManifest) java.io.ByteArrayOutputStream() else null
                            while (true) {
                                ensureActive()
                                val read = zis.read(buffer)
                                if (read < 0) break
                                totalInflated += read
                                if (totalInflated > 32L * 1024 * 1024) {
                                    throw java.io.IOException("Archive inspection byte limit reached")
                                }
                                if (manifest != null) {
                                    if (manifest.size() + read > 1024 * 1024) {
                                        throw java.io.IOException("Manifest exceeds 1 MiB")
                                    }
                                    manifest.write(buffer, 0, read)
                                }
                            }
                            if (manifest != null) {
                                manifestFound = true
                                val json = org.json.JSONObject(manifest.toString("UTF-8"))
                                manifestHasSignature = json.optString("signature", "").isNotBlank()
                                if (manifestHasSignature) {
                                    manifestSignatureValid = com.veilframe.app.updates.AppUpdateManager.verifyManifestSignature(json)
                                }
                                break
                            }
                        }
                        if (entries == 0) throw java.io.IOException("No readable ZIP entries")
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    archiveInspectionError = e.message ?: "Archive inspection failed"
                }
            }

            withContext(Dispatchers.Main) {
                if (generation != gen || currentSourceUri != uri) return@withContext
                if (isSuccess) {
                    currentSha256 = hash
                    val (mTitle, mDetails, sTone, sTitle, sDesc) = when {
                        isVeilFrameArchive && archiveInspectionError != null -> ProvenanceSummary(
                            "Archive Inspection Incomplete",
                            archiveInspectionError,
                            ProvenanceStatusTone.FAILED,
                            "Bitstream SHA-256 Computed",
                            "SHA-256 digest computed across bitstream. Archive inspection hit an error.",
                        )
                        isVeilFrameArchive && manifestFound && manifestHasSignature && manifestSignatureValid == true -> ProvenanceSummary(
                            "Manifest Signature Valid (App-Pinned Key)",
                            "Manifest: manifest.json detected\nSignature: valid against VeilFrame's app-pinned update key.\nArchive payload, signer identity beyond that key and media authenticity are not verified.",
                            ProvenanceStatusTone.VERIFIED,
                            "Bitstream SHA-256 Computed",
                            "SHA-256 digest computed across bitstream. Copy hash to compare against trusted publisher checksum.",
                        )
                        isVeilFrameArchive && manifestFound && manifestHasSignature -> ProvenanceSummary(
                            "Manifest Signature Not Verified",
                            "Manifest: manifest.json detected\nSignature was not verified against the app-pinned key. The key or algorithm may be unsupported, or the signature invalid.",
                            ProvenanceStatusTone.FAILED,
                            "Signature Verification Failed",
                            "SHA-256 digest computed across bitstream. Signature did not verify against the app-pinned key.",
                        )
                        isVeilFrameArchive && manifestFound -> ProvenanceSummary(
                            "Unsigned Manifest Present",
                            "Archive contains manifest.json, but no digital signature field is present.\nStatus: Unsigned Package",
                            ProvenanceStatusTone.IDLE,
                            "Bitstream SHA-256 Computed",
                            "SHA-256 digest computed across bitstream. Copy hash to compare against trusted publisher checksum.",
                        )
                        isVeilFrameArchive -> ProvenanceSummary(
                            "Standard Archive (No Manifest)",
                            "Inspected archive entries: No manifest.json or cryptographic signature envelope found in archive.\nStatus: Unsigned Archive",
                            ProvenanceStatusTone.IDLE,
                            "Bitstream SHA-256 Computed",
                            "SHA-256 digest computed across bitstream. Copy hash to compare against trusted publisher checksum.",
                        )
                        else -> ProvenanceSummary(
                            "Standalone Artifact (Not Inspected for Signatures)",
                            "Only the file hash was computed. Embedded signatures or provenance formats were not inspected.\nCompare SHA-256 against a trusted publisher checksum.",
                            ProvenanceStatusTone.IDLE,
                            "Bitstream SHA-256 Computed",
                            "SHA-256 digest computed across bitstream. Copy hash to compare against trusted publisher checksum.",
                        )
                    }
                    uiState = ProvenanceUiState(
                        fileName = name,
                        fileSizeLabel = "Size: ${safStorageManager.formatBytes(sizeBytes)}",
                        sha256 = hash,
                        hasHash = true,
                        isAuditing = false,
                        manifestTitle = mTitle,
                        manifestDetails = mDetails,
                        statusTone = sTone,
                        statusTitle = sTitle,
                        statusDesc = sDesc,
                    )
                } else {
                    uiState = ProvenanceUiState(
                        fileName = name,
                        fileSizeLabel = "Size: ${safStorageManager.formatBytes(sizeBytes)}",
                        sha256 = hash,
                        hasHash = false,
                        isAuditing = false,
                        manifestTitle = "Audit Incomplete",
                        manifestDetails = "Cannot verify unreadable artifact",
                        statusTone = ProvenanceStatusTone.FAILED,
                        statusTitle = "Audit Failed",
                        statusDesc = hash,
                    )
                }
            }
        }
    }
}

private data class ProvenanceSummary(
    val manifestTitle: String,
    val manifestDetails: String,
    val statusTone: ProvenanceStatusTone,
    val statusTitle: String,
    val statusDesc: String,
)

@Composable
private fun ProvenanceScreen(
    state: ProvenanceUiState,
    onNavigateBack: () -> Unit,
    onPickFile: () -> Unit,
    onCopyHash: () -> Unit,
) {
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0, 0, 0, 0),
                title = {
                    Column {
                        Text(
                            text = "Provenance & Verify",
                            style = MaterialTheme.typography.titleLargeEmphasized,
                        )
                        Text(
                            text = "SHA-256 & manifest key audit",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack, shapes = IconButtonDefaults.shapes()) {
                        Icon(
                            painter = painterResource(R.drawable.ic_arrow_back),
                            contentDescription = "Back",
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
            )
        },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                Button(
                    onClick = onPickFile,
                    shapes = ButtonDefaults.shapesFor(ButtonDefaults.MediumContainerHeight),
                    contentPadding = ButtonDefaults.contentPaddingFor(
                        ButtonDefaults.MediumContainerHeight,
                        hasStartIcon = true,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp)
                        .heightIn(min = ButtonDefaults.MediumContainerHeight),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_file_pick),
                        contentDescription = null,
                        modifier = Modifier.size(ButtonDefaults.iconSizeFor(ButtonDefaults.MediumContainerHeight)),
                    )
                    Spacer(Modifier.size(ButtonDefaults.iconSpacingFor(ButtonDefaults.MediumContainerHeight)))
                    Text(
                        text = "Choose File to Audit",
                        style = ButtonDefaults.textStyleFor(ButtonDefaults.MediumContainerHeight),
                    )
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Expressive Hero Status Summary (single Cookie9Sided shape purely on decorative icon)
            val containerColor = when (state.statusTone) {
                ProvenanceStatusTone.VERIFIED -> MaterialTheme.colorScheme.primaryContainer
                ProvenanceStatusTone.FAILED -> MaterialTheme.colorScheme.errorContainer
                ProvenanceStatusTone.WORKING -> MaterialTheme.colorScheme.tertiaryContainer
                ProvenanceStatusTone.IDLE -> MaterialTheme.colorScheme.surfaceContainerLow
            }
            val contentColor = when (state.statusTone) {
                ProvenanceStatusTone.VERIFIED -> MaterialTheme.colorScheme.onPrimaryContainer
                ProvenanceStatusTone.FAILED -> MaterialTheme.colorScheme.onErrorContainer
                ProvenanceStatusTone.WORKING -> MaterialTheme.colorScheme.onTertiaryContainer
                ProvenanceStatusTone.IDLE -> MaterialTheme.colorScheme.onSurface
            }
            Surface(
                color = containerColor,
                contentColor = contentColor,
                shape = MaterialTheme.shapes.extraLargeIncreased,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .background(
                                color = contentColor.copy(alpha = 0.14f),
                                shape = MaterialShapes.Cookie9Sided.toShape(),
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (state.isAuditing) {
                            LoadingIndicator(
                                color = contentColor,
                                modifier = Modifier.size(28.dp),
                            )
                        } else {
                            Icon(
                                painter = painterResource(
                                    if (state.statusTone == ProvenanceStatusTone.VERIFIED) R.drawable.ic_check_circle
                                    else R.drawable.ic_info_outline,
                                ),
                                contentDescription = "Status",
                                tint = contentColor,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = state.statusTitle,
                            style = MaterialTheme.typography.titleMediumEmphasized,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = state.statusDesc,
                            style = MaterialTheme.typography.bodySmall,
                            color = contentColor.copy(alpha = 0.85f),
                        )
                    }
                }
            }

            // Artifact Metadata Section (no nested card inside card)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Selected Artifact",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = MaterialTheme.shapes.largeIncreased,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = state.fileName,
                            style = MaterialTheme.typography.titleMediumEmphasized,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = state.fileSizeLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            // SHA-256 Digest Section
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "SHA-256 Checksum",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    AnimatedVisibility(visible = state.hasHash) {
                        FilledTonalButton(
                            onClick = onCopyHash,
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.heightIn(min = 36.dp),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_action_copy),
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.size(6.dp))
                            Text("Copy")
                        }
                    }
                }
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = MaterialTheme.shapes.largeIncreased,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    SelectionContainer {
                        Text(
                            text = state.sha256,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }
            }

            // Manifest Audit Section
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Ed25519 Manifest Audit",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = MaterialTheme.shapes.largeIncreased,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = state.manifestTitle,
                            style = MaterialTheme.typography.titleSmallEmphasized,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                        Text(
                            text = state.manifestDetails,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
        }
    }
}
