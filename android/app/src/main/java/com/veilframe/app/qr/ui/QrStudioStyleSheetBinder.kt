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

internal fun QrStudioController.bindGenerateStyleControls(view: View) {
    val styleChipGroup = view.findViewById<ChipGroup>(R.id.qr_style_chip_group)
    val ecSpinner = view.findViewById<Spinner>(R.id.qr_ec_spinner)
    val resSpinner = view.findViewById<Spinner>(R.id.qr_resolution_spinner)
    val removeBgBtn = view.findViewById<MaterialButton>(R.id.qr_remove_bg_btn)
    val bgOpacitySlider = view.findViewById<Slider>(R.id.qr_bg_opacity_slider)
    val bgOpacityLabel = view.findViewById<TextView>(R.id.qr_bg_opacity_label)
    val removeLogoBtn = view.findViewById<MaterialButton>(R.id.qr_remove_logo_btn)
    val logoSizeSlider = view.findViewById<Slider>(R.id.qr_logo_size_slider)
    val logoSizeLabel = view.findViewById<TextView>(R.id.qr_logo_size_label)
    val removeSourceBtn = view.findViewById<MaterialButton>(R.id.qr_remove_source_img_btn)
    val sourceContrastSlider = view.findViewById<Slider>(R.id.qr_source_contrast_slider)
    val sourceContrastLabel = view.findViewById<TextView>(R.id.qr_source_contrast_label)
    val sourceExposureSlider = view.findViewById<Slider>(R.id.qr_source_exposure_slider)
    val sourceExposureLabel = view.findViewById<TextView>(R.id.qr_source_exposure_label)
    val sourceOpacitySlider = view.findViewById<Slider>(R.id.qr_source_opacity_slider)
    val sourceOpacityLabel = view.findViewById<TextView>(R.id.qr_source_opacity_label)
    val resampleBackdropSwitch = view.findViewById<MaterialSwitch>(R.id.qr_resample_backdrop_switch)
    val resampleBackdropOpacitySlider = view.findViewById<Slider>(R.id.qr_resample_backdrop_opacity_slider)
    val resampleBackdropOpacityLabel = view.findViewById<TextView>(R.id.qr_resample_backdrop_opacity_label)
    val resampleSeedBtn = view.findViewById<MaterialButton>(R.id.qr_resample_seed_btn)
    val chooseBgRequiredBtn = view.findViewById<MaterialButton>(R.id.qr_choose_bg_required_btn)
    val imageAllowTransparentSwitch = view.findViewById<MaterialSwitch>(R.id.qr_image_allow_transparent_switch)
    val imageDataScaleSlider = view.findViewById<Slider>(R.id.qr_image_data_scale_slider)
    val imageDataScaleLabel = view.findViewById<TextView>(R.id.qr_image_data_scale_label)

    // Style Selector Chips
    val styleToChipId = mapOf<QrStyle, Int>(
        QrStyle.BASIC to R.id.chip_style_basic,
        QrStyle.BUBBLE to R.id.chip_style_bubble,
        QrStyle.D25 to R.id.chip_style_d25,
        QrStyle.DSJ to R.id.chip_style_dsj,
        QrStyle.LINE to R.id.chip_style_line,
        QrStyle.RANDOM_RECTANGLE to R.id.chip_style_random_rect,
        QrStyle.IMAGE to R.id.chip_style_image,
        QrStyle.IMAGE_FILL to R.id.chip_style_image_fill,
        QrStyle.IMAGE_RESAMPLE to R.id.chip_style_image_resample,
        QrStyle.FUNCTION to R.id.chip_style_func,
        QrStyle.STYLE_FUNCTION to R.id.chip_style_style_func,
        QrStyle.CONNECTED_ORGANIC to R.id.chip_style_composite
    )
    val chipIdToStyle = styleToChipId.entries.associate { (k, v) -> v to k }

    styleToChipId[vm.state.value.style]?.let { chipId ->
        styleChipGroup?.check(chipId)
    }
    styleChipGroup?.setOnCheckedStateChangeListener { _, checkedIds ->
        if (isProgrammaticUiUpdate) return@setOnCheckedStateChangeListener
        val checkedId = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
        val selectedStyle = chipIdToStyle[checkedId] ?: return@setOnCheckedStateChangeListener
        if (vm.state.value.style != selectedStyle) {
            vm.updateStyle(selectedStyle)
        }
    }

    // Style Settings Containers & Sliders
    val d25DepthSlider = view.findViewById<Slider>(R.id.qr_d25_depth_slider)
    val d25DepthLabel = view.findViewById<TextView>(R.id.qr_d25_depth_label)
    val d25PosDepthSlider = view.findViewById<Slider>(R.id.qr_d25_pos_depth_slider)
    val d25PosDepthLabel = view.findViewById<TextView>(R.id.qr_d25_pos_depth_label)
    val d25AngleSlider = view.findViewById<Slider>(R.id.qr_d25_angle_slider)
    val d25AngleLabel = view.findViewById<TextView>(R.id.qr_d25_angle_label)

    d25DepthSlider.setSnappedValue(vm.state.value.d25Depth)
    d25DepthLabel?.text = String.format(Locale.US, "Body 3D Depth: %.2fx", vm.state.value.d25Depth)
    d25DepthSlider?.addOnChangeListener { _, value, fromUser ->
        if (fromUser) {
            vm.updateD25Depth(value)
            d25DepthLabel?.text = String.format(Locale.US, "Body 3D Depth: %.2fx", value)
        }
    }

    d25PosDepthSlider.setSnappedValue(vm.state.value.d25PositionDepth)
    d25PosDepthLabel?.text = String.format(Locale.US, "Finder 3D Depth: %.2fx", vm.state.value.d25PositionDepth)
    d25PosDepthSlider?.addOnChangeListener { _, value, fromUser ->
        if (fromUser) {
            vm.updateD25PositionDepth(value)
            d25PosDepthLabel?.text = String.format(Locale.US, "Finder 3D Depth: %.2fx", value)
        }
    }

    d25AngleSlider.setSnappedValue(vm.state.value.d25Angle)
    d25AngleLabel?.text = String.format(Locale.US, "Projection Angle: %.0f°", vm.state.value.d25Angle)
    d25AngleSlider?.addOnChangeListener { _, value, fromUser ->
        if (fromUser) {
            vm.updateD25Angle(value)
            d25AngleLabel?.text = String.format(Locale.US, "Projection Angle: %.0f°", value)
        }
    }

    val d25TopColorBtn = view.findViewById<MaterialButton>(R.id.qr_d25_top_color_btn)
    val d25LeftColorBtn = view.findViewById<MaterialButton>(R.id.qr_d25_left_color_btn)
    val d25RightColorBtn = view.findViewById<MaterialButton>(R.id.qr_d25_right_color_btn)

    d25TopColorBtn?.setOnClickListener {
        pickColor(vm.state.value.d25TopColor ?: vm.state.value.foreground) {
            vm.updateD25TopColor(it)
        }
    }
    d25LeftColorBtn?.setOnClickListener {
        pickColor(vm.state.value.d25LeftColor) {
            vm.updateD25Colors(leftColor = it, rightColor = vm.state.value.d25RightColor)
        }
    }
    d25RightColorBtn?.setOnClickListener {
        pickColor(vm.state.value.d25RightColor) {
            vm.updateD25Colors(leftColor = vm.state.value.d25LeftColor, rightColor = it)
        }
    }

    // LINE controls
    val lineDirGroup = view.findViewById<ChipGroup>(R.id.qr_line_direction_group)
    val lineVariantGroup = view.findViewById<ChipGroup>(R.id.qr_line_variant_group)
    val lineThicknessSlider = view.findViewById<Slider>(R.id.qr_line_thickness_slider)
    val lineThicknessLabel = view.findViewById<TextView>(R.id.qr_line_thickness_label)

    val dirChipId = when (vm.state.value.lineDirection) {
        LineDirection.HORIZONTAL -> R.id.chip_line_dir_x
        LineDirection.VERTICAL -> R.id.chip_line_dir_y
        LineDirection.CROSS -> R.id.chip_line_dir_cross
        LineDirection.LOOPBACK, LineDirection.LOOP -> R.id.chip_line_dir_loopback
        LineDirection.TOP_LEFT_TO_BOTTOM_RIGHT, LineDirection.DIAGONAL_FORWARD -> R.id.chip_line_dir_tl_br
        LineDirection.TOP_RIGHT_TO_BOTTOM_LEFT, LineDirection.DIAGONAL_BACKWARD -> R.id.chip_line_dir_tr_bl
        LineDirection.X -> R.id.chip_line_dir_x_pattern
    }
    lineDirGroup?.check(dirChipId)
    lineDirGroup?.setOnCheckedStateChangeListener { _, checkedIds ->
        if (isProgrammaticUiUpdate) return@setOnCheckedStateChangeListener
        val id = checkedIds.firstOrNull() ?: R.id.chip_line_dir_x
        val dir = when (id) {
            R.id.chip_line_dir_x -> LineDirection.HORIZONTAL
            R.id.chip_line_dir_y -> LineDirection.VERTICAL
            R.id.chip_line_dir_cross -> LineDirection.CROSS
            R.id.chip_line_dir_loopback -> LineDirection.LOOPBACK
            R.id.chip_line_dir_tl_br -> LineDirection.TOP_LEFT_TO_BOTTOM_RIGHT
            R.id.chip_line_dir_tr_bl -> LineDirection.TOP_RIGHT_TO_BOTTOM_LEFT
            R.id.chip_line_dir_x_pattern -> LineDirection.X
            else -> LineDirection.HORIZONTAL
        }
        vm.updateLineDirection(dir)
    }

    val variantChipId = if (vm.state.value.lineVariant == LineVariant.CIRCUIT) R.id.chip_line_variant_circuit else R.id.chip_line_variant_standard
    lineVariantGroup?.check(variantChipId)
    lineVariantGroup?.setOnCheckedStateChangeListener { _, checkedIds ->
        if (isProgrammaticUiUpdate) return@setOnCheckedStateChangeListener
        val id = checkedIds.firstOrNull() ?: R.id.chip_line_variant_standard
        val variant = if (id == R.id.chip_line_variant_circuit) LineVariant.CIRCUIT else LineVariant.EF
        vm.updateLineVariant(variant)
    }

    lineThicknessSlider.setSnappedValue(vm.state.value.lineThickness)
    lineThicknessLabel?.text = String.format(Locale.US, "Line Thickness: %.2f", vm.state.value.lineThickness)
    lineThicknessSlider?.addOnChangeListener { _, value, fromUser ->
        if (fromUser) {
            vm.updateLineThickness(value)
            lineThicknessLabel?.text = String.format(Locale.US, "Line Thickness: %.2f", value)
        }
    }

    val lineColorBtn = view.findViewById<MaterialButton>(R.id.qr_line_color_btn)
    val lineHColorBtn = view.findViewById<MaterialButton>(R.id.qr_line_h_color_btn)
    val lineVColorBtn = view.findViewById<MaterialButton>(R.id.qr_line_v_color_btn)
    val lineAccentRingsSwitch = view.findViewById<MaterialSwitch>(R.id.qr_line_accent_rings_switch)
    val lineCircuitBridgesSwitch = view.findViewById<MaterialSwitch>(R.id.qr_line_circuit_bridges_switch)

    lineColorBtn?.setOnClickListener {
        pickColor(vm.state.value.lineColor ?: vm.state.value.foreground) {
            vm.updateLineColors(lineColor = it, hColor = vm.state.value.lineHorizontalColor, vColor = vm.state.value.lineVerticalColor)
        }
    }
    lineHColorBtn?.setOnClickListener {
        pickColor(vm.state.value.lineHorizontalColor ?: vm.state.value.foreground) {
            vm.updateLineColors(lineColor = vm.state.value.lineColor, hColor = it, vColor = vm.state.value.lineVerticalColor)
        }
    }
    lineVColorBtn?.setOnClickListener {
        pickColor(vm.state.value.lineVerticalColor ?: vm.state.value.foreground) {
            vm.updateLineColors(lineColor = vm.state.value.lineColor, hColor = vm.state.value.lineHorizontalColor, vColor = it)
        }
    }
    lineAccentRingsSwitch?.isChecked = vm.state.value.lineAccentRings
    lineAccentRingsSwitch?.setOnCheckedChangeListener { _, isChecked ->
        if (!isProgrammaticUiUpdate) vm.updateLineAccentRings(isChecked)
    }
    lineCircuitBridgesSwitch?.isChecked = vm.state.value.lineCircuitBridges
    lineCircuitBridgesSwitch?.setOnCheckedChangeListener { _, isChecked ->
        if (!isProgrammaticUiUpdate) vm.updateLineCircuitBridges(isChecked)
    }

    // DSJ controls
    val dsjLineSlider = view.findViewById<Slider>(R.id.qr_dsj_line_slider)
    val dsjLineLabel = view.findViewById<TextView>(R.id.qr_dsj_line_label)
    val dsjXSlider = view.findViewById<Slider>(R.id.qr_dsj_x_slider)
    val dsjXLabel = view.findViewById<TextView>(R.id.qr_dsj_x_label)
    val dsjHColorBtn = view.findViewById<MaterialButton>(R.id.qr_dsj_h_color_btn)
    val dsjVColorBtn = view.findViewById<MaterialButton>(R.id.qr_dsj_v_color_btn)
    val dsjXColorBtn = view.findViewById<MaterialButton>(R.id.qr_dsj_x_color_btn)

    dsjLineSlider?.value = vm.state.value.dsjLineSize.coerceIn(0.3f, 1.0f)
    dsjLineLabel?.text = String.format(Locale.US, "Cross Arm Size: %.2f", vm.state.value.dsjLineSize)
    dsjLineSlider?.addOnChangeListener { _, value, fromUser ->
        if (fromUser) {
            vm.updateDsjLineSize(value)
            dsjLineLabel?.text = String.format(Locale.US, "Cross Arm Size: %.2f", value)
        }
    }

    dsjXSlider?.value = vm.state.value.dsjXSize.coerceIn(0.3f, 1.0f)
    dsjXLabel?.text = String.format(Locale.US, "Center X Size: %.2f", vm.state.value.dsjXSize)
    dsjXSlider?.addOnChangeListener { _, value, fromUser ->
        if (fromUser) {
            vm.updateDsjXSize(value)
            dsjXLabel?.text = String.format(Locale.US, "Center X Size: %.2f", value)
        }
    }

    dsjHColorBtn?.setOnClickListener {
        pickColor(vm.state.value.dsjHorizontalColor) {
            vm.updateDsjColors(hColor = it, vColor = vm.state.value.dsjVerticalColor, xColor = vm.state.value.dsjXColor)
        }
    }
    dsjVColorBtn?.setOnClickListener {
        pickColor(vm.state.value.dsjVerticalColor) {
            vm.updateDsjColors(hColor = vm.state.value.dsjHorizontalColor, vColor = it, xColor = vm.state.value.dsjXColor)
        }
    }
    dsjXColorBtn?.setOnClickListener {
        pickColor(vm.state.value.dsjXColor) {
            vm.updateDsjColors(hColor = vm.state.value.dsjHorizontalColor, vColor = vm.state.value.dsjVerticalColor, xColor = it)
        }
    }

    // RANDOM RECT controls
    val randomJitterScaleSlider = view.findViewById<Slider>(R.id.qr_random_jitter_scale_slider)
    val randomJitterScaleLabel = view.findViewById<TextView>(R.id.qr_random_jitter_scale_label)
    val randomJitterOffsetSlider = view.findViewById<Slider>(R.id.qr_random_jitter_offset_slider)
    val randomJitterOffsetLabel = view.findViewById<TextView>(R.id.qr_random_jitter_offset_label)
    val randomJitterColorSlider = view.findViewById<Slider>(R.id.qr_random_jitter_color_slider)
    val randomJitterColorLabel = view.findViewById<TextView>(R.id.qr_random_jitter_color_label)
    val randomRectColorBtn = view.findViewById<MaterialButton>(R.id.qr_random_rect_color_btn)
    val randomSeedInput = view.findViewById<EditText>(R.id.qr_random_seed_input)
    val randomRectSeedBtn = view.findViewById<MaterialButton>(R.id.qr_random_rect_seed_btn)

    randomJitterScaleSlider?.value = vm.state.value.randomJitterScale.coerceIn(0.0f, 0.5f)
    randomJitterScaleLabel?.text = String.format(Locale.US, "Jitter Scale: %.2f", vm.state.value.randomJitterScale)
    randomJitterScaleSlider?.addOnChangeListener { _, value, fromUser ->
        if (fromUser) {
            vm.updateRandomJitter(scale = value, offset = vm.state.value.randomJitterOffset)
            randomJitterScaleLabel?.text = String.format(Locale.US, "Jitter Scale: %.2f", value)
        }
    }

    randomJitterOffsetSlider?.value = vm.state.value.randomJitterOffset.coerceIn(0.0f, 0.3f)
    randomJitterOffsetLabel?.text = String.format(Locale.US, "Jitter Offset: %.2f", vm.state.value.randomJitterOffset)
    randomJitterOffsetSlider?.addOnChangeListener { _, value, fromUser ->
        if (fromUser) {
            vm.updateRandomJitter(scale = vm.state.value.randomJitterScale, offset = value)
            randomJitterOffsetLabel?.text = String.format(Locale.US, "Jitter Offset: %.2f", value)
        }
    }

    randomJitterColorSlider?.value = vm.state.value.randomJitterColor.coerceIn(0.0f, 1.0f)
    randomJitterColorLabel?.text = String.format(Locale.US, "Color Jitter: %d%%", (vm.state.value.randomJitterColor * 100).toInt())
    randomJitterColorSlider?.addOnChangeListener { _, value, fromUser ->
        if (fromUser) {
            vm.updateRandomJitterColor(value)
            randomJitterColorLabel?.text = String.format(Locale.US, "Color Jitter: %d%%", (value * 100).toInt())
        }
    }

    randomRectColorBtn?.setOnClickListener {
        pickColor(vm.state.value.randomRectColor ?: vm.state.value.foreground) {
            vm.updateRandomRectColor(it)
        }
    }

    randomSeedInput?.setText(vm.state.value.randomRectSeed.toString())
    randomSeedInput?.addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        override fun afterTextChanged(s: Editable?) {
            val text = s?.toString()?.trim().orEmpty()
            text.toLongOrNull()?.let { seed ->
                if (vm.state.value.randomRectSeed != seed) {
                    vm.updateRandomRectSeed(seed)
                }
            }
        }
    })
    randomRectSeedBtn?.setOnClickListener {
        vm.randomizeRandomRectSeed()
        randomSeedInput?.setText(vm.state.value.randomRectSeed.toString())
        Toast.makeText(activity, "Randomized pattern seed", Toast.LENGTH_SHORT).show()
    }

    // BUBBLE controls
    val bubbleAmbientSwitch = view.findViewById<MaterialSwitch>(R.id.qr_bubble_ambient_switch)
    val bubbleDensitySlider = view.findViewById<Slider>(R.id.qr_bubble_density_slider)
    val bubbleDensityLabel = view.findViewById<TextView>(R.id.qr_bubble_density_label)
    val bubbleOutlineColorBtn = view.findViewById<MaterialButton>(R.id.qr_bubble_outline_color_btn)
    val bubbleCenterColorBtn = view.findViewById<MaterialButton>(R.id.qr_bubble_center_color_btn)
    val bubblePosColorBtn = view.findViewById<MaterialButton>(R.id.qr_bubble_pos_color_btn)

    bubbleAmbientSwitch?.isChecked = vm.state.value.bubbleAmbient
    bubbleAmbientSwitch?.setOnCheckedChangeListener { _, isChecked ->
        vm.updateBubbleCluster(ambient = isChecked, density = vm.state.value.bubbleDensity)
    }

    bubbleDensitySlider?.value = vm.state.value.bubbleDensity.coerceIn(0.05f, 0.40f)
    bubbleDensityLabel?.text = String.format(Locale.US, "Ambient Density: %d%%", (vm.state.value.bubbleDensity * 100).toInt())
    bubbleDensitySlider?.addOnChangeListener { _, value, fromUser ->
        if (fromUser) {
            vm.updateBubbleCluster(ambient = vm.state.value.bubbleAmbient, density = value)
            bubbleDensityLabel?.text = String.format(Locale.US, "Ambient Density: %d%%", (value * 100).toInt())
        }
    }

    bubbleOutlineColorBtn?.setOnClickListener {
        pickColor(vm.state.value.bubbleOutlineColor ?: vm.state.value.foreground) {
            vm.updateBubbleColors(outline = it, center = vm.state.value.bubbleCenterColor, position = vm.state.value.bubblePositionColor)
        }
    }
    bubbleCenterColorBtn?.setOnClickListener {
        pickColor(vm.state.value.bubbleCenterColor ?: vm.state.value.background) {
            vm.updateBubbleColors(outline = vm.state.value.bubbleOutlineColor, center = it, position = vm.state.value.bubblePositionColor)
        }
    }
    bubblePosColorBtn?.setOnClickListener {
        pickColor(vm.state.value.bubblePositionColor ?: vm.state.value.foreground) {
            vm.updateBubbleColors(outline = vm.state.value.bubbleOutlineColor, center = vm.state.value.bubbleCenterColor, position = it)
        }
    }

    // FUNCTION controls
    val functionTypeGroup = view.findViewById<ChipGroup>(R.id.qr_function_type_group)
    val functionDataStyleGroup = view.findViewById<ChipGroup>(R.id.qr_function_data_style_group)
    val functionDataColorBtn = view.findViewById<MaterialButton>(R.id.qr_function_data_color_btn)
    val functionCircleColorBtn = view.findViewById<MaterialButton>(R.id.qr_function_circle_color_btn)

    val funcChipId = if (vm.state.value.veilFunctionType == VeilFunctionType.CIRCLE) R.id.chip_func_circle else R.id.chip_func_fade
    functionTypeGroup?.check(funcChipId)
    functionTypeGroup?.setOnCheckedStateChangeListener { _, checkedIds ->
        if (isProgrammaticUiUpdate) return@setOnCheckedStateChangeListener
        val id = checkedIds.firstOrNull() ?: R.id.chip_func_fade
        val fType = if (id == R.id.chip_func_circle) VeilFunctionType.CIRCLE else VeilFunctionType.FADE
        vm.updateVeilFunction(type = fType, dataStyle = vm.state.value.veilFunctionDataStyle)
    }

    val dataStyleChipId = if (vm.state.value.veilFunctionDataStyle == VeilFunctionDataStyle.RECTANGLE) R.id.chip_func_data_rect else R.id.chip_func_data_round
    functionDataStyleGroup?.check(dataStyleChipId)
    functionDataStyleGroup?.setOnCheckedStateChangeListener { _, checkedIds ->
        if (isProgrammaticUiUpdate) return@setOnCheckedStateChangeListener
        val id = checkedIds.firstOrNull() ?: R.id.chip_func_data_round
        val dStyle = if (id == R.id.chip_func_data_rect) VeilFunctionDataStyle.RECTANGLE else VeilFunctionDataStyle.ROUND
        vm.updateVeilFunctionDataStyle(dStyle)
    }

    functionDataColorBtn?.setOnClickListener {
        pickColor(vm.state.value.functionDataColor ?: vm.state.value.foreground) {
            vm.updateFunctionColors(dataColor = it, circleColor = vm.state.value.functionCircleColor)
        }
    }
    functionCircleColorBtn?.setOnClickListener {
        pickColor(vm.state.value.functionCircleColor ?: vm.state.value.foreground) {
            vm.updateFunctionColors(dataColor = vm.state.value.functionDataColor, circleColor = it)
        }
    }

    // STYLE_FUNCTION controls
    val styleFuncTypeSpinner = view.findViewById<Spinner>(R.id.qr_style_func_type_spinner)
    val styleFuncFreqLabel = view.findViewById<TextView>(R.id.qr_style_func_freq_label)
    val styleFuncFreqSlider = view.findViewById<Slider>(R.id.qr_style_func_freq_slider)
    val styleFuncAmpLabel = view.findViewById<TextView>(R.id.qr_style_func_amp_label)
    val styleFuncAmpSlider = view.findViewById<Slider>(R.id.qr_style_func_amp_slider)

    val funcTypes = FunctionType.values()
    val funcTypeNames = funcTypes.map { it.name.lowercase(Locale.US).replaceFirstChar { c -> c.uppercase() } }
    styleFuncTypeSpinner?.adapter = createDropdownAdapter(funcTypeNames)
    val currentFuncTypeIdx = funcTypes.indexOf(vm.state.value.paramFunctionType).coerceAtLeast(0)
    styleFuncTypeSpinner?.setSelection(currentFuncTypeIdx)
    styleFuncTypeSpinner?.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
            if (isProgrammaticUiUpdate) return
            val selectedType = funcTypes[pos]
            if (vm.state.value.paramFunctionType != selectedType) {
                vm.updateStyleFunctionParams(type = selectedType, freq = vm.state.value.styleFunctionFrequency, amp = vm.state.value.styleFunctionAmplitude)
            }
        }
        override fun onNothingSelected(p: AdapterView<*>?) {}
    }

    styleFuncFreqSlider?.value = vm.state.value.styleFunctionFrequency.coerceIn(0.1f, 2.0f)
    styleFuncFreqLabel?.text = String.format(Locale.US, "Frequency: %.2f", vm.state.value.styleFunctionFrequency)
    styleFuncFreqSlider?.addOnChangeListener { _, value, fromUser ->
        if (fromUser) {
            vm.updateStyleFunctionParams(type = vm.state.value.paramFunctionType, freq = value, amp = vm.state.value.styleFunctionAmplitude)
            styleFuncFreqLabel?.text = String.format(Locale.US, "Frequency: %.2f", value)
        }
    }

    styleFuncAmpSlider?.value = vm.state.value.styleFunctionAmplitude.coerceIn(0.05f, 1.0f)
    styleFuncAmpLabel?.text = String.format(Locale.US, "Amplitude: %.2f", vm.state.value.styleFunctionAmplitude)
    styleFuncAmpSlider?.addOnChangeListener { _, value, fromUser ->
        if (fromUser) {
            vm.updateStyleFunctionParams(type = vm.state.value.paramFunctionType, freq = vm.state.value.styleFunctionFrequency, amp = value)
            styleFuncAmpLabel?.text = String.format(Locale.US, "Amplitude: %.2f", value)
        }
    }

    // CONNECTED_ORGANIC controls
    val connectedThicknessLabel = view.findViewById<TextView>(R.id.qr_connected_thickness_label)
    val connectedThicknessSlider = view.findViewById<Slider>(R.id.qr_connected_thickness_slider)

    connectedThicknessSlider?.value = vm.state.value.connectedLineThickness.coerceIn(0.05f, 1.0f)
    connectedThicknessLabel?.text = String.format(Locale.US, "Connected Line Thickness: %.2f", vm.state.value.connectedLineThickness)
    connectedThicknessSlider?.addOnChangeListener { _, value, fromUser ->
        if (fromUser) {
            vm.updateConnectedLineThickness(value)
            connectedThicknessLabel?.text = String.format(Locale.US, "Connected Line Thickness: %.2f", value)
        }
    }

    // IMAGE_FILL controls
    val imageFillBgColorBtn = view.findViewById<MaterialButton>(R.id.qr_image_fill_bg_color_btn)
    val imageFillMaskColorBtn = view.findViewById<MaterialButton>(R.id.qr_image_fill_mask_color_btn)

    imageFillBgColorBtn?.setOnClickListener {
        pickColor(vm.state.value.imageFillBackgroundColor) {
            vm.updateImageFillParams(bgColor = it, maskColor = vm.state.value.imageFillMaskColor)
        }
    }
    imageFillMaskColorBtn?.setOnClickListener {
        pickColor(vm.state.value.imageFillMaskColor) {
            vm.updateImageFillParams(bgColor = vm.state.value.imageFillBackgroundColor, maskColor = it)
        }
    }
    chooseBgRequiredBtn?.setOnClickListener {
        (activity as? MainActivity)?.launchers?.launchQrSourceImagePicker()
    }

    // Resolution Spinner
    val resLabels = arrayOf(
        "256 × 256 — Fast / Small",
        "512 × 512 — Standard / Social",
        "1024 × 1024 — High Quality",
        "2048 × 2048 — Print Quality",
        "4096 × 4096 — Large Format"
    )
    val resValues = intArrayOf(256, 512, 1024, 2048, 4096)
    resSpinner.adapter = createDropdownAdapter(resLabels)
    val currentResIdx = resValues.indexOf(vm.state.value.outputSize).coerceAtLeast(0)
    resSpinner.setSelection(currentResIdx)
    resSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
            if (isProgrammaticUiUpdate) return
            if (vm.state.value.outputSize != resValues[pos]) {
                vm.updateOutputSize(resValues[pos])
            }
        }
        override fun onNothingSelected(p: AdapterView<*>?) {}
    }

    // Error Correction Spinner
    val ecOptions = listOf(
        "Auto" to ErrorCorrectionChoice.AUTO,
        "Low (7%)" to ErrorCorrectionChoice.L,
        "Medium (15%)" to ErrorCorrectionChoice.M,
        "Quartile (25%)" to ErrorCorrectionChoice.Q,
        "High (30%)" to ErrorCorrectionChoice.H
    )
    val ecLabels = ecOptions.map { it.first }
    ecSpinner.adapter = createDropdownAdapter(ecLabels)
    val currentEcIdx = ecOptions.indexOfFirst { it.second == vm.state.value.ecChoice }.coerceAtLeast(0)
    ecSpinner.setSelection(currentEcIdx)
    ecSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
            if (isProgrammaticUiUpdate) return
            val selectedEc = ecOptions[pos].second
            if (vm.state.value.ecChoice != selectedEc) {
                vm.updateErrorCorrection(selectedEc)
            }
        }
        override fun onNothingSelected(p: AdapterView<*>?) {}
    }

    removeBgBtn.setOnClickListener { retireMediaImport(QrMediaSlot.BACKGROUND); vm.removeBackgroundImage() }
    bgOpacitySlider.addOnChangeListener { _, value, fromUser ->
        if (fromUser) {
            vm.updateBackgroundImageAlpha(value / 100f)
            bgOpacityLabel.text = "Opacity: " + value.toInt() + "%"
        }
    }

    removeLogoBtn.setOnClickListener { retireMediaImport(QrMediaSlot.LOGO); vm.removeLogo() }
    logoSizeSlider.addOnChangeListener { _, value, fromUser ->
        if (fromUser) {
            vm.updateLogoFraction(value / 100f)
            logoSizeLabel.text = "Size: " + value.toInt() + "%"
        }
    }

    removeSourceBtn.setOnClickListener { retireMediaImport(QrMediaSlot.SOURCE); vm.removeSourceImage() }
    sourceContrastSlider.addOnChangeListener { _, value, fromUser ->
        if (fromUser) {
            vm.updateSourceImageContrast(value)
            sourceContrastLabel.text = "Contrast: " + value.toInt() + "%"
        }
    }
    sourceExposureSlider.addOnChangeListener { _, value, fromUser ->
        if (fromUser) {
            vm.updateSourceImageExposure(value)
            sourceExposureLabel.text = "Exposure: " + value.toInt() + "%"
        }
    }
    sourceOpacitySlider.addOnChangeListener { _, value, fromUser ->
        if (fromUser) {
            vm.updateSourceImageOpacity(value / 100f)
            sourceOpacityLabel.text = "Opacity: " + value.toInt() + "%"
        }
    }

    imageAllowTransparentSwitch.setOnCheckedChangeListener { _, isChecked ->
        vm.updateImageAllowTransparent(isChecked)
    }
    imageDataScaleSlider.addOnChangeListener { _, value, fromUser ->
        if (fromUser) {
            vm.updateImageDataScale(value / 100f)
            imageDataScaleLabel.text = "Data Module Scale: " + value.toInt() + "%"
        }
    }

    resampleBackdropSwitch.setOnCheckedChangeListener { _, isChecked ->
        if (vm.state.value.resampleUseSourceAsBackdrop != isChecked) {
            vm.updateResampleUseSourceAsBackdrop(isChecked)
        }
        view.findViewById<View>(R.id.container_resample_backdrop_opacity)?.visibility = if (isChecked) View.VISIBLE else View.GONE
    }
    resampleBackdropOpacitySlider.addOnChangeListener { _, value, fromUser ->
        if (fromUser) {
            vm.updateResampleBackdropOpacity(value / 100f)
            resampleBackdropOpacityLabel.text = "Backdrop Opacity: " + value.toInt() + "%"
        }
    }
    resampleSeedBtn.setOnClickListener {
        vm.randomizeResampleSeed()
        Toast.makeText(activity, "Resample pattern randomized", Toast.LENGTH_SHORT).show()
    }

}
