/*
 * Adapted from Auris (https://github.com/OreoMuncher45/Auris, GNU GPL v3).
 */
package com.music.bitchord.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.dsp.JamesDspFiles
import com.music.bitchord.dsp.JamesDspPrefs
import com.music.bitchord.dsp.JamesDspPresets
import com.music.bitchord.dsp.JamesDspSettings
import com.music.bitchord.playback.audio.JamesDspNative
import com.music.bitchord.ui.components.IosSlider
import com.music.bitchord.ui.components.IosSwitch
import com.music.bitchord.ui.screens.settings.DestructiveRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * One page of the JamesDSP control surface, a 1:1 port of RootlessJamesDSP's
 * pages by way of Auris.
 *
 * Every module the native engine exposes has its own page, in the reference
 * order, with the reference's ranges and preset tables. Each page is a route of
 * its own ([com.music.bitchord.ui.navigation.AppRoute.JamesDspModule]), so back
 * and the top bar behave as they do everywhere else in Settings.
 */
enum class JamesDspPage(val title: String, val subtitle: String) {
    OUTPUT("Output control", "Final limiter and level"),
    COMPANDER("Compander", "Multiband dynamics"),
    BASS("Dynamic bass boost", "Frequency-dependent low-end boost"),
    EQ("Multimodal equalizer", "15 bands, FIR or IIR"),
    GEQ("Graphic equalizer", "Arbitrary response curve"),
    PEQ("Parametric equalizer", "Biquad bands"),
    REVERB("Reverb", "Room and hall simulations"),
    STEREO("Stereo width", "Mid/side widening"),
    CROSSFEED("Crossfeed", "Headphone speaker simulation"),
    TUBE("Vacuum tube", "Harmonic saturation"),
    DDC("ViPER DDC", "Device correction profiles"),
    CONVOLVER("Convolver", "Impulse response convolution"),
    LIVEPROG("Liveprog", "EEL2 scripts"),
    PRESETS("Presets", "RootlessJamesDSP-compatible archives"),
    PROFILES("Device profiles", "Per-output preset switching"),
}

/**
 * JamesDSP's main page: the master switch and a row per module, opened from
 * Settings → Playback.
 *
 * The master switch and the module switches write to the `dsp_*` preferences
 * directly; [onOpen] pushes a module's own page.
 */
@Composable
fun JamesDspScreen(
    contentPadding: PaddingValues,
    onOpen: (JamesDspPage) -> Unit,
    modifier: Modifier = Modifier,
) {
    val settings by JamesDspPrefs.settings.collectAsStateWithLifecycle()
    val available = remember { JamesDspNative.available }
    var confirmReset by remember { mutableStateOf(false) }

    Column(
        modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(contentPadding),
    ) {
        SettingsPageTitle("JamesDSP")
        SettingsGroup(
            topSpacing = 0.dp,
            footer = if (available) {
                "Runs on Plonker's own playback stream. No root, no session capture, and no effect on other apps."
            } else {
                "JamesDSP is not available in this build."
            },
        ) {
            SettingsRow(
                title = "JamesDSP",
                subtitle = "Native audio engine by James Fung",
                enabled = available,
                trailing = {
                    IosSwitch(
                        checked = settings.enabled && available,
                        onCheckedChange = JamesDspPrefs::setEnabled,
                        enabled = available,
                    )
                },
                onClick = { JamesDspPrefs.setEnabled(!settings.enabled) },
            )
        }

        SettingsGroup(header = "Output") {
            SettingsRow(
                title = "Output control",
                subtitle = "Limiter, release and post gain",
                value = "${formatDb(settings.output.postGain)} dB",
                onClick = { onOpen(JamesDspPage.OUTPUT) },
            )
        }

        SettingsGroup(header = "Dynamics") {
            ModuleRow(
                title = "Compander",
                subtitle = "Multiband compression and expansion",
                checked = settings.compander.enabled,
                onCheckedChange = JamesDspPrefs::setCompanderEnabled,
                onClick = { onOpen(JamesDspPage.COMPANDER) },
            )
            RowDivider()
            ModuleRow(
                title = "Dynamic bass boost",
                subtitle = "Frequency-dependent low-end boost",
                checked = settings.bass.enabled,
                onCheckedChange = JamesDspPrefs::setBassEnabled,
                onClick = { onOpen(JamesDspPage.BASS) },
            )
        }

        SettingsGroup(header = "Equalizers") {
            ModuleRow(
                title = "Multimodal equalizer",
                subtitle = "15-band FIR/IIR with interpolated response",
                checked = settings.equalizer.enabled,
                onCheckedChange = JamesDspPrefs::setEqEnabled,
                onClick = { onOpen(JamesDspPage.EQ) },
            )
            RowDivider()
            ModuleRow(
                title = "Graphic equalizer",
                subtitle = "Arbitrary response curve",
                checked = settings.graphicEq.enabled,
                onCheckedChange = JamesDspPrefs::setGeqEnabled,
                onClick = { onOpen(JamesDspPage.GEQ) },
            )
            RowDivider()
            ModuleRow(
                title = "Parametric equalizer",
                subtitle = "Biquad bands with preamp",
                checked = settings.parametricEq.enabled,
                onCheckedChange = JamesDspPrefs::setPeqEnabled,
                onClick = { onOpen(JamesDspPage.PEQ) },
            )
        }

        SettingsGroup(header = "Space") {
            ModuleRow(
                title = "Reverb",
                subtitle = "Room and hall simulations",
                checked = settings.reverb.enabled,
                onCheckedChange = JamesDspPrefs::setReverbEnabled,
                onClick = { onOpen(JamesDspPage.REVERB) },
            )
            RowDivider()
            ModuleRow(
                title = "Stereo width",
                subtitle = "Mid/side widening",
                checked = settings.stereoWide.enabled,
                onCheckedChange = JamesDspPrefs::setStereoWideEnabled,
                onClick = { onOpen(JamesDspPage.STEREO) },
            )
            RowDivider()
            ModuleRow(
                title = "Crossfeed",
                subtitle = "Headphone speaker simulation",
                checked = settings.crossfeed.enabled,
                onCheckedChange = JamesDspPrefs::setCrossfeedEnabled,
                onClick = { onOpen(JamesDspPage.CROSSFEED) },
            )
        }

        SettingsGroup(header = "Colour") {
            ModuleRow(
                title = "Vacuum tube",
                subtitle = "Harmonic saturation",
                checked = settings.tube.enabled,
                onCheckedChange = JamesDspPrefs::setTubeEnabled,
                onClick = { onOpen(JamesDspPage.TUBE) },
            )
        }

        SettingsGroup(header = "Impulse and correction") {
            ModuleRow(
                title = "ViPER DDC",
                subtitle = "Device correction profiles",
                checked = settings.ddc.enabled,
                onCheckedChange = JamesDspPrefs::setDdcEnabled,
                onClick = { onOpen(JamesDspPage.DDC) },
            )
            RowDivider()
            ModuleRow(
                title = "Convolver",
                subtitle = "Impulse response convolution",
                checked = settings.convolver.enabled,
                onCheckedChange = JamesDspPrefs::setConvolverEnabled,
                onClick = { onOpen(JamesDspPage.CONVOLVER) },
            )
            RowDivider()
            ModuleRow(
                title = "Liveprog",
                subtitle = "EEL2 scripts with editable parameters",
                checked = settings.liveprog.enabled,
                onCheckedChange = JamesDspPrefs::setLiveprogEnabled,
                onClick = { onOpen(JamesDspPage.LIVEPROG) },
            )
        }

        SettingsGroup(header = "Presets and devices") {
            SettingsRow(
                title = "Presets",
                subtitle = "Save, import, export and share RootlessJamesDSP presets",
                onClick = { onOpen(JamesDspPage.PRESETS) },
            )
            RowDivider()
            SettingsRow(
                title = "Device profiles",
                subtitle = "Apply a preset when the output changes",
                onClick = { onOpen(JamesDspPage.PROFILES) },
            )
        }

        SettingsGroup(footer = "JamesDSP is by James Fung and GPL-licensed.") {
            DestructiveRow(label = "Reset all modules", onClick = { confirmReset = true })
        }
        Spacer(Modifier.height(32.dp))
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text("Reset JamesDSP?") },
            text = { Text("Every module goes back to RootlessJamesDSP's defaults. Saved presets stay.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        JamesDspPrefs.resetAll()
                        confirmReset = false
                    },
                ) { Text("Reset") }
            },
            dismissButton = {
                TextButton(onClick = { confirmReset = false }) { Text("Cancel") }
            },
        )
    }
}

/**
 * One JamesDSP module's page, pushed from [JamesDspScreen].
 *
 * The file pickers live here rather than on the main page: each library page
 * imports into its own folder, and the presets page reads and writes archives.
 */
@Composable
fun JamesDspPageScreen(
    page: JamesDspPage,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val settings by JamesDspPrefs.settings.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<String?>(null) }

    // The library this page imports into, if it has one.
    val importCategory = when (page) {
        JamesDspPage.DDC -> JamesDspFiles.DDC
        JamesDspPage.CONVOLVER -> JamesDspFiles.CONVOLVER
        JamesDspPage.LIVEPROG -> JamesDspFiles.LIVEPROG
        else -> null
    }
    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        val category = importCategory
        if (uri == null || category == null) return@rememberLauncherForActivityResult
        scope.launch {
            val file = withContext(Dispatchers.IO) {
                JamesDspFiles.importUri(context, uri, category)
            }
            if (file == null) {
                status = "Could not import that file"
                return@launch
            }
            val stored = JamesDspFiles.storedPath(context, file)
            when (category) {
                JamesDspFiles.DDC -> JamesDspPrefs.setDdcPath(stored)
                JamesDspFiles.LIVEPROG -> JamesDspPrefs.setLiveprogPath(stored)
                JamesDspFiles.CONVOLVER -> JamesDspPrefs.setConvolverPath(stored)
            }
            status = "Imported ${file.name}"
        }
    }

    val presetImportPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            status = withContext(Dispatchers.IO) {
                JamesDspPresets.import(context, uri).fold(
                    onSuccess = { "Imported preset ${it.name}" },
                    onFailure = { "Import failed: ${it.message ?: "unknown error"}" },
                )
            }
        }
    }

    val presetExportPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/x-tar"),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            status = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { output ->
                        JamesDspPresets.exportCurrent(context, output)
                    } ?: false
                }.fold(
                    onSuccess = { ok -> if (ok) "Preset exported" else "Export failed" },
                    onFailure = { "Export failed: ${it.message ?: "unknown error"}" },
                )
            }
        }
    }

    fun pick() {
        if (importCategory != null) filePicker.launch(arrayOf("*/*"))
    }

    Column(
        modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(contentPadding),
    ) {
        SettingsPageTitle(page.title)
        Text(
            text = page.subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 4.dp),
        )
        val message = status
        if (message != null && page != JamesDspPage.PRESETS) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
        }
        when (page) {
            JamesDspPage.OUTPUT -> OutputPage(settings.output)
            JamesDspPage.COMPANDER -> CompanderPage(settings.compander)
            JamesDspPage.BASS -> BassPage(settings.bass)
            JamesDspPage.EQ -> MultimodalEqPage(settings.equalizer)
            JamesDspPage.GEQ -> GraphicEqPage(settings.graphicEq)
            JamesDspPage.PEQ -> ParametricEqPage(settings.parametricEq)
            JamesDspPage.REVERB -> ReverbPage(settings.reverb)
            JamesDspPage.STEREO -> StereoPage(settings.stereoWide)
            JamesDspPage.CROSSFEED -> CrossfeedPage(settings.crossfeed)
            JamesDspPage.TUBE -> TubePage(settings.tube)
            JamesDspPage.DDC -> DdcPage(settings.ddc, onPick = ::pick)
            JamesDspPage.CONVOLVER -> ConvolverPage(settings.convolver, onPick = ::pick)
            JamesDspPage.LIVEPROG -> LiveprogPage(settings.liveprog, onPick = ::pick)
            JamesDspPage.PRESETS -> PresetsPage(
                status = status,
                onStatus = { status = it },
                onImport = {
                    presetImportPicker.launch(
                        arrayOf("application/x-tar", "application/octet-stream", "*/*"),
                    )
                },
                onExport = { presetExportPicker.launch("Plonker preset.tar") },
                onShare = { file ->
                    scope.launch {
                        status = withContext(Dispatchers.IO) {
                            sharePreset(context, file)
                        }
                    }
                },
            )
            JamesDspPage.PROFILES -> ProfilesPage()
        }
        Spacer(Modifier.height(32.dp))
    }
}

@Composable
private fun ModuleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    onClick: () -> Unit,
) {
    SettingsRow(
        title = title,
        subtitle = subtitle,
        onClick = onClick,
        trailing = {
            IosSwitch(
                checked = checked,
                onCheckedChange = onCheckedChange,
            )
        },
    )
}

/** A module's own on/off row, at the top of its page. */
@Composable
internal fun JdspToggleRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    SettingsRow(
        title = title,
        trailing = {
            IosSwitch(
                checked = checked,
                onCheckedChange = onCheckedChange,
            )
        },
        onClick = { onCheckedChange(!checked) },
    )
}

/** A labelled slider with its value on the right, the way Settings' own slider rows read. */
@Composable
internal fun JdspSlider(
    title: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    valueLabel: String,
    enabled: Boolean = true,
    steps: Int = 0,
    onFinished: (() -> Unit)? = null,
    onChange: (Float) -> Unit,
) {
    Column(
        modifier = Modifier
            .alpha(if (enabled) 1f else 0.45f)
            .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = valueLabel,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(4.dp))
        IosSlider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onChange,
            valueRange = range,
            steps = steps,
            enabled = enabled,
            onValueChangeFinished = onFinished,
            activeColor = MaterialTheme.colorScheme.primary,
            inactiveColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.16f),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

private fun sharePreset(context: android.content.Context, file: java.io.File): String {
    return runCatching {
        val dir = java.io.File(context.cacheDir, "shared/presets").apply { mkdirs() }
        val copy = java.io.File(dir, file.name)
        file.copyTo(copy, overwrite = true)
        val uri = androidx.core.content.FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            copy,
        )
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/x-tar"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, "Share preset"))
        "Sharing ${file.name}"
    }.getOrElse { "Could not share: ${it.message ?: "unknown error"}" }
}

internal fun formatDb(value: Float): String =
    if (value > 0f) String.format("+%.1f", value) else String.format("%.1f", value)
