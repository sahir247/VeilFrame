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

internal fun QrStudioController.bindGenerateAdvancedControls(view: View) {
    val imageDataLightColorBtn = view.findViewById<MaterialButton>(R.id.qr_image_data_light_color_btn)
    val imageTransparentLightBtn = view.findViewById<MaterialButton>(R.id.qr_image_data_transparent_light_btn)
    val imageApplySamplePresetBtn = view.findViewById<MaterialButton>(R.id.qr_image_apply_sample_preset_btn)
    val imageApplyStandardEfBtn = view.findViewById<MaterialButton>(R.id.qr_image_apply_standard_ef_btn)
    val imageStrategyFixedBtn = view.findViewById<MaterialButton>(R.id.qr_image_strategy_fixed_btn)
    val imageStrategyPaletteBtn = view.findViewById<MaterialButton>(R.id.qr_image_strategy_palette_btn)
    val imageStrategyContrastBtn = view.findViewById<MaterialButton>(R.id.qr_image_strategy_contrast_btn)
    val scaleOptions = arrayOf("Aspect Fill", "Aspect Fit", "Center Crop", "Stretch")
    val scaleEnums = arrayOf(
        ImageScaleMode.ASPECT_FILL,
        ImageScaleMode.ASPECT_FIT,
        ImageScaleMode.CENTER_CROP,
        ImageScaleMode.STRETCH
    )

    // IMAGE Specific Controls
    val imageDataDarkColorBtn = view.findViewById<MaterialButton>(R.id.qr_image_data_dark_color_btn)
    val imagePosSizeLabel = view.findViewById<TextView>(R.id.qr_image_pos_size_label)
    val imagePosSizeSlider = view.findViewById<Slider>(R.id.qr_image_pos_size_slider)
    val imagePosDarkColorBtn = view.findViewById<MaterialButton>(R.id.qr_image_pos_dark_color_btn)
    val imagePosLightColorBtn = view.findViewById<MaterialButton>(R.id.qr_image_pos_light_color_btn)

    val imageTimingSizeLabel = view.findViewById<TextView>(R.id.qr_image_timing_size_label)
    val imageTimingSizeSlider = view.findViewById<Slider>(R.id.qr_image_timing_size_slider)
    val imageTimingDarkColorBtn = view.findViewById<MaterialButton>(R.id.qr_image_timing_dark_color_btn)
    val imageTimingLightColorBtn = view.findViewById<MaterialButton>(R.id.qr_image_timing_light_color_btn)

    val imageAlignSizeLabel = view.findViewById<TextView>(R.id.qr_image_align_size_label)
    val imageAlignSizeSlider = view.findViewById<Slider>(R.id.qr_image_align_size_slider)
    val imageAlignDarkColorBtn = view.findViewById<MaterialButton>(R.id.qr_image_align_dark_color_btn)
    val imageAlignLightColorBtn = view.findViewById<MaterialButton>(R.id.qr_image_align_light_color_btn)

    imageDataDarkColorBtn?.setOnClickListener {
        pickColor(vm.state.value.imageDataDarkColor) {
            vm.updateImageDataColors(darkColor = it, lightColor = vm.state.value.imageDataLightColor)
        }
    }
    imageDataLightColorBtn?.setOnClickListener {
        pickColor(vm.state.value.imageDataLightColor) {
            vm.updateImageDataColors(darkColor = vm.state.value.imageDataDarkColor, lightColor = it)
        }
    }
    imageTransparentLightBtn?.setOnClickListener {
        val isCurrentlyTransparent = Color.alpha(vm.state.value.imageDataLightColor) == 0
        vm.updateImageDataLightTransparent(!isCurrentlyTransparent)
    }
    imageApplySamplePresetBtn?.setOnClickListener {
        vm.applyImageReferencePreset()
        Toast.makeText(activity, "Applied Image Sample Preset (Cyan + White, 35%)", Toast.LENGTH_SHORT).show()
    }
    imageApplyStandardEfBtn?.setOnClickListener {
        vm.applyImageStandardEfDefaults()
        Toast.makeText(activity, "Reset to EF Defaults (100% + Opaque White)", Toast.LENGTH_SHORT).show()
    }
    imageStrategyFixedBtn?.setOnClickListener {
        vm.updateImageColorStrategy(ImageColorStrategy.FIXED)
        Toast.makeText(activity, "Color Strategy: Fixed", Toast.LENGTH_SHORT).show()
    }
    imageStrategyPaletteBtn?.setOnClickListener {
        vm.updateImageColorStrategy(ImageColorStrategy.ADAPTIVE_PALETTE)
        Toast.makeText(activity, "Color Strategy: Adaptive Palette", Toast.LENGTH_SHORT).show()
    }
    imageStrategyContrastBtn?.setOnClickListener {
        vm.updateImageColorStrategy(ImageColorStrategy.ADAPTIVE_CONTRAST)
        Toast.makeText(activity, "Color Strategy: Adaptive Contrast", Toast.LENGTH_SHORT).show()
    }

    imagePosSizeSlider?.value = vm.state.value.imagePositionSize.coerceIn(0.5f, 2.0f)
    imagePosSizeLabel?.text = String.format(Locale.US, "Position / Finder Size: %.2fx", vm.state.value.imagePositionSize)
    imagePosSizeSlider?.addOnChangeListener { _, value, fromUser ->
        if (fromUser) {
            vm.updateImagePositionParams(darkColor = vm.state.value.imagePositionDarkColor, lightColor = vm.state.value.imagePositionLightColor, size = value)
            imagePosSizeLabel?.text = String.format(Locale.US, "Position / Finder Size: %.2fx", value)
        }
    }
    imagePosDarkColorBtn?.setOnClickListener {
        pickColor(vm.state.value.imagePositionDarkColor) {
            vm.updateImagePositionParams(darkColor = it, lightColor = vm.state.value.imagePositionLightColor, size = vm.state.value.imagePositionSize)
        }
    }
    imagePosLightColorBtn?.setOnClickListener {
        pickColor(vm.state.value.imagePositionLightColor) {
            vm.updateImagePositionParams(darkColor = vm.state.value.imagePositionDarkColor, lightColor = it, size = vm.state.value.imagePositionSize)
        }
    }

    imageTimingSizeSlider?.value = vm.state.value.imageTimingSize.coerceIn(0.5f, 2.0f)
    imageTimingSizeLabel?.text = String.format(Locale.US, "Timing Pattern Size: %.2fx", vm.state.value.imageTimingSize)
    imageTimingSizeSlider?.addOnChangeListener { _, value, fromUser ->
        if (fromUser) {
            vm.updateImageTimingParams(darkColor = vm.state.value.imageTimingDarkColor, lightColor = vm.state.value.imageTimingLightColor, size = value)
            imageTimingSizeLabel?.text = String.format(Locale.US, "Timing Pattern Size: %.2fx", value)
        }
    }
    imageTimingDarkColorBtn?.setOnClickListener {
        pickColor(vm.state.value.imageTimingDarkColor) {
            vm.updateImageTimingParams(darkColor = it, lightColor = vm.state.value.imageTimingLightColor, size = vm.state.value.imageTimingSize)
        }
    }
    imageTimingLightColorBtn?.setOnClickListener {
        pickColor(vm.state.value.imageTimingLightColor) {
            vm.updateImageTimingParams(darkColor = vm.state.value.imageTimingDarkColor, lightColor = it, size = vm.state.value.imageTimingSize)
        }
    }

    imageAlignSizeSlider?.value = vm.state.value.imageAlignSize.coerceIn(0.5f, 2.0f)
    imageAlignSizeLabel?.text = String.format(Locale.US, "Alignment Pattern Size: %.2fx", vm.state.value.imageAlignSize)
    imageAlignSizeSlider?.addOnChangeListener { _, value, fromUser ->
        if (fromUser) {
            vm.updateImageAlignParams(darkColor = vm.state.value.imageAlignDarkColor, lightColor = vm.state.value.imageAlignLightColor, size = value)
            imageAlignSizeLabel?.text = String.format(Locale.US, "Alignment Pattern Size: %.2fx", value)
        }
    }
    imageAlignDarkColorBtn?.setOnClickListener {
        pickColor(vm.state.value.imageAlignDarkColor) {
            vm.updateImageAlignParams(darkColor = it, lightColor = vm.state.value.imageAlignLightColor, size = vm.state.value.imageAlignSize)
        }
    }
    imageAlignLightColorBtn?.setOnClickListener {
        pickColor(vm.state.value.imageAlignLightColor) {
            vm.updateImageAlignParams(darkColor = vm.state.value.imageAlignDarkColor, lightColor = it, size = vm.state.value.imageAlignSize)
        }
    }

    // RESAMPLE Specific Controls
    val resampleBackdropImgBtn = view.findViewById<MaterialButton>(R.id.qr_resample_backdrop_img_btn)
    val resampleBackdropImgRemoveBtn = view.findViewById<MaterialButton>(R.id.qr_resample_backdrop_img_remove_btn)
    val resampleBackdropScaleSpinner = view.findViewById<Spinner>(R.id.qr_resample_backdrop_scale_spinner)
    val resampleBackdropTintBtn = view.findViewById<MaterialButton>(R.id.qr_resample_backdrop_tint_btn)
    val resampleBackdropRadiusLabel = view.findViewById<TextView>(R.id.qr_resample_backdrop_radius_label)
    val resampleBackdropRadiusSlider = view.findViewById<Slider>(R.id.qr_resample_backdrop_radius_slider)
    val resampleRngSwitch = view.findViewById<MaterialSwitch>(R.id.qr_resample_rng_switch)

    resampleBackdropImgBtn?.setOnClickListener {
        (activity as? MainActivity)?.launchers?.launchQrResampleBackdropPicker()
    }
    resampleBackdropImgRemoveBtn?.setOnClickListener { retireMediaImport(QrMediaSlot.RESAMPLE_BACKDROP); vm.removeResampleBackdropImage() }
    resampleBackdropScaleSpinner?.adapter = createDropdownAdapter(scaleOptions)
    val currentResampleScaleIdx = scaleEnums.indexOf(vm.state.value.resampleBackdropScaleMode).coerceAtLeast(0)
    resampleBackdropScaleSpinner?.setSelection(currentResampleScaleIdx)
    resampleBackdropScaleSpinner?.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
            vm.updateResampleBackdropScaleMode(scaleEnums[pos.coerceIn(0, scaleEnums.size - 1)])
        }
        override fun onNothingSelected(p: AdapterView<*>?) {}
    }

    val resampleDataColorBtn = view.findViewById<MaterialButton>(R.id.qr_resample_data_color_btn)
    resampleDataColorBtn?.setOnClickListener {
        pickColor(vm.state.value.resampleDataColor ?: vm.state.value.foreground) {
            vm.updateResampleDataColor(it)
        }
    }
    resampleBackdropTintBtn?.setOnClickListener {
        pickColor(vm.state.value.resampleBackdropTint ?: Color.WHITE) {
            vm.updateResampleBackdropTint(it)
        }
    }

    resampleBackdropRadiusSlider?.value = vm.state.value.resampleBackdropCornerRadius.coerceIn(0.0f, 64.0f)
    resampleBackdropRadiusLabel?.text = String.format(Locale.US, "Backdrop Corner Radius: %.0fdp", vm.state.value.resampleBackdropCornerRadius)
    resampleBackdropRadiusSlider?.addOnChangeListener { _, value, fromUser ->
        if (fromUser) {
            vm.updateResampleBackdropRadius(value)
            resampleBackdropRadiusLabel?.text = String.format(Locale.US, "Backdrop Corner Radius: %.0fdp", value)
        }
    }
    resampleRngSwitch?.isChecked = (vm.state.value.resampleRngMode == RngMode.DETERMINISTIC)
    resampleRngSwitch?.setOnCheckedChangeListener { _, isChecked ->
        vm.updateResampleRngMode(if (isChecked) RngMode.DETERMINISTIC else RngMode.SYSTEM_UNSEEDED)
    }

    val resampleDitherSwitch = view.findViewById<MaterialSwitch>(R.id.qr_resample_dither_switch)
    val resampleMinVersionSlider = view.findViewById<Slider>(R.id.qr_resample_min_version_slider)
    val resampleMinVersionLabel = view.findViewById<TextView>(R.id.qr_resample_min_version_label)

    resampleDitherSwitch?.isChecked = (vm.state.value.resampleDitherMode == com.veilframe.app.qr.model.ResampleDitherMode.FLOYD_STEINBERG)
    resampleDitherSwitch?.setOnCheckedChangeListener { _, isChecked ->
        if (isProgrammaticUiUpdate) return@setOnCheckedChangeListener
        vm.updateResampleDitherMode(
            if (isChecked) com.veilframe.app.qr.model.ResampleDitherMode.FLOYD_STEINBERG
            else com.veilframe.app.qr.model.ResampleDitherMode.STOCHASTIC_EF
        )
    }

    val initMinVer = vm.state.value.resampleMinVersion.coerceIn(1, 10)
    resampleMinVersionSlider?.value = initMinVer.toFloat()
    val initMods = initMinVer * 4 + 17
    resampleMinVersionLabel?.text = "V$initMinVer (${initMods}x${initMods})"
    resampleMinVersionSlider?.addOnChangeListener { _, value, fromUser ->
        if (!fromUser || isProgrammaticUiUpdate) return@addOnChangeListener
        val v = value.toInt().coerceIn(1, 10)
        val mods = v * 4 + 17
        resampleMinVersionLabel?.text = "V$v (${mods}x${mods})"
        vm.updateResampleMinVersion(v)
    }

    // CORE GEOMETRY Controls
    val dataShapeSpinner = view.findViewById<Spinner>(R.id.qr_data_shape_spinner)
    val dataScaleLabel = view.findViewById<TextView>(R.id.qr_data_scale_label)
    val dataScaleSlider = view.findViewById<Slider>(R.id.qr_data_scale_slider)
    val finderShapeSpinner = view.findViewById<Spinner>(R.id.qr_finder_shape_spinner)
    val positionSizeLabel = view.findViewById<TextView>(R.id.qr_position_size_label)
    val positionSizeSlider = view.findViewById<Slider>(R.id.qr_position_size_slider)
    val finderOuterColorBtn = view.findViewById<MaterialButton>(R.id.qr_finder_outer_color_btn)
    val finderInnerColorBtn = view.findViewById<MaterialButton>(R.id.qr_finder_inner_color_btn)

    val timingShapeSpinner = view.findViewById<Spinner>(R.id.qr_timing_shape_spinner)
    val timingSizeLabel = view.findViewById<TextView>(R.id.qr_timing_size_label)
    val timingSizeSlider = view.findViewById<Slider>(R.id.qr_timing_size_slider)
    val timingColorBtn = view.findViewById<MaterialButton>(R.id.qr_timing_color_btn)
    val timingOnlyWhiteSwitch = view.findViewById<MaterialSwitch>(R.id.qr_timing_only_white_switch)

    val alignShapeSpinner = view.findViewById<Spinner>(R.id.qr_align_shape_spinner)
    val alignSizeLabel = view.findViewById<TextView>(R.id.qr_align_size_label)
    val alignSizeSlider = view.findViewById<Slider>(R.id.qr_align_size_slider)
    val alignColorBtn = view.findViewById<MaterialButton>(R.id.qr_align_color_btn)
    val alignOnlyWhiteSwitch = view.findViewById<MaterialSwitch>(R.id.qr_align_only_white_switch)

    val quietZoneLabel = view.findViewById<TextView>(R.id.qr_quiet_zone_label)
    val quietZoneSlider = view.findViewById<Slider>(R.id.qr_quiet_zone_slider)
    val asymmetricQzSwitch = view.findViewById<MaterialSwitch>(R.id.qr_asymmetric_qz_switch)
    val containerAsymmetricQz = view.findViewById<LinearLayout>(R.id.container_asymmetric_qz)
    val qzLeftLabel = view.findViewById<TextView>(R.id.qr_qz_left_label)
    val qzLeftSlider = view.findViewById<Slider>(R.id.qr_qz_left_slider)
    val qzTopLabel = view.findViewById<TextView>(R.id.qr_qz_top_label)
    val qzTopSlider = view.findViewById<Slider>(R.id.qr_qz_top_slider)
    val qzRightLabel = view.findViewById<TextView>(R.id.qr_qz_right_label)
    val qzRightSlider = view.findViewById<Slider>(R.id.qr_qz_right_slider)
    val qzBottomLabel = view.findViewById<TextView>(R.id.qr_qz_bottom_label)
    val qzBottomSlider = view.findViewById<Slider>(R.id.qr_qz_bottom_slider)

    val supportedShapes = listOf(
        "Square" to ModuleShape.SQUARE,
        "Rounded" to ModuleShape.ROUNDED,
        "Circle" to ModuleShape.CIRCLE,
        "Dot" to ModuleShape.DOT,
        "Pill" to ModuleShape.PILL,
        "Diamond" to ModuleShape.DIAMOND,
        "Hexagon" to ModuleShape.HEX,
        "Squircle" to ModuleShape.SQUIRCLE,
        "Star" to ModuleShape.STAR
    )
    val shapeLabels = supportedShapes.map { it.first }

    dataShapeSpinner?.adapter = createDropdownAdapter(shapeLabels)
    val currentDataShapeIdx = supportedShapes.indexOfFirst { it.second == vm.state.value.dataShape }.coerceAtLeast(0)
    dataShapeSpinner?.setSelection(currentDataShapeIdx)
    dataShapeSpinner?.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
            if (isProgrammaticUiUpdate) return
            val shape = supportedShapes[pos].second
            if (vm.state.value.dataShape != shape) {
                vm.updateDataShape(shape)
            }
        }
        override fun onNothingSelected(p: AdapterView<*>?) {}
    }

    dataScaleSlider?.value = vm.state.value.dataScale.coerceIn(0.1f, 1.0f)
    dataScaleLabel?.text = String.format(Locale.US, "Data Module Scale: %d%%", (vm.state.value.dataScale * 100).toInt())
    dataScaleSlider?.addOnChangeListener { _, value, fromUser ->
        if (fromUser) {
            vm.updateDataScale(value)
            dataScaleLabel?.text = String.format(Locale.US, "Data Module Scale: %d%%", (value * 100).toInt())
        }
    }

    val finderStyles = listOf(
        "Classic" to FinderStyle.CLASSIC,
        "Rounded" to FinderStyle.ROUNDED,
        "Circle" to FinderStyle.CIRCLE,
        "Soft" to FinderStyle.SOFT,
        "Frame" to FinderStyle.FRAME,
        "Planets" to FinderStyle.PLANETS,
        "DSJ" to FinderStyle.DSJ
    )
    val finderLabels = finderStyles.map { it.first }
    finderShapeSpinner?.adapter = createDropdownAdapter(finderLabels)
    val currentFinderIdx = finderStyles.indexOfFirst { it.second == vm.state.value.finderStyle }.coerceAtLeast(0)
    finderShapeSpinner?.setSelection(currentFinderIdx)
    finderShapeSpinner?.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
            if (isProgrammaticUiUpdate) return
            val style = finderStyles[pos].second
            if (vm.state.value.finderStyle != style) {
                vm.updateFinderStyle(style)
            }
        }
        override fun onNothingSelected(p: AdapterView<*>?) {}
    }

    positionSizeSlider?.value = vm.state.value.positionSize.coerceIn(0.5f, 1.5f)
    positionSizeLabel?.text = String.format(Locale.US, "Finder / Position Size: %d%%", (vm.state.value.positionSize * 100).toInt())
    positionSizeSlider?.addOnChangeListener { _, value, fromUser ->
        if (fromUser) {
            vm.updatePositionSize(value)
            positionSizeLabel?.text = String.format(Locale.US, "Finder / Position Size: %d%%", (value * 100).toInt())
        }
    }

    finderOuterColorBtn?.setOnClickListener {
        pickColor(vm.state.value.finderOuterColor ?: vm.state.value.foreground) {
            vm.updateFinderColors(outer = it, inner = vm.state.value.finderInnerColor)
        }
    }
    finderInnerColorBtn?.setOnClickListener {
        pickColor(vm.state.value.finderInnerColor ?: vm.state.value.foreground) {
            vm.updateFinderColors(outer = vm.state.value.finderOuterColor, inner = it)
        }
    }

    timingShapeSpinner?.adapter = createDropdownAdapter(shapeLabels)
    val currentTimingShapeIdx = supportedShapes.indexOfFirst { it.second == vm.state.value.timingShape }.coerceAtLeast(0)
    timingShapeSpinner?.setSelection(currentTimingShapeIdx)
    timingShapeSpinner?.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
            if (isProgrammaticUiUpdate) return
            val shape = supportedShapes[pos].second
            if (vm.state.value.timingShape != shape) {
                vm.updateTimingShape(shape)
            }
        }
        override fun onNothingSelected(p: AdapterView<*>?) {}
    }

    timingSizeSlider?.value = vm.state.value.timingSize.coerceIn(0.2f, 1.5f)
    timingSizeLabel?.text = String.format(Locale.US, "Timing Pattern Size: %d%%", (vm.state.value.timingSize * 100).toInt())
    timingSizeSlider?.addOnChangeListener { _, value, fromUser ->
        if (fromUser) {
            vm.updateTimingSize(value)
            timingSizeLabel?.text = String.format(Locale.US, "Timing Pattern Size: %d%%", (value * 100).toInt())
        }
    }

    timingColorBtn?.setOnClickListener {
        pickColor(vm.state.value.timingColor ?: vm.state.value.foreground) {
            vm.updateTimingColor(it)
        }
    }
    timingOnlyWhiteSwitch?.isChecked = vm.state.value.timingOnlyWhite
    timingOnlyWhiteSwitch?.setOnCheckedChangeListener { _, isChecked -> vm.updateTimingOnlyWhite(isChecked) }

    alignShapeSpinner?.adapter = createDropdownAdapter(shapeLabels)
    val currentAlignShapeIdx = supportedShapes.indexOfFirst { it.second == vm.state.value.alignShape }.coerceAtLeast(0)
    alignShapeSpinner?.setSelection(currentAlignShapeIdx)
    alignShapeSpinner?.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
            if (isProgrammaticUiUpdate) return
            val shape = supportedShapes[pos].second
            if (vm.state.value.alignShape != shape) {
                vm.updateAlignShape(shape)
            }
        }
        override fun onNothingSelected(p: AdapterView<*>?) {}
    }

    alignSizeSlider?.value = vm.state.value.alignSize.coerceIn(0.2f, 1.5f)
    alignSizeLabel?.text = String.format(Locale.US, "Alignment Pattern Size: %d%%", (vm.state.value.alignSize * 100).toInt())
    alignSizeSlider?.addOnChangeListener { _, value, fromUser ->
        if (fromUser) {
            vm.updateAlignSize(value)
            alignSizeLabel?.text = String.format(Locale.US, "Alignment Pattern Size: %d%%", (value * 100).toInt())
        }
    }

    alignColorBtn?.setOnClickListener {
        pickColor(vm.state.value.alignmentColor ?: vm.state.value.foreground) {
            vm.updateAlignmentColor(it)
        }
    }
    alignOnlyWhiteSwitch?.isChecked = vm.state.value.alignOnlyWhite
    alignOnlyWhiteSwitch?.setOnCheckedChangeListener { _, isChecked -> vm.updateAlignOnlyWhite(isChecked) }

    val isCustomQuietZone = vm.state.value.quietZoneChoice != null
    val currentQuietZone = vm.resolveEffectiveQuietZone()
    quietZoneSlider?.value = currentQuietZone.toFloat().coerceIn(0.0f, 10.0f)
    quietZoneLabel?.text = if (isCustomQuietZone) "Quiet Zone Margin: " + currentQuietZone + " modules (Custom)" else "Quiet Zone Margin: " + currentQuietZone + " modules (Default)"
    quietZoneSlider?.addOnChangeListener { _, value, fromUser ->
        if (fromUser) {
            val qz = value.toInt()
            vm.updateQuietZone(qz)
            quietZoneLabel?.text = "Quiet Zone Margin: " + qz + " modules (Custom)"
        }
    }

    asymmetricQzSwitch?.isChecked = vm.state.value.useAsymmetricQuietZone
    containerAsymmetricQz?.visibility = if (vm.state.value.useAsymmetricQuietZone) View.VISIBLE else View.GONE
    quietZoneSlider?.isEnabled = !vm.state.value.useAsymmetricQuietZone

    qzLeftSlider?.value = vm.state.value.quietZoneLeft.coerceIn(0.0f, 10.0f)
    qzLeftLabel?.text = String.format(Locale.US, "Left Margin: %.1f modules", vm.state.value.quietZoneLeft)
    qzTopSlider?.value = vm.state.value.quietZoneTop.coerceIn(0.0f, 10.0f)
    qzTopLabel?.text = String.format(Locale.US, "Top Margin: %.1f modules", vm.state.value.quietZoneTop)
    qzRightSlider?.value = vm.state.value.quietZoneRight.coerceIn(0.0f, 10.0f)
    qzRightLabel?.text = String.format(Locale.US, "Right Margin: %.1f modules", vm.state.value.quietZoneRight)
    qzBottomSlider?.value = vm.state.value.quietZoneBottom.coerceIn(0.0f, 10.0f)
    qzBottomLabel?.text = String.format(Locale.US, "Bottom Margin: %.1f modules", vm.state.value.quietZoneBottom)

    fun updateAsymmetricMargins() {
        val enabled = asymmetricQzSwitch?.isChecked ?: false
        val l = qzLeftSlider?.value ?: 4f
        val t = qzTopSlider?.value ?: 4f
        val r = qzRightSlider?.value ?: 4f
        val b = qzBottomSlider?.value ?: 4f
        vm.updateAsymmetricQuietZone(enabled, l, t, r, b)
    }

    asymmetricQzSwitch?.setOnCheckedChangeListener { _, isChecked ->
        containerAsymmetricQz?.visibility = if (isChecked) View.VISIBLE else View.GONE
        quietZoneSlider?.isEnabled = !isChecked
        updateAsymmetricMargins()
    }

    qzLeftSlider?.addOnChangeListener { _, value, fromUser ->
        if (fromUser) {
            qzLeftLabel?.text = String.format(Locale.US, "Left Margin: %.1f modules", value)
            updateAsymmetricMargins()
        }
    }
    qzTopSlider?.addOnChangeListener { _, value, fromUser ->
        if (fromUser) {
            qzTopLabel?.text = String.format(Locale.US, "Top Margin: %.1f modules", value)
            updateAsymmetricMargins()
        }
    }
    qzRightSlider?.addOnChangeListener { _, value, fromUser ->
        if (fromUser) {
            qzRightLabel?.text = String.format(Locale.US, "Right Margin: %.1f modules", value)
            updateAsymmetricMargins()
        }
    }
    qzBottomSlider?.addOnChangeListener { _, value, fromUser ->
        if (fromUser) {
            qzBottomLabel?.text = String.format(Locale.US, "Bottom Margin: %.1f modules", value)
            updateAsymmetricMargins()
        }
    }

    // Gradient Effects Card
    val gradientTypeSpinner = view.findViewById<Spinner>(R.id.qr_gradient_type_spinner)
    val gradientStartColorBtn = view.findViewById<MaterialButton>(R.id.qr_gradient_start_color_btn)
    val gradientEndColorBtn = view.findViewById<MaterialButton>(R.id.qr_gradient_end_color_btn)
    val gradientClearBtn = view.findViewById<MaterialButton>(R.id.qr_gradient_clear_btn)

    val gradientTypes = listOf(
        "None" to GradientType.NONE,
        "Linear" to GradientType.LINEAR,
        "Radial" to GradientType.RADIAL,
        "Sweep" to GradientType.SWEEP
    )
    val gradientLabels = gradientTypes.map { it.first }
    gradientTypeSpinner?.adapter = createDropdownAdapter(gradientLabels)
    val currentGradIdx = gradientTypes.indexOfFirst { it.second == vm.state.value.gradientType }.coerceAtLeast(0)
    gradientTypeSpinner?.setSelection(currentGradIdx)
    gradientTypeSpinner?.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
            if (isProgrammaticUiUpdate) return
            val gType = gradientTypes[pos].second
            if (vm.state.value.gradientType != gType) {
                vm.updateGradient(start = vm.state.value.gradientStart, end = vm.state.value.gradientEnd, type = gType)
            }
        }
        override fun onNothingSelected(p: AdapterView<*>?) {}
    }

    gradientStartColorBtn?.setOnClickListener {
        pickColor(vm.state.value.gradientStart ?: vm.state.value.foreground) {
            val gType = if (vm.state.value.gradientType == GradientType.NONE) GradientType.LINEAR else vm.state.value.gradientType
            vm.updateGradient(start = it, end = vm.state.value.gradientEnd ?: vm.state.value.foreground, type = gType)
        }
    }
    gradientEndColorBtn?.setOnClickListener {
        pickColor(vm.state.value.gradientEnd ?: vm.state.value.foreground) {
            val gType = if (vm.state.value.gradientType == GradientType.NONE) GradientType.LINEAR else vm.state.value.gradientType
            vm.updateGradient(start = vm.state.value.gradientStart ?: vm.state.value.foreground, end = it, type = gType)
        }
    }
    gradientClearBtn?.setOnClickListener {
        vm.updateGradient(start = null, end = null, type = GradientType.NONE)
        gradientTypeSpinner?.setSelection(0)
    }

    // Backdrop & Frame Controls Card
    val backdropColorBtn = view.findViewById<MaterialButton>(R.id.qr_backdrop_color_btn)
    val backdropImageBtn = view.findViewById<MaterialButton>(R.id.qr_backdrop_image_btn)
    val backdropImageRemoveBtn = view.findViewById<MaterialButton>(R.id.qr_backdrop_image_remove_btn)
    val backdropRadiusLabel = view.findViewById<TextView>(R.id.qr_backdrop_radius_label)
    val backdropRadiusSlider = view.findViewById<Slider>(R.id.qr_backdrop_radius_slider)
    val backdropImageAlphaLabel = view.findViewById<TextView>(R.id.qr_backdrop_image_alpha_label)
    val backdropImageAlphaSlider = view.findViewById<Slider>(R.id.qr_backdrop_image_alpha_slider)
    val backdropScaleSpinner = view.findViewById<Spinner>(R.id.qr_backdrop_scale_spinner)

    backdropColorBtn?.setOnClickListener {
        pickColor(vm.state.value.backdropColor ?: vm.state.value.background) {
            vm.updateBackdropColor(it)
        }
    }
    backdropImageBtn?.setOnClickListener {
        (activity as? MainActivity)?.launchers?.launchQrBackdropPicker()
    }
    backdropImageRemoveBtn?.setOnClickListener { retireMediaImport(QrMediaSlot.BACKDROP); vm.updateBackdropImage(null) }

    backdropRadiusSlider?.value = vm.state.value.backdropCornerRadius.coerceIn(0.0f, 64.0f)
    backdropRadiusLabel?.text = String.format(Locale.US, "Frame Corner Radius: %.0fdp", vm.state.value.backdropCornerRadius)
    backdropRadiusSlider?.addOnChangeListener { _, value, fromUser ->
        if (fromUser) {
            vm.updateBackdropRadius(value)
            backdropRadiusLabel?.text = String.format(Locale.US, "Frame Corner Radius: %.0fdp", value)
        }
    }

    val currentAlphaPct = (vm.state.value.backdropImageAlpha * 100f).toInt().coerceIn(0, 100)
    backdropImageAlphaSlider?.value = currentAlphaPct.toFloat()
    backdropImageAlphaLabel?.text = "Backdrop Image Opacity: " + currentAlphaPct + "%"
    backdropImageAlphaSlider?.addOnChangeListener { _, value, fromUser ->
        if (fromUser) {
            vm.updateBackdropImageAlpha(value / 100f)
            backdropImageAlphaLabel?.text = "Backdrop Image Opacity: " + value.toInt() + "%"
        }
    }

    backdropScaleSpinner?.adapter = createDropdownAdapter(scaleOptions)
    val currentBackdropScaleIdx = scaleEnums.indexOf(vm.state.value.backdropImageScaleMode).coerceAtLeast(0)
    backdropScaleSpinner?.setSelection(currentBackdropScaleIdx)
    backdropScaleSpinner?.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
            vm.updateBackdropScaleMode(scaleEnums[pos.coerceIn(0, scaleEnums.size - 1)])
        }
        override fun onNothingSelected(p: AdapterView<*>?) {}
    }

    // Expanded Logo Card Controls
    val logoShapeSpinner = view.findViewById<Spinner>(R.id.qr_logo_shape_spinner)
    val logoAlphaLabel = view.findViewById<TextView>(R.id.qr_logo_alpha_label)
    val logoAlphaSlider = view.findViewById<Slider>(R.id.qr_logo_alpha_slider)
    val logoBorderWidthLabel = view.findViewById<TextView>(R.id.qr_logo_border_width_label)
    val logoBorderWidthSlider = view.findViewById<Slider>(R.id.qr_logo_border_width_slider)
    val logoBorderColorBtn = view.findViewById<MaterialButton>(R.id.qr_logo_border_color_btn)
    val logoScaleModeSpinner = view.findViewById<Spinner>(R.id.qr_logo_scale_mode_spinner)

    val logoShapes = listOf(
        "Squircle" to LogoShape.SQUIRCLE,
        "Circle" to LogoShape.CIRCLE,
        "Square" to LogoShape.SQUARE
    )
    val logoShapeLabels = logoShapes.map { it.first }
    logoShapeSpinner?.adapter = createDropdownAdapter(logoShapeLabels)
    val currentLogoShapeIdx = logoShapes.indexOfFirst { it.second == vm.state.value.logoShape }.coerceAtLeast(0)
    logoShapeSpinner?.setSelection(currentLogoShapeIdx)
    logoShapeSpinner?.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
            val shape = logoShapes[pos].second
            if (vm.state.value.logoShape != shape) {
                vm.updateLogoShape(shape)
            }
        }
        override fun onNothingSelected(p: AdapterView<*>?) {}
    }

    val currentLogoAlphaPct = (vm.state.value.logoAlpha * 100f).toInt().coerceIn(10, 100)
    logoAlphaSlider?.value = currentLogoAlphaPct.toFloat()
    logoAlphaLabel?.text = "Logo Opacity: " + currentLogoAlphaPct + "%"
    logoAlphaSlider?.addOnChangeListener { _, value, fromUser ->
        if (fromUser) {
            vm.updateLogoAlpha(value / 100f)
            logoAlphaLabel?.text = "Logo Opacity: " + value.toInt() + "%"
        }
    }

    logoBorderWidthSlider?.value = vm.state.value.logoBorderWidth.coerceIn(0.0f, 32.0f)
    logoBorderWidthLabel?.text = String.format(Locale.US, "Border Width: %.0fdp", vm.state.value.logoBorderWidth)
    logoBorderWidthSlider?.addOnChangeListener { _, value, fromUser ->
        if (fromUser) {
            vm.updateLogoBorderWidth(value)
            logoBorderWidthLabel?.text = String.format(Locale.US, "Border Width: %.0fdp", value)
        }
    }

    logoBorderColorBtn?.setOnClickListener {
        pickColor(vm.state.value.logoBorderColor ?: vm.state.value.background) {
            vm.updateLogoBorderColor(it)
        }
    }

    logoScaleModeSpinner?.adapter = createDropdownAdapter(scaleOptions)
    val currentLogoScaleIdx = scaleEnums.indexOf(vm.state.value.logoScaleMode).coerceAtLeast(0)
    logoScaleModeSpinner?.setSelection(currentLogoScaleIdx)
    logoScaleModeSpinner?.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
            vm.updateLogoScaleMode(scaleEnums[pos.coerceIn(0, scaleEnums.size - 1)])
        }
        override fun onNothingSelected(p: AdapterView<*>?) {}
    }

}
