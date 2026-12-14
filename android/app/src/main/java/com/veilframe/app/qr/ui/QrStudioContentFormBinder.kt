package com.veilframe.app.qr.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.color.MaterialColors
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputLayout
import com.veilframe.app.MainActivity
import com.veilframe.app.R
import com.veilframe.app.databinding.LayoutQrStudioBinding
import com.veilframe.app.navigation.ToolWorkStateContract
import com.veilframe.app.qr.AnimatedMediaHelper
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
import com.veilframe.app.qr.model.QrFrame
import com.veilframe.app.qr.model.QrPresetFormatter
import com.veilframe.app.qr.renderer.RngMode
import com.veilframe.app.qr.model.VeilFunctionDataStyle
import com.veilframe.app.qr.model.VeilFunctionType
import com.veilframe.app.qr.scanner.PayloadParser
import com.veilframe.app.qr.scanner.QrAction
import com.veilframe.app.qr.scanner.QrScanner
import com.veilframe.app.qr.scanner.action.QrActionExecutor
import com.veilframe.app.ui.motion.VeilFrameInteraction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.Executors

import com.veilframe.app.qr.ui.QrStudioController.CameraUiState
import com.veilframe.app.qr.ui.QrStudioController.Mode

internal fun QrStudioController.bindGenerateContentAndExport(view: View = binding.scrollQrGenerate) {

    val previewCard = view.findViewById<MaterialCardView>(R.id.qr_preview_card)
    val dm = activity.resources.displayMetrics
    val targetSize = minOf(dm.widthPixels - (32 * dm.density).toInt(), (360 * dm.density).toInt())
    previewCard?.layoutParams?.let { lp ->
        lp.width = targetSize
        lp.height = targetSize
        previewCard.layoutParams = lp
    }

    val headerAdvanced = view.findViewById<View>(R.id.qr_header_advanced_settings)
    headerAdvanced?.setOnClickListener {
        vm.toggleAdvancedExpanded()
    }

    val scanabilityDetailsToggle = view.findViewById<MaterialButton>(R.id.qr_scanability_details_toggle)
    scanabilityDetailsToggle?.setOnClickListener {
        vm.toggleScanDetailsExpanded()
    }

    val autoRepairBtn = view.findViewById<MaterialButton>(R.id.qr_auto_repair_btn)
    autoRepairBtn?.setOnClickListener {
        vm.autoRepair()
    }

    // Animation section
    val pickAnimWatermarkBtn = view.findViewById<MaterialButton>(R.id.qr_btn_pick_animated_watermark)
    val pickAnimLogoBtn = view.findViewById<MaterialButton>(R.id.qr_btn_pick_animated_logo)
    val clearAnimBtn = view.findViewById<MaterialButton>(R.id.qr_btn_clear_animation)
    val maxFramesSlider = view.findViewById<Slider>(R.id.qr_anim_max_frames_slider)
    val maxFramesLabel = view.findViewById<TextView>(R.id.qr_anim_max_frames_label)

    maxFramesSlider.setSnappedValue(vm.state.value.maxAnimationFrames.toFloat())
    maxFramesLabel?.text = "${vm.state.value.maxAnimationFrames} frames"
    maxFramesSlider?.addOnChangeListener { _, value, fromUser ->
        if (fromUser && !isProgrammaticUiUpdate) {
            val limit = value.toInt().coerceIn(12, 360)
            maxFramesLabel?.text = "$limit frames"
            vm.updateMaxAnimationFrames(limit)
        }
    }
    maxFramesSlider?.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
        override fun onStartTrackingTouch(slider: Slider) {}
        override fun onStopTrackingTouch(slider: Slider) {
            val sourceUri = lastAnimatedSourceUri
            val logoUri = lastAnimatedLogoUri
            if (sourceUri != null) handleSourceSelected(sourceUri)
            if (logoUri != null) handleLogoSelected(logoUri)
        }
    })

    pickAnimWatermarkBtn?.setOnClickListener {
        (activity as? MainActivity)?.launchers?.launchQrSourceImagePicker()
    }
    pickAnimLogoBtn?.setOnClickListener {
        (activity as? MainActivity)?.launchers?.launchQrLogoPicker()
    }
    clearAnimBtn?.setOnClickListener {
        retireMediaImport(QrMediaSlot.SOURCE)
        retireMediaImport(QrMediaSlot.LOGO)
        vm.clearAnimation()
        Toast.makeText(activity, "Animation cleared", Toast.LENGTH_SHORT).show()
    }

    bindInfoButtons(view)

    // Presets Chips & Containers
    val presetChipGroup = view.findViewById<ChipGroup>(R.id.qr_preset_chip_group)
    val containerText = view.findViewById<LinearLayout>(R.id.container_preset_text)
    val containerWifi = view.findViewById<LinearLayout>(R.id.container_preset_wifi)
    val containerVcard = view.findViewById<LinearLayout>(R.id.container_preset_vcard)
    val containerEmail = view.findViewById<LinearLayout>(R.id.container_preset_email)
    val containerSms = view.findViewById<LinearLayout>(R.id.container_preset_sms)
    val containerUpi = view.findViewById<LinearLayout>(R.id.container_preset_upi)

    // 1. URL / Text
    val contentInput = view.findViewById<EditText>(R.id.qr_content_input)

    // 2. Wi-Fi
    val wifiSsid = view.findViewById<EditText>(R.id.qr_wifi_ssid)
    val wifiPassword = view.findViewById<EditText>(R.id.qr_wifi_password)
    val wifiSecurity = view.findViewById<Spinner>(R.id.qr_wifi_security_spinner)
    val wifiHidden = view.findViewById<CheckBox>(R.id.qr_wifi_hidden_check)

    val secOptions = arrayOf("WPA / WPA2 / WPA3", "WEP", "Open (None)")
    val secCodes = arrayOf("WPA", "WEP", "nopass")
    wifiSecurity.adapter = createDropdownAdapter(secOptions)

    // 3. Contact (vCard)
    val vcardFirst = view.findViewById<EditText>(R.id.qr_vcard_first_name)
    val vcardLast = view.findViewById<EditText>(R.id.qr_vcard_last_name)
    val vcardPhone = view.findViewById<EditText>(R.id.qr_vcard_phone)
    val vcardEmail = view.findViewById<EditText>(R.id.qr_vcard_email)
    val vcardOrg = view.findViewById<EditText>(R.id.qr_vcard_org)
    val vcardUrl = view.findViewById<EditText>(R.id.qr_vcard_url)

    // 4. Email
    val emailRecipient = view.findViewById<EditText>(R.id.qr_email_recipient)
    val emailSubject = view.findViewById<EditText>(R.id.qr_email_subject)
    val emailBody = view.findViewById<EditText>(R.id.qr_email_body)

    // 5. SMS
    val smsPhone = view.findViewById<EditText>(R.id.qr_sms_phone)
    val smsBody = view.findViewById<EditText>(R.id.qr_sms_body)

    // 6. UPI
    val layoutUpiAmount = view.findViewById<TextInputLayout>(R.id.layout_upi_amount)
    val upiVpa = view.findViewById<EditText>(R.id.qr_upi_vpa)
    val upiAmount = view.findViewById<EditText>(R.id.qr_upi_amount)
    val upiPayeeName = view.findViewById<EditText>(R.id.qr_upi_payee_name)
    val upiNote = view.findViewById<EditText>(R.id.qr_upi_note)
    val upiAmountSlider = view.findViewById<Slider>(R.id.qr_upi_amount_slider)
    val upiAmountStatus = view.findViewById<TextView>(R.id.qr_upi_amount_status)
    val upiClearAmountBtn = view.findViewById<MaterialButton>(R.id.qr_upi_clear_amount_btn)
    val upiChipNone = view.findViewById<Chip>(R.id.chip_upi_none)
    val upiChip50 = view.findViewById<Chip>(R.id.chip_upi_50)
    val upiChip100 = view.findViewById<Chip>(R.id.chip_upi_100)
    val upiChip200 = view.findViewById<Chip>(R.id.chip_upi_200)
    val upiChip500 = view.findViewById<Chip>(R.id.chip_upi_500)
    val upiChip1000 = view.findViewById<Chip>(R.id.chip_upi_1000)
    val upiChip2000 = view.findViewById<Chip>(R.id.chip_upi_2000)
    val upiChip5000 = view.findViewById<Chip>(R.id.chip_upi_5000)
    val upiChip10000 = view.findViewById<Chip>(R.id.chip_upi_10000)
    val upiChip50000 = view.findViewById<Chip>(R.id.chip_upi_50000)
    val upiChip1lakh = view.findViewById<Chip>(R.id.chip_upi_1lakh)

    // Complete Form State Hydration from ViewModel
    val initState = vm.state.value
    contentInput.setText(if (initState.activePresetId == R.id.chip_preset_text) initState.content else initState.plainTextDraft)
    wifiSsid.setText(initState.wifiSsid)
    wifiPassword.setText(initState.wifiPassword)
    wifiSecurity.setSelection(initState.wifiSecurityPos.coerceIn(0, secOptions.size - 1))
    wifiHidden.isChecked = initState.wifiHidden

    vcardFirst.setText(initState.vcardFirst)
    vcardLast.setText(initState.vcardLast)
    vcardPhone.setText(initState.vcardPhone)
    vcardEmail.setText(initState.vcardEmail)
    vcardOrg.setText(initState.vcardOrg)
    vcardUrl.setText(initState.vcardUrl)

    emailRecipient.setText(initState.emailRecipient)
    emailSubject.setText(initState.emailSubject)
    emailBody.setText(initState.emailBody)

    smsPhone.setText(initState.smsPhone)
    smsBody.setText(initState.smsBody)

    upiVpa.setText(initState.upiVpa)
    upiAmount.setText(initState.upiAmount)
    upiPayeeName.setText(initState.upiPayeeName)
    upiNote.setText(initState.upiNote)

    // Restore preset selection
    val presetId = if (initState.activePresetId != 0) initState.activePresetId else R.id.chip_preset_text
    presetChipGroup.check(presetId)
    containerText.visibility = if (presetId == R.id.chip_preset_text) View.VISIBLE else View.GONE
    containerWifi.visibility = if (presetId == R.id.chip_preset_wifi) View.VISIBLE else View.GONE
    containerVcard.visibility = if (presetId == R.id.chip_preset_vcard) View.VISIBLE else View.GONE
    containerEmail.visibility = if (presetId == R.id.chip_preset_email) View.VISIBLE else View.GONE
    containerSms.visibility = if (presetId == R.id.chip_preset_sms) View.VISIBLE else View.GONE
    containerUpi.visibility = if (presetId == R.id.chip_preset_upi) View.VISIBLE else View.GONE

    // Spinners & Buttons
    val fgColorBtn = view.findViewById<MaterialButton>(R.id.qr_fg_color_btn)
    val bgColorBtn = view.findViewById<MaterialButton>(R.id.qr_bg_color_btn)
    val logoBtn = view.findViewById<MaterialButton>(R.id.qr_logo_btn)
    val sourceImgBtn = view.findViewById<MaterialButton>(R.id.qr_source_image_btn)
    val bgImageBtn = view.findViewById<MaterialButton>(R.id.qr_bg_image_btn)


    val sourceScaleSpinner = view.findViewById<Spinner>(R.id.qr_source_scale_spinner)



    val saveBtn = view.findViewById<MaterialButton>(R.id.qr_save_btn)
    val saveSvgBtn = view.findViewById<MaterialButton>(R.id.qr_save_svg_btn)
    val saveJpegBtn = view.findViewById<MaterialButton>(R.id.qr_save_jpeg_btn)
    val saveGifBtn = view.findViewById<MaterialButton>(R.id.qr_save_gif_btn)
    val saveVideoBtn = view.findViewById<MaterialButton>(R.id.qr_save_video_btn)
    val saveAnimatedSvgBtn = view.findViewById<MaterialButton>(R.id.qr_save_animated_svg_btn)
    val shareBtn = view.findViewById<MaterialButton>(R.id.qr_share_btn)

    // Setup Source Scale Spinner
    val scaleOptions = arrayOf("Aspect Fill", "Aspect Fit", "Center Crop", "Stretch")
    val scaleEnums = arrayOf(
        ImageScaleMode.ASPECT_FILL,
        ImageScaleMode.ASPECT_FIT,
        ImageScaleMode.CENTER_CROP,
        ImageScaleMode.STRETCH
    )
    sourceScaleSpinner.adapter = createDropdownAdapter(scaleOptions)
    val currentScaleIdx = scaleEnums.indexOf(vm.state.value.sourceImageScaleMode).coerceAtLeast(0)
    sourceScaleSpinner.setSelection(currentScaleIdx)
    sourceScaleSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
            vm.updateSourceImageScaleMode(scaleEnums[pos.coerceIn(0, scaleEnums.size - 1)])
        }
        override fun onNothingSelected(p: AdapterView<*>?) {}
    }

    fun compileActivePreset() {
        if (isProgrammaticUiUpdate) return
        val checkedId = presetChipGroup.checkedChipId
        val payload = when (checkedId) {
            R.id.chip_preset_wifi -> {
                val ssid = wifiSsid.text.toString()
                val pass = wifiPassword.text.toString()
                val pos = wifiSecurity.selectedItemPosition.coerceIn(0, secCodes.size - 1)
                val sec = secCodes[pos]
                val hidden = wifiHidden.isChecked
                vm.updateWifiForm(ssid, pass, pos, hidden)
                if (ssid.isNotBlank()) QrPresetFormatter.formatWifi(ssid, pass, sec, hidden) else ""
            }
            R.id.chip_preset_vcard -> {
                val first = vcardFirst.text.toString()
                val last = vcardLast.text.toString()
                val phone = vcardPhone.text.toString()
                val email = vcardEmail.text.toString()
                val org = vcardOrg.text.toString()
                val url = vcardUrl.text.toString()
                vm.updateVcardForm(first, last, phone, email, org, url)
                if (first.isNotBlank() || last.isNotBlank() || phone.isNotBlank()) {
                    QrPresetFormatter.formatVCard(first, last, phone, email, org, url = url)
                } else ""
            }
            R.id.chip_preset_email -> {
                val recipient = emailRecipient.text.toString()
                val subject = emailSubject.text.toString()
                val body = emailBody.text.toString()
                vm.updateEmailForm(recipient, subject, body)
                if (recipient.isNotBlank()) QrPresetFormatter.formatEmail(recipient, subject, body) else ""
            }
            R.id.chip_preset_sms -> {
                val phone = smsPhone.text.toString()
                val body = smsBody.text.toString()
                vm.updateSmsForm(phone, body)
                if (phone.isNotBlank()) QrPresetFormatter.formatSms(phone, body) else ""
            }
            R.id.chip_preset_upi -> {
                val vpa = upiVpa.text.toString().trim()
                val amount = upiAmount.text.toString().trim()
                val payee = upiPayeeName.text.toString().trim()
                val note = upiNote.text.toString().trim()
                vm.updateUpiForm(vpa, amount, payee, note)
                if (vpa.isNotBlank()) QrPresetFormatter.formatUpi(vpa = vpa, amount = amount, payeeName = payee, note = note) else ""
            }
            else -> {
                contentInput.text.toString()
            }
        }
        vm.updateContent(payload)
    }

    presetChipGroup.setOnCheckedStateChangeListener { _, checkedIds ->
        val checkedId = checkedIds.firstOrNull() ?: R.id.chip_preset_text
        vm.updateActivePreset(checkedId)
        containerText.visibility = if (checkedId == R.id.chip_preset_text) View.VISIBLE else View.GONE
        containerWifi.visibility = if (checkedId == R.id.chip_preset_wifi) View.VISIBLE else View.GONE
        containerVcard.visibility = if (checkedId == R.id.chip_preset_vcard) View.VISIBLE else View.GONE
        containerEmail.visibility = if (checkedId == R.id.chip_preset_email) View.VISIBLE else View.GONE
        containerSms.visibility = if (checkedId == R.id.chip_preset_sms) View.VISIBLE else View.GONE
        containerUpi.visibility = if (checkedId == R.id.chip_preset_upi) View.VISIBLE else View.GONE
        compileActivePreset()
    }

    val liveWatcher = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        override fun afterTextChanged(s: Editable?) { compileActivePreset() }
    }

    contentInput.addTextChangedListener(liveWatcher)
    wifiSsid.addTextChangedListener(liveWatcher)
    wifiPassword.addTextChangedListener(liveWatcher)
    wifiSecurity.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) { compileActivePreset() }
        override fun onNothingSelected(p: AdapterView<*>?) {}
    }
    wifiHidden.setOnCheckedChangeListener { _, _ -> compileActivePreset() }

    vcardFirst.addTextChangedListener(liveWatcher)
    vcardLast.addTextChangedListener(liveWatcher)
    vcardPhone.addTextChangedListener(liveWatcher)
    vcardEmail.addTextChangedListener(liveWatcher)
    vcardOrg.addTextChangedListener(liveWatcher)
    vcardUrl.addTextChangedListener(liveWatcher)

    emailRecipient.addTextChangedListener(liveWatcher)
    emailSubject.addTextChangedListener(liveWatcher)
    emailBody.addTextChangedListener(liveWatcher)

    smsPhone.addTextChangedListener(liveWatcher)
    smsBody.addTextChangedListener(liveWatcher)

    upiPayeeName.addTextChangedListener(liveWatcher)
    upiNote.addTextChangedListener(liveWatcher)

    fun syncUpiAmount(value: Float, updateText: Boolean, updateSlider: Boolean) {
        isUpdatingUpiAmount = true
        if (value <= 0f) {
            if (updateText) upiAmount.setText("")
            if (updateSlider) upiAmountSlider.value = 0f
            upiAmountStatus.text = "Amount: Not specified"
            layoutUpiAmount?.error = null
        } else {
            val clamped = value.coerceIn(0f, MAX_UPI_AMOUNT)
            val formatted = if (clamped % 1.0f == 0f) String.format(Locale.US, "%.0f", clamped) else String.format(Locale.US, "%.2f", clamped)
            if (updateText) upiAmount.setText(formatted)
            if (updateSlider) {
                try {
                    val safeVal = clamped.coerceIn(upiAmountSlider.valueFrom, upiAmountSlider.valueTo)
                    upiAmountSlider.value = safeVal
                } catch (e: Exception) {
                    android.util.Log.w("QrStudio", "Slider set value error: " + clamped, e)
                }
            }
            upiAmountStatus.text = "Amount: ₹" + formatted
            if (value > MAX_UPI_AMOUNT) {
                layoutUpiAmount?.error = "Maximum ₹1,00,000"
            } else {
                layoutUpiAmount?.error = null
            }
        }
        isUpdatingUpiAmount = false
        compileActivePreset()
    }

    if (initState.upiAmount.isNotBlank()) {
        initState.upiAmount.toFloatOrNull()?.let { num ->
            syncUpiAmount(num, updateText = false, updateSlider = true)
        }
    }

    upiVpa.addTextChangedListener(object : TextWatcher {
        private var isSelfEditing = false
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        override fun afterTextChanged(s: Editable?) {
            if (isSelfEditing) return
            val raw = s?.toString()?.trim().orEmpty()
            if (raw.startsWith("upi://pay?", ignoreCase = true)) {
                val parsed = QrPresetFormatter.parseUpiUri(raw)
                val extractedPa = parsed["pa"].orEmpty()
                val extractedAm = parsed["am"].orEmpty()
                val extractedPn = parsed["pn"].orEmpty()
                val extractedTn = parsed["tn"].orEmpty()
                if (extractedPa.isNotBlank()) {
                    isSelfEditing = true
                    upiVpa.setText(extractedPa)
                    upiVpa.setSelection(extractedPa.length)
                    isSelfEditing = false
                }
                if (extractedPn.isNotBlank()) {
                    upiPayeeName.setText(extractedPn)
                }
                if (extractedTn.isNotBlank()) {
                    upiNote.setText(extractedTn)
                }
                if (extractedAm.isNotBlank()) {
                    val num = extractedAm.toFloatOrNull()
                    if (num != null) {
                        syncUpiAmount(num, updateText = true, updateSlider = true)
                    }
                }
            }
            compileActivePreset()
        }
    })

    upiAmountSlider.addOnChangeListener { _, value, fromUser ->
        if (fromUser && !isUpdatingUpiAmount) {
            syncUpiAmount(value, updateText = true, updateSlider = false)
        }
    }

    upiAmount.addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        override fun afterTextChanged(s: Editable?) {
            if (!isUpdatingUpiAmount) {
                val text = s?.toString()?.trim().orEmpty()
                val num = text.toFloatOrNull()
                if (num != null && num > 0f) {
                    if (num > MAX_UPI_AMOUNT) {
                        layoutUpiAmount?.error = "Maximum ₹1,00,000"
                    } else {
                        layoutUpiAmount?.error = null
                    }
                    syncUpiAmount(num, updateText = false, updateSlider = (num <= upiAmountSlider.valueTo))
                } else {
                    layoutUpiAmount?.error = null
                    syncUpiAmount(0f, updateText = false, updateSlider = true)
                }
            }
        }
    })

    upiClearAmountBtn.setOnClickListener { syncUpiAmount(0f, updateText = true, updateSlider = true) }
    upiChipNone?.setOnClickListener { syncUpiAmount(0f, updateText = true, updateSlider = true) }
    upiChip50?.setOnClickListener { syncUpiAmount(50f, updateText = true, updateSlider = true) }
    upiChip100?.setOnClickListener { syncUpiAmount(100f, updateText = true, updateSlider = true) }
    upiChip200?.setOnClickListener { syncUpiAmount(200f, updateText = true, updateSlider = true) }
    upiChip500?.setOnClickListener { syncUpiAmount(500f, updateText = true, updateSlider = true) }
    upiChip1000?.setOnClickListener { syncUpiAmount(1000f, updateText = true, updateSlider = true) }
    upiChip2000?.setOnClickListener { syncUpiAmount(2000f, updateText = true, updateSlider = true) }
    upiChip5000?.setOnClickListener { syncUpiAmount(5000f, updateText = true, updateSlider = true) }
    upiChip10000?.setOnClickListener { syncUpiAmount(10000f, updateText = true, updateSlider = true) }
    upiChip50000?.setOnClickListener { syncUpiAmount(50000f, updateText = true, updateSlider = true) }
    upiChip1lakh?.setOnClickListener { syncUpiAmount(100000f, updateText = true, updateSlider = true) }


    // Quick Customize Media & Colors
    fgColorBtn.setOnClickListener { showColorPaletteDialog(isForeground = true) }
    bgColorBtn.setOnClickListener { showColorPaletteDialog(isForeground = false) }
    logoBtn.setOnClickListener {
        (activity as? MainActivity)?.launchers?.launchQrLogoPicker()
    }
    sourceImgBtn.setOnClickListener {
        (activity as? MainActivity)?.launchers?.launchQrSourceImagePicker()
    }
    bgImageBtn.setOnClickListener {
        (activity as? MainActivity)?.launchers?.launchQrBgImagePicker()
    }

    // Export Buttons
    saveBtn.setOnClickListener { vm.saveToGallery() }
    saveSvgBtn.setOnClickListener { vm.saveSvg() }
    saveJpegBtn.setOnClickListener { vm.saveJpeg() }
    saveGifBtn.setOnClickListener { vm.saveGif() }
    saveVideoBtn.setOnClickListener { vm.saveVideo() }
    saveAnimatedSvgBtn.setOnClickListener { vm.saveAnimatedSvg() }
    shareBtn.setOnClickListener { vm.share() }
}
