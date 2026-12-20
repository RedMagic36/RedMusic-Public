package com.music.bitchord.ui.screens

import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.autoeq.AutoEq
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.EqualizerMode
import com.music.bitchord.ui.haptics.Haptic
import com.music.bitchord.ui.haptics.rememberHaptics
import com.music.bitchord.ui.icons.SfIcons
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Find a headphone in AutoEQ's measurements and put its correction on the
 * manual tab's bands, opened from the Equalizer's Headphones row.
 *
 * The list downloads the first time this page opens (see [AutoEq.models]) and
 * nothing is fetched before that. A pick turns the equaliser on, moves it to
 * the manual tab — where the bands live — applies the fitted curve and leaves
 * the page through [onApplied].
 */
@Composable
fun AutoEqPage(
    onApplied: () -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()
    val focusManager = LocalFocusManager.current
    val current by AppSettings.equalizerHeadphone.collectAsStateWithLifecycle()

    var query by rememberSaveable { mutableStateOf("") }
    var models by remember { mutableStateOf(AutoEq.cachedModels) }
    var loadFailed by remember { mutableStateOf(false) }
    var loadAttempt by remember { mutableIntStateOf(0) }
    var applying by remember { mutableStateOf<AutoEq.Model?>(null) }

    LaunchedEffect(loadAttempt) {
        if (models != null) return@LaunchedEffect
        loadFailed = false
        models = try {
            AutoEq.models(context.cacheDir)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            loadFailed = true
            null
        }
    }

    val results = remember(models, query) { models?.let { AutoEq.search(it, query) }.orEmpty() }

    fun apply(model: AutoEq.Model) {
        if (applying != null) return
        applying = model
        focusManager.clearFocus()
        scope.launch {
            val bands = try {
                AutoEq.bandsFor(model)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            applying = null
            if (bands == null) {
                Toast.makeText(context, R.string.autoeq_apply_failed, Toast.LENGTH_SHORT).show()
                return@launch
            }
            haptics.play(Haptic.Select)
            AppSettings.setEqualizerEnabled(true)
            AppSettings.setEqualizerMode(EqualizerMode.MANUAL)
            AppSettings.applyEqualizerHeadphone(model.label, bands)
            Toast.makeText(context, context.getString(R.string.autoeq_applied, model.name), Toast.LENGTH_SHORT).show()
            onApplied()
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(contentPadding),
    ) {
        SettingsPageTitle(stringResource(R.string.equalizer_headphones))

        SettingsGroup(
            footer = stringResource(R.string.autoeq_footer),
            topSpacing = 4.dp,
        ) {
            HeadphoneSearchField(
                query = query,
                onQueryChange = { query = it },
                onSearch = { focusManager.clearFocus() },
            )
        }

        when {
            loadFailed -> SettingsGroup {
                SettingsRow(
                    icon = SfIcons.Warning,
                    title = stringResource(R.string.autoeq_load_failed),
                    subtitle = stringResource(R.string.retry),
                    onClick = { loadAttempt++ },
                )
            }

            models == null -> SettingsGroup {
                SettingsRow(
                    title = stringResource(R.string.autoeq_loading),
                    trailing = { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) },
                )
            }

            query.isBlank() -> Unit

            results.isEmpty() -> SettingsGroup {
                SettingsRow(title = stringResource(R.string.autoeq_no_results))
            }

            else -> SettingsGroup {
                results.forEachIndexed { index, model ->
                    if (index > 0) RowDivider()
                    SettingsRow(
                        title = model.name,
                        subtitle = model.subtitle,
                        trailing = when {
                            applying == model -> {
                                { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) }
                            }
                            current == model.label -> {
                                {
                                    Icon(
                                        SfIcons.Check,
                                        contentDescription = stringResource(R.string.selected),
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                            // Empty rather than null: a null trailing draws a
                            // chevron, and a pick applies here, it opens nothing.
                            else -> {
                                {}
                            }
                        },
                        onClick = { apply(model) },
                    )
                }
            }
        }

        Spacer(Modifier.height(32.dp))
    }
}

@Composable
private fun HeadphoneSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Search,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f),
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(10.dp))
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) {
                Text(
                    text = stringResource(R.string.autoeq_search_hint),
                    style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp),
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f),
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(
                    fontSize = 16.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSearch() }),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
