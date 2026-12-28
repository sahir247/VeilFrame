@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.veilframe.app.ui.compose.qr

import android.graphics.Color as AndroidColor
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.veilframe.app.R
import com.veilframe.app.qr.GenerationMode
import com.veilframe.app.qr.QrStyle
import com.veilframe.app.qr.model.ErrorCorrectionChoice
import com.veilframe.app.qr.model.FinderStyle
import com.veilframe.app.qr.model.FunctionType
import com.veilframe.app.qr.model.GradientType
import com.veilframe.app.qr.model.ImageColorStrategy
import com.veilframe.app.qr.model.ImageScaleMode
import com.veilframe.app.qr.model.LineDirection
import com.veilframe.app.qr.model.LineVariant
import com.veilframe.app.qr.model.LogoShape
import com.veilframe.app.qr.model.ModuleShape
import com.veilframe.app.qr.model.QrPresetFormatter
import com.veilframe.app.qr.model.ResampleDitherMode
import com.veilframe.app.qr.model.VeilFunctionDataStyle
import com.veilframe.app.qr.model.VeilFunctionType
import com.veilframe.app.qr.registry.QrStyleRegistry
import com.veilframe.app.qr.renderer.RngMode
import com.veilframe.app.qr.ui.QrStudioViewModel
import java.util.Locale

data class QrStudioActions(
    val onNavigateBack: () -> Unit,
    val onReset: () -> Unit,
    val onSwitchMode: (isScanner: Boolean) -> Unit,
    val onPickColor: (initial: Int, contrastAgainst: Int, isForeground: Boolean, onPicked: (Int) -> Unit) -> Unit,
    val onPickLogo: () -> Unit,
    val onPickAnimatedLogo: () -> Unit = onPickLogo,
    val onRemoveLogo: () -> Unit,
    val onPickSource: () -> Unit,
    val onPickAnimatedSource: () -> Unit = onPickSource,
    val onRemoveSource: () -> Unit,
    val onPickBgPhoto: () -> Unit,
    val onRemoveBgPhoto: () -> Unit,
    val onPickBackdrop: () -> Unit,
    val onRemoveBackdrop: () -> Unit,
    val onPickResampleBackdrop: () -> Unit,
    val onRemoveResampleBackdrop: () -> Unit,
    val onClearAnimation: () -> Unit,
    val onReimportAnimatedMediaForLimit: () -> Unit,
    val onAutoRepair: () -> Unit,
    val onToggleScanDetails: () -> Unit,
    val onSavePng: () -> Unit,
    val onSaveSvg: () -> Unit,
    val onSaveJpeg: () -> Unit,
    val onSavePdf: () -> Unit,
    val onSaveGif: () -> Unit,
    val onSaveVideo: () -> Unit,
    val onSaveAnimatedSvg: () -> Unit,
    val onShare: () -> Unit,
)

private const val MAX_UPI_AMOUNT = 100000f

internal val SCALE_MODES = listOf(
    ImageScaleMode.ASPECT_FILL to "Fill",
    ImageScaleMode.ASPECT_FIT to "Fit",
    ImageScaleMode.CENTER_CROP to "Crop",
    ImageScaleMode.STRETCH to "Stretch",
)

internal val MODULE_SHAPES = listOf(
    ModuleShape.SQUARE to "Square",
    ModuleShape.ROUNDED to "Rounded",
    ModuleShape.CIRCLE to "Circle",
    ModuleShape.DOT to "Dot",
    ModuleShape.PILL to "Pill",
    ModuleShape.DIAMOND to "Diamond",
    ModuleShape.HEX to "Hex",
    ModuleShape.SQUIRCLE to "Squircle",
    ModuleShape.STAR to "Star",
)

internal val FINDER_STYLES = listOf(
    FinderStyle.CLASSIC to "Classic",
    FinderStyle.ROUNDED to "Rounded",
    FinderStyle.CIRCLE to "Circle",
    FinderStyle.SOFT to "Soft",
    FinderStyle.FRAME to "Frame",
    FinderStyle.PLANETS to "Planets",
    FinderStyle.DSJ to "DSJ",
)

private val PRESET_ITEMS = listOf(
    R.id.chip_preset_text to R.string.vf_qr_preset_text,
    R.id.chip_preset_wifi to R.string.vf_qr_preset_wifi,
    R.id.chip_preset_vcard to R.string.vf_qr_preset_contact,
    R.id.chip_preset_email to R.string.vf_qr_preset_email,
    R.id.chip_preset_sms to R.string.vf_qr_preset_sms,
    R.id.chip_preset_upi to R.string.vf_qr_preset_upi,
)

internal val STYLE_ITEMS = listOf(
    QrStyle.BASIC to "Basic",
    QrStyle.IMAGE to "Image Mask",
    QrStyle.IMAGE_FILL to "Image Fill",
    QrStyle.IMAGE_RESAMPLE to "Dither",
    QrStyle.BUBBLE to "Bubble",
    QrStyle.D25 to "2.5D Iso",
    QrStyle.DSJ to "DSJ Cross",
    QrStyle.LINE to "Line",
    QrStyle.RANDOM_RECTANGLE to "Random",
    QrStyle.FUNCTION to "Function",
    QrStyle.STYLE_FUNCTION to "Wave",
    QrStyle.CONNECTED_ORGANIC to "Organic",
)

@Composable
internal fun QrContentTab(
    state: QrStudioViewModel.UiState,
    vm: QrStudioViewModel,
) {
    val activePreset = if (state.activePresetId != 0) state.activePresetId else R.id.chip_preset_text
    val secCodes = remember { listOf("WPA", "WEP", "nopass") }
    val secLabels = remember { listOf("WPA2/WPA3", "WEP", "Open") }

    fun compilePreset(presetId: Int = activePreset) {
        val payload = when (presetId) {
            R.id.chip_preset_wifi -> {
                val s = vm.state.value
                val sec = secCodes[s.wifiSecurityPos.coerceIn(0, secCodes.lastIndex)]
                if (s.wifiSsid.isNotBlank()) QrPresetFormatter.formatWifi(s.wifiSsid, s.wifiPassword, sec, s.wifiHidden) else ""
            }
            R.id.chip_preset_vcard -> {
                val s = vm.state.value
                if (s.vcardFirst.isNotBlank() || s.vcardLast.isNotBlank() || s.vcardPhone.isNotBlank()) {
                    QrPresetFormatter.formatVCard(s.vcardFirst, s.vcardLast, s.vcardPhone, s.vcardEmail, s.vcardOrg, url = s.vcardUrl)
                } else ""
            }
            R.id.chip_preset_email -> {
                val s = vm.state.value
                if (s.emailRecipient.isNotBlank()) QrPresetFormatter.formatEmail(s.emailRecipient, s.emailSubject, s.emailBody) else ""
            }
            R.id.chip_preset_sms -> {
                val s = vm.state.value
                if (s.smsPhone.isNotBlank()) QrPresetFormatter.formatSms(s.smsPhone, s.smsBody) else ""
            }
            R.id.chip_preset_upi -> {
                val s = vm.state.value
                if (s.upiVpa.isNotBlank()) QrPresetFormatter.formatUpi(vpa = s.upiVpa, amount = s.upiAmount, payeeName = s.upiPayeeName, note = s.upiNote) else ""
            }
            else -> vm.state.value.plainTextDraft
        }
        vm.updateContent(payload)
    }

    val presetLabels = PRESET_ITEMS.associate { (id, resId) -> id to stringResource(resId) }
    val defaultPresetLabel = stringResource(R.string.vf_qr_preset_text)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        QrChipStrip(
            options = PRESET_ITEMS.map { it.first },
            selected = activePreset,
            modifier = Modifier.testTag("qr_presets"),
            labelOf = { id -> presetLabels[id] ?: defaultPresetLabel },
            onSelect = { id ->
                vm.updateActivePreset(id)
                compilePreset(id)
            },
        )

        val formEffectsSpec = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
        AnimatedContent(
            targetState = activePreset,
            transitionSpec = { fadeIn(formEffectsSpec) togetherWith fadeOut(formEffectsSpec) },
            label = "qr_preset_form",
        ) { preset ->
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    when (preset) {
                        R.id.chip_preset_wifi -> {
                            var passwordVisible by remember { mutableStateOf(false) }
                            val isOpenNetwork = state.wifiSecurityPos.coerceIn(0, 2) == 2
                            OutlinedTextField(
                                value = state.wifiSsid,
                                onValueChange = {
                                    vm.updateWifiForm(it, state.wifiPassword, state.wifiSecurityPos, state.wifiHidden)
                                    compilePreset(preset)
                                },
                                label = { Text(stringResource(R.string.vf_qr_wifi_ssid)) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth().keepQrHorizontalDrag(),
                            )
                            OutlinedTextField(
                                value = if (isOpenNetwork) "" else state.wifiPassword,
                                onValueChange = {
                                    if (!isOpenNetwork) {
                                        vm.updateWifiForm(state.wifiSsid, it, state.wifiSecurityPos, state.wifiHidden)
                                        compilePreset(preset)
                                    }
                                },
                                enabled = !isOpenNetwork,
                                label = { Text(stringResource(R.string.vf_qr_password)) },
                                supportingText = if (isOpenNetwork) {
                                    { Text(stringResource(R.string.vf_qr_wifi_open_hint)) }
                                } else null,
                                visualTransformation = if (passwordVisible || isOpenNetwork) {
                                    VisualTransformation.None
                                } else {
                                    PasswordVisualTransformation()
                                },
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Password,
                                    autoCorrectEnabled = false,
                                ),
                                trailingIcon = if (!isOpenNetwork) {
                                    {
                                        TextButton(
                                            onClick = { passwordVisible = !passwordVisible },
                                            modifier = Modifier
                                                .heightIn(min = 48.dp)
                                                .semantics {
                                                    role = Role.Button
                                                },
                                        ) {
                                            Text(
                                                text = stringResource(if (passwordVisible) R.string.vf_qr_hide else R.string.vf_qr_show),
                                                style = MaterialTheme.typography.labelMedium,
                                            )
                                        }
                                    }
                                } else null,
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth().keepQrHorizontalDrag(),
                            )
                            QrSectionHeader(stringResource(R.string.vf_qr_security))
                            QrConnectedToggleRow(
                                options = listOf(0, 1, 2),
                                selected = state.wifiSecurityPos.coerceIn(0, 2),
                                labelOf = { secLabels[it] },
                                onSelect = {
                                    val nextPass = if (it == 2) {
                                        passwordVisible = false
                                        ""
                                    } else state.wifiPassword
                                    vm.updateWifiForm(state.wifiSsid, nextPass, it, state.wifiHidden)
                                    compilePreset(preset)
                                },
                            )
                            QrOptionToggleRow(
                                title = stringResource(R.string.vf_qr_hidden_network),
                                checked = state.wifiHidden,
                                onCheckedChange = {
                                    vm.updateWifiForm(state.wifiSsid, state.wifiPassword, state.wifiSecurityPos, it)
                                    compilePreset(preset)
                                },
                            )
                        }

                        R.id.chip_preset_vcard -> {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = state.vcardFirst,
                                    onValueChange = {
                                        vm.updateVcardForm(it, state.vcardLast, state.vcardPhone, state.vcardEmail, state.vcardOrg, state.vcardUrl)
                                        compilePreset(preset)
                                    },
                                    label = { Text(stringResource(R.string.vf_qr_first)) },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f).keepQrHorizontalDrag(),
                                )
                                OutlinedTextField(
                                    value = state.vcardLast,
                                    onValueChange = {
                                        vm.updateVcardForm(state.vcardFirst, it, state.vcardPhone, state.vcardEmail, state.vcardOrg, state.vcardUrl)
                                        compilePreset(preset)
                                    },
                                    label = { Text(stringResource(R.string.vf_qr_last)) },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f).keepQrHorizontalDrag(),
                                )
                            }
                            OutlinedTextField(
                                value = state.vcardPhone,
                                onValueChange = {
                                    vm.updateVcardForm(state.vcardFirst, state.vcardLast, it, state.vcardEmail, state.vcardOrg, state.vcardUrl)
                                    compilePreset(preset)
                                },
                                label = { Text(stringResource(R.string.vf_qr_phone)) },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth().keepQrHorizontalDrag(),
                            )
                            OutlinedTextField(
                                value = state.vcardEmail,
                                onValueChange = {
                                    vm.updateVcardForm(state.vcardFirst, state.vcardLast, state.vcardPhone, it, state.vcardOrg, state.vcardUrl)
                                    compilePreset(preset)
                                },
                                label = { Text(stringResource(R.string.vf_qr_email)) },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth().keepQrHorizontalDrag(),
                            )
                            OutlinedTextField(
                                value = state.vcardOrg,
                                onValueChange = {
                                    vm.updateVcardForm(state.vcardFirst, state.vcardLast, state.vcardPhone, state.vcardEmail, it, state.vcardUrl)
                                    compilePreset(preset)
                                },
                                label = { Text(stringResource(R.string.vf_qr_org)) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth().keepQrHorizontalDrag(),
                            )
                            OutlinedTextField(
                                value = state.vcardUrl,
                                onValueChange = {
                                    vm.updateVcardForm(state.vcardFirst, state.vcardLast, state.vcardPhone, state.vcardEmail, state.vcardOrg, it)
                                    compilePreset(preset)
                                },
                                label = { Text(stringResource(R.string.vf_qr_website)) },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth().keepQrHorizontalDrag(),
                            )
                        }

                        R.id.chip_preset_email -> {
                            OutlinedTextField(
                                value = state.emailRecipient,
                                onValueChange = {
                                    vm.updateEmailForm(it, state.emailSubject, state.emailBody)
                                    compilePreset(preset)
                                },
                                label = { Text(stringResource(R.string.vf_qr_recipient)) },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth().keepQrHorizontalDrag(),
                            )
                            OutlinedTextField(
                                value = state.emailSubject,
                                onValueChange = {
                                    vm.updateEmailForm(state.emailRecipient, it, state.emailBody)
                                    compilePreset(preset)
                                },
                                label = { Text(stringResource(R.string.vf_qr_subject)) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth().keepQrHorizontalDrag(),
                            )
                            OutlinedTextField(
                                value = state.emailBody,
                                onValueChange = {
                                    vm.updateEmailForm(state.emailRecipient, state.emailSubject, it)
                                    compilePreset(preset)
                                },
                                label = { Text(stringResource(R.string.vf_qr_message)) },
                                minLines = 2,
                                maxLines = 4,
                                modifier = Modifier.fillMaxWidth().keepQrHorizontalDrag(),
                            )
                        }

                        R.id.chip_preset_sms -> {
                            OutlinedTextField(
                                value = state.smsPhone,
                                onValueChange = {
                                    vm.updateSmsForm(it, state.smsBody)
                                    compilePreset(preset)
                                },
                                label = { Text(stringResource(R.string.vf_qr_phone_number)) },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth().keepQrHorizontalDrag(),
                            )
                            OutlinedTextField(
                                value = state.smsBody,
                                onValueChange = {
                                    vm.updateSmsForm(state.smsPhone, it)
                                    compilePreset(preset)
                                },
                                label = { Text(stringResource(R.string.vf_qr_message)) },
                                minLines = 2,
                                maxLines = 4,
                                modifier = Modifier.fillMaxWidth().keepQrHorizontalDrag(),
                            )
                        }

                        R.id.chip_preset_upi -> {
                            val amountNum = state.upiAmount.toFloatOrNull() ?: 0f
                            val isOverMax = amountNum > MAX_UPI_AMOUNT
                            OutlinedTextField(
                                value = state.upiVpa,
                                onValueChange = { raw ->
                                    if (raw.trim().startsWith("upi://pay?", ignoreCase = true)) {
                                        val parsed = QrPresetFormatter.parseUpiUri(raw.trim())
                                        vm.updateUpiForm(
                                            vpa = parsed["pa"].orEmpty().ifBlank { raw.trim() },
                                            amount = parsed["am"].orEmpty().ifBlank { state.upiAmount },
                                            payeeName = parsed["pn"].orEmpty().ifBlank { state.upiPayeeName },
                                            note = parsed["tn"].orEmpty().ifBlank { state.upiNote },
                                        )
                                    } else {
                                        vm.updateUpiForm(raw, state.upiAmount, state.upiPayeeName, state.upiNote)
                                    }
                                    compilePreset(preset)
                                },
                                label = { Text(stringResource(R.string.vf_qr_upi_id)) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth().keepQrHorizontalDrag(),
                            )
                            OutlinedTextField(
                                value = state.upiAmount,
                                onValueChange = {
                                    vm.updateUpiForm(state.upiVpa, it, state.upiPayeeName, state.upiNote)
                                    compilePreset(preset)
                                },
                                label = { Text(stringResource(R.string.vf_qr_upi_amount)) },
                                isError = isOverMax,
                                supportingText = if (isOverMax) { { Text(stringResource(R.string.vf_qr_upi_max)) } } else null,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                singleLine = true,
                                trailingIcon = if (state.upiAmount.isNotBlank()) {
                                    {
                                        TextButton(onClick = {
                                            vm.updateUpiForm(state.upiVpa, "", state.upiPayeeName, state.upiNote)
                                            compilePreset(preset)
                                        }) { Text(stringResource(R.string.vf_common_clear)) }
                                    }
                                } else null,
                                modifier = Modifier.fillMaxWidth().keepQrHorizontalDrag(),
                            )
                            val quickAmounts = remember { listOf(0, 50, 100, 200, 500, 1000, 2000, 5000, 10000, 50000, 100000) }
                            val exactChip = quickAmounts.firstOrNull { kotlin.math.abs(amountNum - it.toFloat()) < 0.001f } ?: -1
                            QrChipStrip(
                                options = quickAmounts,
                                selected = if (amountNum <= 0f) 0 else exactChip,
                                labelOf = { if (it == 0) "Any" else if (it >= 100000) "₹1L" else "₹$it" },
                                onSelect = { amt ->
                                    vm.updateUpiForm(state.upiVpa, if (amt == 0) "" else amt.toString(), state.upiPayeeName, state.upiNote)
                                    compilePreset(preset)
                                },
                            )
                            val sliderMax = MAX_UPI_AMOUNT
                            QrLabeledSlider(
                                label = stringResource(R.string.vf_qr_quick_amount),
                                valueText = if (amountNum <= 0f) "Unspecified" else "₹${String.format(Locale.US, "%.0f", amountNum.coerceAtMost(sliderMax))}",
                                value = amountNum.coerceIn(0f, sliderMax),
                                valueRange = 0f..sliderMax,
                                sliderKey = "upi_amount",
                                onValueChange = { v ->
                                    val amt = if (v < 1f) "" else String.format(Locale.US, "%.0f", v)
                                    vm.updateUpiForm(state.upiVpa, amt, state.upiPayeeName, state.upiNote)
                                    compilePreset(preset)
                                },
                            )
                            OutlinedTextField(
                                value = state.upiPayeeName,
                                onValueChange = {
                                    vm.updateUpiForm(state.upiVpa, state.upiAmount, it, state.upiNote)
                                    compilePreset(preset)
                                },
                                label = { Text(stringResource(R.string.vf_qr_payee_name)) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth().keepQrHorizontalDrag(),
                            )
                            OutlinedTextField(
                                value = state.upiNote,
                                onValueChange = {
                                    vm.updateUpiForm(state.upiVpa, state.upiAmount, state.upiPayeeName, it)
                                    compilePreset(preset)
                                },
                                label = { Text(stringResource(R.string.vf_qr_note)) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth().keepQrHorizontalDrag(),
                            )
                        }

                        else -> {
                            OutlinedTextField(
                                value = if (activePreset == R.id.chip_preset_text) state.content else state.plainTextDraft,
                                onValueChange = {
                                    vm.updateContent(it)
                                },
                                label = { Text(stringResource(R.string.vf_qr_url_or_text)) },
                                placeholder = { Text(stringResource(R.string.vf_qr_url_placeholder)) },
                                minLines = 3,
                                maxLines = 6,
                                modifier = Modifier.fillMaxWidth().keepQrHorizontalDrag(),
                            )
                        }
                    }
                }
            }
        }
    }
}

