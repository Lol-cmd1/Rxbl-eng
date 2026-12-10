package com.example.rbx.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowColumn
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.graphics.Typeface
import androidx.compose.runtime.produceState
import androidx.compose.ui.text.font.Typeface as ComposeTypeface
import com.example.rbx.engine.ActivePromptUi
import com.example.rbx.engine.EngineController
import com.example.rbx.engine.EngineHudState
import com.example.rbx.engine.RbxAssetManager
import com.example.rbx.engine.ViewportFrameTextureCache
import com.example.rbx.model.CFrame
import com.example.rbx.model.Color3
import com.example.rbx.model.RbxInstance
import com.example.rbx.model.UDim2
import com.example.rbx.model.Vec2
import com.example.rbx.model.Vec3
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tan

/**
 * Renders live cloned PlayerGui ScreenGuis (ScrollingFrame + AutomaticCanvasSize + Inertia,
 * ViewportFrame 3D mini-scenes, RichText, UIListLayout + UIFlexItem, UIGridLayout, UIPageLayout,
 * UITableLayout, UIAspectRatioConstraint, UISizeConstraint, UIScale, UIGradient, UIPadding,
 * TextBox, UICorner, unclipped UIStroke, guiRotation), BillboardGuis, and perspective-projected
 * 3D SurfaceGuis.
 */
@Composable
fun ExperienceGuiOverlay(
    hudState: EngineHudState,
    controller: EngineController,
    assetManager: RbxAssetManager,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current.density
    val revision = hudState.guiRevision

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val containerWPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val containerHPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)

        // 1a. Projected 3D SurfaceGuis with perspective tilt and corner scaling
        for (sg in hudState.projectedSurfaceGuis) {
            val scaleX = containerWPx / sg.viewWidth.toFloat().coerceAtLeast(1f)
            val scaleY = containerHPx / sg.viewHeight.toFloat().coerceAtLeast(1f)
            val centerX = sg.screenX * scaleX
            val centerY = sg.screenY * scaleY
            val sgW = (sg.widthPx * scaleX).coerceAtLeast(36f * density)
            val sgH = (sg.heightPx * scaleY).coerceAtLeast(24f * density)

            Box(
                modifier = Modifier
                    .offset {
                        IntOffset(
                            (centerX - sgW * 0.5f).roundToInt(),
                            (centerY - sgH * 0.5f).roundToInt()
                        )
                    }
                    .size(width = (sgW / density).dp, height = (sgH / density).dp)
                    .graphicsLayer(
                        rotationX = sg.rotationXDeg,
                        rotationY = sg.rotationYDeg,
                        rotationZ = sg.rotationZDeg,
                        cameraDistance = 12f * density
                    )
            ) {
                val children = sg.surfaceGui.children
                    .filter { isVisualGuiClass(it.className) }
                    .sortedBy { it.zIndex }
                for (child in children) {
                    GuiNodeRenderer(
                        inst = child,
                        parentWidthPx = sgW,
                        parentHeightPx = sgH,
                        density = density,
                        inManagedLayout = false,
                        controller = controller,
                        assetManager = assetManager,
                        revision = revision
                    )
                }
            }
        }

        // 1b. Projected 3D BillboardGuis (drawn behind ScreenGuis)
        for (bb in hudState.projectedBillboards) {
            val scaleX = containerWPx / bb.viewWidth.toFloat().coerceAtLeast(1f)
            val scaleY = containerHPx / bb.viewHeight.toFloat().coerceAtLeast(1f)
            val centerX = bb.screenX * scaleX
            val centerY = bb.screenY * scaleY
            val bbW = (bb.billboard.guiSize.xOffset.takeIf { it > 0 } ?: 140).toFloat() * density
            val bbH = (bb.billboard.guiSize.yOffset.takeIf { it > 0 } ?: 44).toFloat() * density
            val distScale = (28f / bb.distance.coerceAtLeast(12f)).coerceIn(0.68f, 1.1f)

            Box(
                modifier = Modifier
                    .offset {
                        IntOffset(
                            (centerX - bbW * 0.5f).roundToInt(),
                            (centerY - bbH * 0.5f).roundToInt()
                        )
                    }
                    .size(
                        width = (bbW / density).dp,
                        height = (bbH / density).dp
                    )
                    .scale(distScale)
            ) {
                val children = bb.billboard.children
                    .filter { isVisualGuiClass(it.className) }
                    .sortedBy { it.zIndex }
                for (child in children) {
                    GuiNodeRenderer(
                        inst = child,
                        parentWidthPx = bbW,
                        parentHeightPx = bbH,
                        density = density,
                        inManagedLayout = false,
                        controller = controller,
                        assetManager = assetManager,
                        revision = revision
                    )
                }
            }
        }

        // 1c. Interactive ProximityPrompt Floating Card
        val prompt = hudState.activePrompt
        if (prompt != null) {
            ProximityPromptPill(
                prompt = prompt,
                containerWPx = containerWPx,
                containerHPx = containerHPx,
                density = density,
                onTrigger = { controller.triggerProximityPrompt(prompt.promptId) }
            )
        }

        // 2. Cloned PlayerGui ScreenGuis
        for (screenGui in hudState.screenGuis) {
            if (!screenGui.guiEnabled) continue
            val insetMod = if (screenGui.ignoreGuiInset) Modifier.fillMaxSize() else Modifier.fillMaxSize().statusBarsPadding()
            BoxWithConstraints(modifier = insetMod) {
                val sgW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
                val sgH = constraints.maxHeight.toFloat().coerceAtLeast(1f)
                val children = screenGui.children
                    .filter { isVisualGuiClass(it.className) }
                    .sortedBy { it.zIndex }
                for (child in children) {
                    GuiNodeRenderer(
                        inst = child,
                        parentWidthPx = sgW,
                        parentHeightPx = sgH,
                        density = density,
                        inManagedLayout = false,
                        controller = controller,
                        assetManager = assetManager,
                        revision = revision
                    )
                }
            }
        }
    }
}

@Composable
private fun GuiNodeRenderer(
    inst: RbxInstance,
    parentWidthPx: Float,
    parentHeightPx: Float,
    density: Float,
    inManagedLayout: Boolean,
    controller: EngineController,
    assetManager: RbxAssetManager,
    revision: Int,
    overrideWidthPx: Float? = null,
    overrideHeightPx: Float? = null,
    flexModifier: Modifier = Modifier,
    flexHorizontal: Boolean = false,
    flexVertical: Boolean = false
) {
    if (!inst.guiVisible) return

    val uiScaleChild = inst.findFirstChildOfClass("UIScale")
    val scaleFactor = (uiScaleChild?.uiScale ?: 1f).coerceIn(0.1f, 5f)
    val aspectChild = inst.findFirstChildOfClass("UIAspectRatioConstraint")
    val sizeConstraintChild = inst.findFirstChildOfClass("UISizeConstraint")

    var wPx = overrideWidthPx
        ?: (inst.guiSize.xScale * parentWidthPx + inst.guiSize.xOffset * density).coerceAtLeast(1f)
    var hPx = overrideHeightPx
        ?: (inst.guiSize.yScale * parentHeightPx + inst.guiSize.yOffset * density).coerceAtLeast(1f)

    if (aspectChild != null) {
        val ratio = aspectChild.aspectRatio.coerceIn(0.05f, 20f)
        if (aspectChild.aspectType.equals("ScaleWithParentSize", ignoreCase = true)) {
            if (aspectChild.dominantAxis.equals("Height", ignoreCase = true)) {
                wPx = hPx * ratio
            } else {
                hPx = wPx / ratio
            }
        } else {
            if (wPx / hPx > ratio) {
                wPx = hPx * ratio
            } else {
                hPx = wPx / ratio
            }
        }
    }

    if (sizeConstraintChild != null) {
        val minW = (sizeConstraintChild.minSize.x * density).coerceAtLeast(1f)
        val maxW = (sizeConstraintChild.maxSize.x * density).coerceAtLeast(minW)
        val minH = (sizeConstraintChild.minSize.y * density).coerceAtLeast(1f)
        val maxH = (sizeConstraintChild.maxSize.y * density).coerceAtLeast(minH)
        wPx = wPx.coerceIn(minW, maxW)
        hPx = hPx.coerceIn(minH, maxH)
    }

    wPx *= scaleFactor
    hPx *= scaleFactor

    val xPx = inst.guiPosition.xScale * parentWidthPx + inst.guiPosition.xOffset * density - inst.anchorPoint.x * wPx
    val yPx = inst.guiPosition.yScale * parentHeightPx + inst.guiPosition.yOffset * density - inst.anchorPoint.y * hPx

    val cornerChild = inst.findFirstChildOfClass("UICorner")
    val strokeChild = inst.findFirstChildOfClass("UIStroke")
    val gradientChild = inst.findFirstChildOfClass("UIGradient")
    val paddingChild = inst.findFirstChildOfClass("UIPadding")
    val listLayout = inst.findFirstChildOfClass("UIListLayout")
    val gridLayout = inst.findFirstChildOfClass("UIGridLayout")
    val pageLayout = inst.findFirstChildOfClass("UIPageLayout")
    val tableLayout = inst.findFirstChildOfClass("UITableLayout")

    val cornerDp = if (cornerChild != null) {
        val px = cornerChild.cornerRadius.scale * min(wPx, hPx) + cornerChild.cornerRadius.offset * density
        (px / density).coerceAtLeast(0f).dp
    } else 0.dp
    val shape = RoundedCornerShape(cornerDp)

    val bgAlpha = (1f - inst.backgroundTransparency).coerceIn(0f, 1f)
    val baseBgColor = Color(inst.backgroundColor.toIntArgb()).copy(alpha = bgAlpha)
    val gradientStops = gradientChild?.gradientColors
    val bgBrush: Brush = if (gradientStops != null && gradientStops.size >= 2) {
        val sortedStops = gradientStops.sortedBy { it.time }.map { kp ->
            val tinted = Color(
                red = kp.value.r * inst.backgroundColor.r,
                green = kp.value.g * inst.backgroundColor.g,
                blue = kp.value.b * inst.backgroundColor.b,
                alpha = bgAlpha
            )
            kp.time.coerceIn(0f, 1f) to tinted
        }.toTypedArray()
        val rad = Math.toRadians(gradientChild.gradientRotation.toDouble())
        val dx = cos(rad).toFloat() * wPx * 0.5f
        val dy = sin(rad).toFloat() * hPx * 0.5f
        Brush.linearGradient(
            colorStops = sortedStops,
            start = Offset(wPx * 0.5f - dx, hPx * 0.5f - dy),
            end = Offset(wPx * 0.5f + dx, hPx * 0.5f + dy)
        )
    } else {
        SolidColor(baseBgColor)
    }

    val isButton = inst.className == "TextButton" || inst.className == "ImageButton"

    var mod: Modifier = if (inManagedLayout) {
        flexModifier
    } else {
        Modifier.offset { IntOffset(xPx.roundToInt(), yPx.roundToInt()) }
    }

    mod = when {
        flexHorizontal && flexVertical -> mod
        flexHorizontal -> mod.height((hPx / density).dp)
        flexVertical -> mod.width((wPx / density).dp)
        else -> mod.size(width = (wPx / density).dp, height = (hPx / density).dp)
    }

    val isCanvasGroup = inst.className == "CanvasGroup"
    val dragDetector = inst.findFirstChildOfClass("DragDetector")?.takeIf { it.dragEnabled }

    mod = mod
        .let { if (isButton) it.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp) else it }
        .let {
            if (isCanvasGroup || abs(inst.guiRotation) > 0.05f) {
                it.graphicsLayer {
                    if (abs(inst.guiRotation) > 0.05f) rotationZ = inst.guiRotation
                    if (isCanvasGroup) {
                        alpha = (1f - inst.groupTransparency).coerceIn(0f, 1f)
                        compositingStrategy = CompositingStrategy.Offscreen
                    }
                }
            } else it
        }
        .let {
            if (isCanvasGroup && inst.groupColor != Color3.WHITE) {
                val tint = Color(inst.groupColor.toIntArgb())
                it.drawWithContent {
                    drawContent()
                    drawRect(color = tint, blendMode = BlendMode.Modulate)
                }
            } else it
        }

    // Apply border/UIStroke before inner clipping so strokes remain crisp and unclipped on rotated/clipped frames
    val strokeAsBorder = strokeChild != null &&
        (strokeChild.applyStrokeMode.equals("Border", ignoreCase = true) ||
            inst.className !in setOf("TextLabel", "TextButton", "TextBox"))
    if (strokeAsBorder && strokeChild != null) {
        val strokeAlpha = (1f - strokeChild.strokeTransparency).coerceIn(0f, 1f)
        if (strokeAlpha > 0.01f) {
            mod = mod.border(
                BorderStroke(strokeChild.strokeThickness.dp, Color(strokeChild.strokeColor.toIntArgb()).copy(alpha = strokeAlpha)),
                shape
            )
        }
    } else if (inst.borderSizePixel > 0 && bgAlpha > 0.05f && cornerChild == null) {
        mod = mod.border(
            BorderStroke(inst.borderSizePixel.coerceIn(1, 6).dp, Color(inst.borderColor.toIntArgb()).copy(alpha = 0.72f)),
            shape
        )
    }

    mod = if (inst.clipsDescendants || cornerChild != null) {
        mod.clip(shape).background(bgBrush, shape)
    } else {
        mod.background(bgBrush, shape)
    }

    if (dragDetector != null) {
        mod = mod.pointerInput(dragDetector.id, parentWidthPx, parentHeightPx) {
            detectDragGestures(
                onDragStart = {
                    controller.fireDragDetectorEvent(dragDetector.id, "DragStart", Vec2.ZERO)
                },
                onDragEnd = {
                    controller.fireDragDetectorEvent(dragDetector.id, "DragEnd", Vec2.ZERO)
                },
                onDragCancel = {
                    controller.fireDragDetectorEvent(dragDetector.id, "DragEnd", Vec2.ZERO)
                },
                onDrag = { change, dragAmount ->
                    change.consume()
                    val dxDp = (dragAmount.x / density).roundToInt()
                    val dyDp = (dragAmount.y / density).roundToInt()
                    val cur = inst.guiPosition
                    inst.guiPosition = UDim2(
                        xScale = cur.xScale,
                        xOffset = cur.xOffset + dxDp,
                        yScale = cur.yScale,
                        yOffset = cur.yOffset + dyDp
                    )
                    controller.fireDragDetectorEvent(
                        dragDetector.id,
                        "DragContinue",
                        Vec2(dragAmount.x / density, dragAmount.y / density)
                    )
                }
            )
        }
    }

    if (isButton) {
        val safeTag = "gui_btn_${inst.name.lowercase().replace(Regex("[^a-z0-9]+"), "_")}"
        mod = mod
            .testTag(safeTag)
            .clickable { controller.fireGuiButtonClick(inst.id) }
    }

    val padTopPx = paddingChild?.paddingTop?.resolve(hPx, density)?.coerceAtLeast(0f) ?: 0f
    val padBottomPx = paddingChild?.paddingBottom?.resolve(hPx, density)?.coerceAtLeast(0f) ?: 0f
    val padLeftPx = paddingChild?.paddingLeft?.resolve(wPx, density)?.coerceAtLeast(0f) ?: 0f
    val padRightPx = paddingChild?.paddingRight?.resolve(wPx, density)?.coerceAtLeast(0f) ?: 0f
    val innerW = (wPx - padLeftPx - padRightPx).coerceAtLeast(1f)
    val innerH = (hPx - padTopPx - padBottomPx).coerceAtLeast(1f)

    Box(
        contentAlignment = Alignment.Center,
        modifier = mod
    ) {
        // 3D ViewportFrame preview scene
        if (inst.className == "ViewportFrame") {
            ViewportFrameContent(inst = inst, revision = revision)
        }

        // Image content (supports Stretch, Fit, Crop, Tile, and 9-Slice via SliceCenter / SliceScale)
        if ((inst.className == "ImageLabel" || inst.className == "ImageButton") && inst.imageUrl.isNotBlank()) {
            val bmp = remember(inst.imageUrl, revision) {
                assetManager.normalizeLookupKey(inst.imageUrl)?.let { assetManager.decodedBitmaps[it] }
            }
            if (bmp != null) {
                val imgTint = if (inst.imageColor != Color3.WHITE) {
                    ColorFilter.tint(Color(inst.imageColor.toIntArgb()), BlendMode.Modulate)
                } else null
                val alphaVal = (1f - inst.imageTransparency).coerceIn(0f, 1f)
                RobloxImageContent(
                    bitmap = bmp,
                    contentDescription = inst.name,
                    scaleType = inst.imageScaleType,
                    sliceCenter = inst.sliceCenter,
                    sliceScale = inst.sliceScale,
                    alpha = alphaVal,
                    colorFilter = imgTint,
                    density = density
                )
            }
        }

        val resolvedFontFamily = rememberResolvedRobloxFont(
            assetManager = assetManager,
            fontFamilyUri = inst.fontFamilyUri,
            fontEnumName = inst.fontEnumName,
            fontWeight = inst.fontWeightValue,
            italic = inst.fontItalic
        )
        val resolvedFontStyle = if (inst.fontItalic || inst.fontEnumName.contains("Italic", ignoreCase = true)) {
            FontStyle.Italic
        } else {
            FontStyle.Normal
        }

        // Static / RichText text content (TextLabel / TextButton)
        if (inst.className == "TextLabel" || inst.className == "TextButton") {
            val fontSizeSp = if (inst.textScaled) {
                ((hPx / density) * 0.42f).coerceIn(8f, 44f)
            } else {
                (inst.textSize * scaleFactor).coerceIn(6f, 96f)
            }
            val textAlpha = (1f - inst.textTransparency).coerceIn(0f, 1f)
            val baseColor = Color(inst.textColor.toIntArgb()).copy(alpha = textAlpha)
            val contextualStroke = strokeChild?.takeIf { !it.applyStrokeMode.equals("Border", ignoreCase = true) }
            val textShadow = contextualStroke?.let { sc ->
                val sa = (1f - sc.strokeTransparency).coerceIn(0f, 1f)
                Shadow(
                    color = Color(sc.strokeColor.toIntArgb()).copy(alpha = sa),
                    offset = Offset(0f, 1f),
                    blurRadius = (sc.strokeThickness * 2f).coerceIn(1f, 8f)
                )
            }
            val textMod = Modifier.padding(horizontal = if (wPx / density > 44f) 6.dp else 2.dp)
            if (inst.richText) {
                val annotated = remember(inst.labelText, baseColor, fontSizeSp) {
                    parseRobloxRichText(inst.labelText, baseColor, fontSizeSp)
                }
                Text(
                    text = annotated,
                    color = baseColor,
                    fontSize = fontSizeSp.sp,
                    fontFamily = resolvedFontFamily,
                    fontStyle = resolvedFontStyle,
                    style = TextStyle(shadow = textShadow),
                    fontWeight = if (isButton) FontWeight.Bold else FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                    maxLines = if (inst.textWrapped) 8 else 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = textMod
                )
            } else {
                Text(
                    text = inst.labelText,
                    color = baseColor,
                    fontSize = fontSizeSp.sp,
                    fontFamily = resolvedFontFamily,
                    fontStyle = resolvedFontStyle,
                    style = TextStyle(shadow = textShadow),
                    fontWeight = if (isButton) FontWeight.Bold else FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                    maxLines = if (inst.textWrapped) 6 else 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = textMod
                )
            }
        }

        // Interactive TextBox (BasicTextField synced with Luau Focused/FocusLost/Text + cursor/selection preservation)
        if (inst.className == "TextBox") {
            val focusManager = LocalFocusManager.current
            var fieldValue by remember(inst.id) {
                mutableStateOf(TextFieldValue(inst.labelText))
            }
            LaunchedEffect(revision, inst.labelText) {
                if (fieldValue.text != inst.labelText) {
                    fieldValue = fieldValue.copy(text = inst.labelText)
                }
            }
            var hadFocus by remember(inst.id) { mutableStateOf(false) }
            val safeTag = "gui_textbox_${inst.name.lowercase().replace(Regex("[^a-z0-9]+"), "_")}"
            val isMultiLine = inst.textWrapped

            BasicTextField(
                value = fieldValue,
                onValueChange = { next ->
                    if (inst.textEditable) {
                        fieldValue = next
                        controller.updateTextBoxText(inst.id, next.text)
                    }
                },
                enabled = inst.textEditable,
                singleLine = !isMultiLine,
                maxLines = if (isMultiLine) 12 else 1,
                textStyle = TextStyle(
                    color = Color(inst.textColor.toIntArgb()),
                    fontSize = (inst.textSize * scaleFactor).coerceIn(8f, 48f).sp,
                    fontFamily = resolvedFontFamily,
                    fontStyle = resolvedFontStyle,
                    textAlign = TextAlign.Start
                ),
                keyboardOptions = KeyboardOptions(
                    imeAction = if (isMultiLine) ImeAction.Default else ImeAction.Done
                ),
                keyboardActions = KeyboardActions(
                    onDone = {
                        if (!isMultiLine) {
                            focusManager.clearFocus()
                            controller.fireTextBoxFocusLost(inst.id, enterPressed = true)
                            hadFocus = false
                        }
                    }
                ),
                cursorBrush = SolidColor(Color(inst.textColor.toIntArgb())),
                decorationBox = { inner ->
                    Box(
                        contentAlignment = if (isMultiLine) Alignment.TopStart else Alignment.CenterStart,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 8.dp, vertical = 6.dp)
                    ) {
                        if (fieldValue.text.isEmpty() && inst.placeholderText.isNotEmpty()) {
                            Text(
                                text = inst.placeholderText,
                                color = Color(inst.placeholderColor.toIntArgb()),
                                fontSize = (inst.textSize * scaleFactor).coerceIn(8f, 48f).sp,
                                maxLines = if (isMultiLine) 4 else 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        inner()
                    }
                },
                modifier = Modifier
                    .fillMaxSize()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag(safeTag)
                    .onFocusChanged { focusState ->
                        if (focusState.isFocused && !hadFocus) {
                            hadFocus = true
                            if (inst.clearTextOnFocus && fieldValue.text.isNotEmpty()) {
                                fieldValue = TextFieldValue("")
                                controller.updateTextBoxText(inst.id, "")
                            }
                            controller.fireTextBoxFocused(inst.id)
                        } else if (!focusState.isFocused && hadFocus) {
                            hadFocus = false
                            controller.fireTextBoxFocusLost(inst.id, enterPressed = false)
                        }
                    }
            )
        }

        // Child GUI elements
        val visualChildren = inst.children
            .filter { isVisualGuiClass(it.className) }
            .sortedWith(compareBy<RbxInstance> { it.layoutOrder }.thenBy { it.zIndex })

        if (visualChildren.isNotEmpty()) {
            val contentModifier = Modifier
                .fillMaxSize()
                .padding(
                    start = (padLeftPx / density).dp,
                    top = (padTopPx / density).dp,
                    end = (padRightPx / density).dp,
                    bottom = (padBottomPx / density).dp
                )

            if (inst.className == "ScrollingFrame" && inst.scrollingEnabled) {
                var canvasWPx = max(innerW, inst.canvasSize.xScale * innerW + inst.canvasSize.xOffset * density)
                var canvasHPx = max(innerH, inst.canvasSize.yScale * innerH + inst.canvasSize.yOffset * density)

                if (!inst.automaticCanvasSize.equals("None", ignoreCase = true)) {
                    val autoExt = estimateAutoCanvasExtentPx(
                        children = visualChildren,
                        innerW = innerW,
                        innerH = innerH,
                        density = density,
                        listLayout = listLayout,
                        gridLayout = gridLayout
                    )
                    if (inst.automaticCanvasSize.contains("X", ignoreCase = true)) {
                        canvasWPx = max(innerW, autoExt.first)
                    }
                    if (inst.automaticCanvasSize.contains("Y", ignoreCase = true)) {
                        canvasHPx = max(innerH, autoExt.second)
                    }
                }

                val needVert = canvasHPx > innerH + 2f || listLayout?.fillDirectionVertical == true || gridLayout != null
                val needHoriz = canvasWPx > innerW + 2f || (listLayout != null && !listLayout.fillDirectionVertical)

                val vScrollState = rememberScrollState((inst.canvasPosition.y * density).roundToInt().coerceAtLeast(0))
                val hScrollState = rememberScrollState((inst.canvasPosition.x * density).roundToInt().coerceAtLeast(0))

                LaunchedEffect(vScrollState.value, hScrollState.value) {
                    inst.canvasPosition = Vec2(hScrollState.value / density, vScrollState.value / density)
                }
                LaunchedEffect(revision) {
                    val targetY = (inst.canvasPosition.y * density).roundToInt().coerceAtLeast(0)
                    val targetX = (inst.canvasPosition.x * density).roundToInt().coerceAtLeast(0)
                    if (abs(targetY - vScrollState.value) > 4) vScrollState.scrollTo(targetY)
                    if (abs(targetX - hScrollState.value) > 4) hScrollState.scrollTo(targetX)
                }

                var scrollMod = contentModifier
                if (needVert) scrollMod = scrollMod.verticalScroll(vScrollState)
                if (needHoriz) scrollMod = scrollMod.horizontalScroll(hScrollState)

                Box(modifier = scrollMod) {
                    Box(
                        modifier = Modifier.size(
                            width = (canvasWPx / density).dp,
                            height = (canvasHPx / density).dp
                        )
                    ) {
                        RenderChildCollection(
                            children = visualChildren,
                            containerWPx = canvasWPx,
                            containerHPx = canvasHPx,
                            density = density,
                            listLayout = listLayout,
                            gridLayout = gridLayout,
                            pageLayout = pageLayout,
                            tableLayout = tableLayout,
                            controller = controller,
                            assetManager = assetManager,
                            revision = revision
                        )
                    }
                }
            } else {
                Box(modifier = contentModifier) {
                    RenderChildCollection(
                        children = visualChildren,
                        containerWPx = innerW,
                        containerHPx = innerH,
                        density = density,
                        listLayout = listLayout,
                        gridLayout = gridLayout,
                        pageLayout = pageLayout,
                        tableLayout = tableLayout,
                        controller = controller,
                        assetManager = assetManager,
                        revision = revision
                    )
                }
            }
        }
    }
}

private fun estimateAutoCanvasExtentPx(
    children: List<RbxInstance>,
    innerW: Float,
    innerH: Float,
    density: Float,
    listLayout: RbxInstance?,
    gridLayout: RbxInstance?
): Pair<Float, Float> {
    if (gridLayout != null) {
        val cellW = (gridLayout.cellSize.xScale * innerW + gridLayout.cellSize.xOffset * density).coerceAtLeast(24f)
        val cellH = (gridLayout.cellSize.yScale * innerH + gridLayout.cellSize.yOffset * density).coerceAtLeast(24f)
        val padX = (gridLayout.cellPadding.xScale * innerW + gridLayout.cellPadding.xOffset * density).coerceAtLeast(0f)
        val padY = (gridLayout.cellPadding.yScale * innerH + gridLayout.cellPadding.yOffset * density).coerceAtLeast(0f)
        val cols = max(1, ((innerW + padX) / (cellW + padX)).toInt())
        val rows = (children.size + cols - 1) / cols
        return innerW to (rows * cellH + max(0, rows - 1) * padY)
    }
    if (listLayout != null) {
        val padPx = listLayout.listPadding.resolve(if (listLayout.fillDirectionVertical) innerH else innerW, density).coerceAtLeast(0f)
        var sumW = 0f
        var sumH = 0f
        var maxW = 0f
        var maxH = 0f
        for ((idx, c) in children.withIndex()) {
            val cw = (c.guiSize.xScale * innerW + c.guiSize.xOffset * density).coerceAtLeast(1f)
            val ch = (c.guiSize.yScale * innerH + c.guiSize.yOffset * density).coerceAtLeast(1f)
            if (listLayout.fillDirectionVertical) {
                sumH += ch + if (idx > 0) padPx else 0f
                maxW = max(maxW, cw)
            } else {
                sumW += cw + if (idx > 0) padPx else 0f
                maxH = max(maxH, ch)
            }
        }
        return if (listLayout.fillDirectionVertical) maxW to sumH else sumW to maxH
    }
    var extX = 0f
    var extY = 0f
    for (c in children) {
        val cw = (c.guiSize.xScale * innerW + c.guiSize.xOffset * density).coerceAtLeast(1f)
        val ch = (c.guiSize.yScale * innerH + c.guiSize.yOffset * density).coerceAtLeast(1f)
        val cx = c.guiPosition.xScale * innerW + c.guiPosition.xOffset * density - c.anchorPoint.x * cw
        val cy = c.guiPosition.yScale * innerH + c.guiPosition.yOffset * density - c.anchorPoint.y * ch
        extX = max(extX, cx + cw)
        extY = max(extY, cy + ch)
    }
    return extX to extY
}

/**
 * Live GPU-backed FBO ViewportFrame renderer with clean software 3D fallback when texture cache warms up.
 */
@Composable
private fun ViewportFrameContent(inst: RbxInstance, revision: Int) {
    val glBitmap = ViewportFrameTextureCache.bitmaps[inst.id]
    if (glBitmap != null) {
        Image(
            bitmap = glBitmap.asImageBitmap(),
            contentDescription = inst.name,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
        return
    }

    val parts = remember(inst.id, revision) {
        inst.getDescendants().filter { it.isBasePart && it.transparency < 0.99f }
    }
    if (parts.isEmpty()) return

    val camInst = inst.currentCamera ?: inst.findFirstChildOfClass("Camera")
    val fovDeg = (camInst?.lightAngle ?: 55f).coerceIn(15f, 110f)

    val camCf = remember(camInst?.cframe, parts, revision) {
        if (camInst != null && camInst.cframe != CFrame.IDENTITY) {
            camInst.cframe
        } else {
            var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var minZ = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE; var maxZ = -Float.MAX_VALUE
            for (p in parts) {
                val pos = p.cframe.position
                val r = p.size.length() * 0.5f
                minX = min(minX, pos.x - r); minY = min(minY, pos.y - r); minZ = min(minZ, pos.z - r)
                maxX = max(maxX, pos.x + r); maxY = max(maxY, pos.y + r); maxZ = max(maxZ, pos.z + r)
            }
            val center = Vec3((minX + maxX) * 0.5f, (minY + maxY) * 0.5f, (minZ + maxZ) * 0.5f)
            val span = Vec3(maxX - minX, maxY - minY, maxZ - minZ).length().coerceAtLeast(2f)
            CFrame.lookAt(center + Vec3(span * 0.72f, span * 0.45f, span * 0.92f), center)
        }
    }

    Canvas(modifier = Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        if (w <= 2f || h <= 2f) return@Canvas
        val focal = (h * 0.5f) / tan(Math.toRadians(fovDeg * 0.5)).toFloat().coerceAtLeast(0.1f)
        val sunDir = Vec3(0.45f, 0.78f, 0.43f).normalized()

        data class ProjectedFace(
            val depth: Float,
            val p0: Offset,
            val p1: Offset,
            val p2: Offset,
            val p3: Offset,
            val fill: Color
        )

        val faces = ArrayList<ProjectedFace>(parts.size * 6)
        val cubeCorners = arrayOf(
            Vec3(-0.5f, -0.5f, -0.5f), Vec3(0.5f, -0.5f, -0.5f),
            Vec3(0.5f, 0.5f, -0.5f), Vec3(-0.5f, 0.5f, -0.5f),
            Vec3(-0.5f, -0.5f, 0.5f), Vec3(0.5f, -0.5f, 0.5f),
            Vec3(0.5f, 0.5f, 0.5f), Vec3(-0.5f, 0.5f, 0.5f)
        )
        val faceIdx = arrayOf(
            intArrayOf(0, 3, 2, 1), // -Z
            intArrayOf(4, 5, 6, 7), // +Z
            intArrayOf(3, 7, 6, 2), // +Y
            intArrayOf(0, 1, 5, 4), // -Y
            intArrayOf(1, 2, 6, 5), // +X
            intArrayOf(0, 4, 7, 3)  // -X
        )
        val faceNorms = arrayOf(
            Vec3(0f, 0f, -1f), Vec3(0f, 0f, 1f),
            Vec3(0f, 1f, 0f), Vec3(0f, -1f, 0f),
            Vec3(1f, 0f, 0f), Vec3(-1f, 0f, 0f)
        )

        for (part in parts) {
            val worldPts = Array(8) { i ->
                val c = cubeCorners[i]
                part.cframe.pointToWorldSpace(Vec3(c.x * part.size.x, c.y * part.size.y, c.z * part.size.z))
            }
            val alpha = (1f - part.transparency).coerceIn(0f, 1f)
            for (f in 0 until 6) {
                val fi = faceIdx[f]
                val worldNorm = part.cframe.vectorToWorldSpace(faceNorms[f]).normalized()
                val centroidW = (worldPts[fi[0]] + worldPts[fi[2]]) * 0.5f
                val toCam = (camCf.position - centroidW).normalized()
                if (worldNorm.dot(toCam) <= 0f) continue

                val camPts = Array(4) { k -> camCf.pointToObjectSpace(worldPts[fi[k]]) }
                if (camPts.any { -it.z <= 0.1f }) continue
                val proj = Array(4) { k ->
                    val cp = camPts[k]
                    val z = -cp.z
                    Offset(w * 0.5f + (cp.x / z) * focal, h * 0.5f - (cp.y / z) * focal)
                }
                val avgZ = -(camPts[0].z + camPts[1].z + camPts[2].z + camPts[3].z) * 0.25f
                val shade = (0.42f + 0.58f * max(0f, worldNorm.dot(sunDir))).coerceIn(0.32f, 1.05f)
                val fillCol = Color(
                    (part.color.r * shade).coerceIn(0f, 1f),
                    (part.color.g * shade).coerceIn(0f, 1f),
                    (part.color.b * shade).coerceIn(0f, 1f),
                    alpha
                )
                faces.add(ProjectedFace(avgZ, proj[0], proj[1], proj[2], proj[3], fillCol))
            }
        }

        faces.sortByDescending { it.depth }
        val path = Path()
        for (face in faces) {
            path.reset()
            path.moveTo(face.p0.x, face.p0.y)
            path.lineTo(face.p1.x, face.p1.y)
            path.lineTo(face.p2.x, face.p2.y)
            path.lineTo(face.p3.x, face.p3.y)
            path.close()
            drawPath(path, color = face.fill)
            drawPath(path, color = Color(0x33000000), style = Stroke(width = 1f))
        }
    }
}

/**
 * Parses nested Roblox RichText XML tags (<b>, <i>, <u>, <s>, <br/>, <uppercase>/<uc>, <smallcaps>/<sc>,
 * <font color="..." size="..." face="..." weight="..." transparency="...">, <stroke>) into a styled AnnotatedString.
 */
internal fun parseRobloxRichText(raw: String, baseColor: Color, baseFontSizeSp: Float): AnnotatedString {
    if (!raw.contains('<') && !raw.contains('&')) return AnnotatedString(raw)

    data class TagFrame(val tag: String, val uppercase: Boolean = false, val smallCaps: Boolean = false)

    return buildAnnotatedString {
        val tagStack = ArrayList<TagFrame>()
        var i = 0
        val len = raw.length

        fun decodeEntity(ent: String): String = when (ent) {
            "&lt;" -> "<"
            "&gt;" -> ">"
            "&amp;" -> "&"
            "&quot;" -> "\""
            "&apos;" -> "'"
            "&nbsp;" -> " "
            else -> ent
        }

        while (i < len) {
            val ch = raw[i]
            if (ch == '<') {
                val closeIdx = raw.indexOf('>', i + 1)
                if (closeIdx > i) {
                    val tagContent = raw.substring(i + 1, closeIdx).trim()
                    val lower = tagContent.lowercase()
                    when {
                        lower == "br" || lower == "br/" || lower == "br /" -> append('\n')
                        lower.startsWith("/") -> {
                            val closeTag = lower.removePrefix("/").trim()
                            val matchIdx = tagStack.indexOfLast { it.tag == closeTag }
                            if (matchIdx >= 0) {
                                while (tagStack.size > matchIdx) {
                                    tagStack.removeAt(tagStack.size - 1)
                                    runCatching { pop() }
                                }
                            } else if (tagStack.isNotEmpty()) {
                                tagStack.removeAt(tagStack.size - 1)
                                runCatching { pop() }
                            }
                        }
                        else -> {
                            val spaceIdx = lower.indexOfFirst { it.isWhitespace() }
                            val tagName = (if (spaceIdx >= 0) lower.substring(0, spaceIdx) else lower).removeSuffix("/")
                            var isUc = false
                            var isSc = false
                            val span: SpanStyle? = when (tagName) {
                                "b" -> SpanStyle(fontWeight = FontWeight.Bold)
                                "i" -> SpanStyle(fontStyle = FontStyle.Italic)
                                "u" -> SpanStyle(textDecoration = TextDecoration.Underline)
                                "s" -> SpanStyle(textDecoration = TextDecoration.LineThrough)
                                "mark" -> SpanStyle(background = Color(0x66FACC15))
                                "uppercase", "uc" -> {
                                    isUc = true
                                    SpanStyle()
                                }
                                "smallcaps", "sc" -> {
                                    isSc = true
                                    SpanStyle(fontSize = (baseFontSizeSp * 0.85f).coerceIn(6f, 96f).sp)
                                }
                                "font" -> {
                                    var col: Color = Color.Unspecified
                                    var fSize = androidx.compose.ui.unit.TextUnit.Unspecified
                                    var fFamily: FontFamily? = null
                                    var fWeight: FontWeight? = null
                                    Regex("""color\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                                        .find(tagContent)?.groupValues?.get(1)?.let { cVal ->
                                            col = parseRichColor(cVal) ?: baseColor
                                        }
                                    Regex("""transparency\s*=\s*["'](\d+(?:\.\d+)?)["']""", RegexOption.IGNORE_CASE)
                                        .find(tagContent)?.groupValues?.get(1)?.toFloatOrNull()?.let { tr ->
                                            val base = if (col != Color.Unspecified) col else baseColor
                                            col = base.copy(alpha = (1f - tr).coerceIn(0f, 1f))
                                        }
                                    Regex("""size\s*=\s*["'](\d+(?:\.\d+)?)["']""", RegexOption.IGNORE_CASE)
                                        .find(tagContent)?.groupValues?.get(1)?.toFloatOrNull()?.let { sz ->
                                            fSize = sz.coerceIn(6f, 96f).sp
                                        }
                                    Regex("""face\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                                        .find(tagContent)?.groupValues?.get(1)?.lowercase()?.let { face ->
                                            fFamily = when {
                                                "mono" in face || "code" in face -> FontFamily.Monospace
                                                "serif" in face && "sans" !in face -> FontFamily.Serif
                                                else -> FontFamily.SansSerif
                                            }
                                        }
                                    Regex("""weight\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                                        .find(tagContent)?.groupValues?.get(1)?.lowercase()?.let { wStr ->
                                            fWeight = when {
                                                "heavy" in wStr || "black" in wStr -> FontWeight.Black
                                                "bold" in wStr -> FontWeight.Bold
                                                "semi" in wStr -> FontWeight.SemiBold
                                                "light" in wStr -> FontWeight.Light
                                                else -> FontWeight.Normal
                                            }
                                        }
                                    SpanStyle(color = col, fontSize = fSize, fontFamily = fFamily, fontWeight = fWeight)
                                }
                                "stroke" -> {
                                    var sCol = Color.Black
                                    Regex("""color\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                                        .find(tagContent)?.groupValues?.get(1)?.let { cVal ->
                                            sCol = parseRichColor(cVal) ?: Color.Black
                                        }
                                    val thick = Regex("""thickness\s*=\s*["'](\d+(?:\.\d+)?)["']""", RegexOption.IGNORE_CASE)
                                        .find(tagContent)?.groupValues?.get(1)?.toFloatOrNull() ?: 1.5f
                                    SpanStyle(shadow = Shadow(color = sCol, offset = Offset(0f, 1f), blurRadius = thick * 2f))
                                }
                                else -> null
                            }
                            if (!lower.endsWith("/") && span != null) {
                                tagStack.add(TagFrame(tagName, isUc, isSc))
                                pushStyle(span)
                            }
                        }
                    }
                    i = closeIdx + 1
                    continue
                }
            } else if (ch == '&') {
                val semi = raw.indexOf(';', i + 1)
                if (semi in (i + 2)..(i + 8)) {
                    val decoded = decodeEntity(raw.substring(i, semi + 1))
                    append(
                        if (tagStack.any { it.uppercase || it.smallCaps }) decoded.uppercase() else decoded
                    )
                    i = semi + 1
                    continue
                }
            }
            val outChar = if (tagStack.any { it.uppercase || it.smallCaps }) ch.uppercaseChar() else ch
            append(outChar)
            i++
        }
    }
}

private fun parseRichColor(raw: String): Color? {
    val trimmed = raw.trim()
    if (trimmed.startsWith("#")) {
        return Color(Color3.fromHex(trimmed).toIntArgb())
    }
    if (trimmed.startsWith("rgb(", ignoreCase = true) && trimmed.endsWith(")")) {
        val parts = trimmed.substring(4, trimmed.length - 1).split(",").mapNotNull { it.trim().toIntOrNull() }
        if (parts.size >= 3) {
            return Color(Color3.fromRgb(parts[0], parts[1], parts[2]).toIntArgb())
        }
    }
    return null
}

private val loadedRobloxFontCache = ConcurrentHashMap<String, FontFamily>()

private fun defaultFontFamilyForName(rawName: String): FontFamily {
    val lower = rawName.lowercase()
    return when {
        "mono" in lower || "code" in lower -> FontFamily.Monospace
        ("serif" in lower && "sans" !in lower) || "bodoni" in lower || "garamond" in lower || "fantasy" in lower -> FontFamily.Serif
        else -> FontFamily.SansSerif
    }
}

@Composable
private fun rememberResolvedRobloxFont(
    assetManager: RbxAssetManager,
    fontFamilyUri: String,
    fontEnumName: String,
    fontWeight: Int,
    italic: Boolean
): FontFamily {
    val fallback = remember(fontFamilyUri, fontEnumName) {
        defaultFontFamilyForName(fontFamilyUri.ifBlank { fontEnumName })
    }
    val cacheKey = remember(fontFamilyUri, fontEnumName, fontWeight, italic) {
        "${fontFamilyUri.lowercase()}|${fontEnumName.lowercase()}|$fontWeight|$italic"
    }
    val cachedNow = loadedRobloxFontCache[cacheKey]
    if (cachedNow != null) return cachedNow
    if (fontFamilyUri.isBlank() && fontEnumName.isBlank()) return fallback

    val state by produceState<FontFamily?>(initialValue = null, key1 = cacheKey) {
        value = withContext(Dispatchers.IO) {
            loadedRobloxFontCache[cacheKey]?.let { return@withContext it }
            val file = assetManager.contentResolver.resolveGuiFontFile(
                fontFamilyUri = fontFamilyUri,
                fontEnumName = fontEnumName,
                desiredWeight = fontWeight,
                italic = italic
            ) ?: return@withContext null
            val loaded = runCatching {
                val tf = Typeface.createFromFile(file)
                FontFamily(ComposeTypeface(tf))
            }.getOrNull()
            if (loaded != null) {
                loadedRobloxFontCache[cacheKey] = loaded
            }
            loaded
        }
    }
    return state ?: fallback
}

@Composable
private fun RenderChildCollection(
    children: List<RbxInstance>,
    containerWPx: Float,
    containerHPx: Float,
    density: Float,
    listLayout: RbxInstance?,
    gridLayout: RbxInstance?,
    pageLayout: RbxInstance?,
    tableLayout: RbxInstance?,
    controller: EngineController,
    assetManager: RbxAssetManager,
    revision: Int
) {
    when {
        pageLayout != null -> {
            val activeIdx = pageLayout.currentPageIndex.coerceIn(0, (children.size - 1).coerceAtLeast(0))
            AnimatedContent(
                targetState = activeIdx,
                transitionSpec = { fadeIn() togetherWith fadeOut() },
                label = "UIPageLayoutTransition",
                modifier = Modifier.fillMaxSize()
            ) { pageIdx ->
                val pageChild = children.getOrNull(pageIdx)
                if (pageChild != null) {
                    GuiNodeRenderer(
                        inst = pageChild,
                        parentWidthPx = containerWPx,
                        parentHeightPx = containerHPx,
                        density = density,
                        inManagedLayout = true,
                        controller = controller,
                        assetManager = assetManager,
                        revision = revision,
                        overrideWidthPx = containerWPx,
                        overrideHeightPx = containerHPx
                    )
                }
            }
        }
        gridLayout != null -> {
            val cellW = (gridLayout.cellSize.xScale * containerWPx + gridLayout.cellSize.xOffset * density).coerceAtLeast(24f)
            val cellH = (gridLayout.cellSize.yScale * containerHPx + gridLayout.cellSize.yOffset * density).coerceAtLeast(24f)
            val padX = (gridLayout.cellPadding.xScale * containerWPx + gridLayout.cellPadding.xOffset * density).coerceAtLeast(0f)
            val padY = (gridLayout.cellPadding.yScale * containerHPx + gridLayout.cellPadding.yOffset * density).coerceAtLeast(0f)
            val cols = max(1, ((containerWPx + padX) / (cellW + padX)).toInt())
            val hAlign = when (gridLayout.horizontalAlignment) {
                0 -> Alignment.CenterHorizontally
                2 -> Alignment.End
                else -> Alignment.Start
            }

            Column(
                verticalArrangement = Arrangement.spacedBy((padY / density).dp),
                horizontalAlignment = hAlign,
                modifier = Modifier.fillMaxSize()
            ) {
                for (rowItems in children.chunked(cols)) {
                    Row(horizontalArrangement = Arrangement.spacedBy((padX / density).dp)) {
                        for (c in rowItems) {
                            GuiNodeRenderer(
                                inst = c,
                                parentWidthPx = containerWPx,
                                parentHeightPx = containerHPx,
                                density = density,
                                inManagedLayout = true,
                                controller = controller,
                                assetManager = assetManager,
                                revision = revision,
                                overrideWidthPx = cellW,
                                overrideHeightPx = cellH
                            )
                        }
                    }
                }
            }
        }
        tableLayout != null -> {
            Column(
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                for (rowChild in children) {
                    val rowSubChildren = rowChild.children
                        .filter { isVisualGuiClass(it.className) }
                        .sortedWith(compareBy<RbxInstance> { it.layoutOrder }.thenBy { it.zIndex })
                    if (rowChild.className == "Frame" && rowSubChildren.isNotEmpty()) {
                        val colW = (containerWPx / rowSubChildren.size.coerceAtLeast(1)).coerceAtLeast(24f)
                        val rowH = (rowChild.guiSize.yScale * containerHPx + rowChild.guiSize.yOffset * density).coerceIn(24f, containerHPx)
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            for (cell in rowSubChildren) {
                                GuiNodeRenderer(
                                    inst = cell,
                                    parentWidthPx = colW,
                                    parentHeightPx = rowH,
                                    density = density,
                                    inManagedLayout = true,
                                    controller = controller,
                                    assetManager = assetManager,
                                    revision = revision,
                                    overrideWidthPx = colW - 4f,
                                    overrideHeightPx = rowH
                                )
                            }
                        }
                    } else {
                        GuiNodeRenderer(
                            inst = rowChild,
                            parentWidthPx = containerWPx,
                            parentHeightPx = containerHPx,
                            density = density,
                            inManagedLayout = true,
                            controller = controller,
                            assetManager = assetManager,
                            revision = revision
                        )
                    }
                }
            }
        }
        listLayout != null -> {
            val padDp = (listLayout.listPadding.resolve(
                if (listLayout.fillDirectionVertical) containerHPx else containerWPx,
                density
            ) / density).coerceAtLeast(0f).dp
            if (listLayout.listWraps) {
                RenderWrappingListLayout(
                    children = children,
                    containerWPx = containerWPx,
                    containerHPx = containerHPx,
                    density = density,
                    vertical = listLayout.fillDirectionVertical,
                    padDp = padDp,
                    controller = controller,
                    assetManager = assetManager,
                    revision = revision
                )
            } else if (listLayout.fillDirectionVertical) {
                val hAlign = when (listLayout.horizontalAlignment) {
                    0 -> Alignment.CenterHorizontally
                    2 -> Alignment.End
                    else -> Alignment.Start
                }
                val vArr = when (listLayout.verticalAlignment) {
                    0 -> Arrangement.spacedBy(padDp, Alignment.CenterVertically)
                    2 -> Arrangement.spacedBy(padDp, Alignment.Bottom)
                    else -> Arrangement.spacedBy(padDp, Alignment.Top)
                }
                Column(
                    verticalArrangement = vArr,
                    horizontalAlignment = hAlign,
                    modifier = Modifier.fillMaxSize()
                ) {
                    for (c in children) {
                        val flexChild = c.findFirstChildOfClass("UIFlexItem")
                        val isFlex = flexChild != null && (!flexChild.flexMode.equals("None", ignoreCase = true) || flexChild.growRatio > 0f)
                        val flexMod = if (isFlex) {
                            Modifier.weight((if (flexChild!!.growRatio > 0f) flexChild.growRatio else 1f).coerceIn(0.05f, 20f))
                        } else Modifier
                        GuiNodeRenderer(
                            inst = c,
                            parentWidthPx = containerWPx,
                            parentHeightPx = containerHPx,
                            density = density,
                            inManagedLayout = true,
                            controller = controller,
                            assetManager = assetManager,
                            revision = revision,
                            flexModifier = flexMod,
                            flexVertical = isFlex
                        )
                    }
                }
            } else {
                val vAlign = when (listLayout.verticalAlignment) {
                    0 -> Alignment.CenterVertically
                    2 -> Alignment.Bottom
                    else -> Alignment.Top
                }
                val hArr = when (listLayout.horizontalAlignment) {
                    0 -> Arrangement.spacedBy(padDp, Alignment.CenterHorizontally)
                    2 -> Arrangement.spacedBy(padDp, Alignment.End)
                    else -> Arrangement.spacedBy(padDp, Alignment.Start)
                }
                Row(
                    horizontalArrangement = hArr,
                    verticalAlignment = vAlign,
                    modifier = Modifier.fillMaxSize()
                ) {
                    for (c in children) {
                        val flexChild = c.findFirstChildOfClass("UIFlexItem")
                        val isFlex = flexChild != null && (!flexChild.flexMode.equals("None", ignoreCase = true) || flexChild.growRatio > 0f)
                        val flexMod = if (isFlex) {
                            Modifier.weight((if (flexChild!!.growRatio > 0f) flexChild.growRatio else 1f).coerceIn(0.05f, 20f))
                        } else Modifier
                        GuiNodeRenderer(
                            inst = c,
                            parentWidthPx = containerWPx,
                            parentHeightPx = containerHPx,
                            density = density,
                            inManagedLayout = true,
                            controller = controller,
                            assetManager = assetManager,
                            revision = revision,
                            flexModifier = flexMod,
                            flexHorizontal = isFlex
                        )
                    }
                }
            }
        }
        else -> {
            for (c in children) {
                GuiNodeRenderer(c, containerWPx, containerHPx, density, false, controller, assetManager, revision)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RenderWrappingListLayout(
    children: List<RbxInstance>,
    containerWPx: Float,
    containerHPx: Float,
    density: Float,
    vertical: Boolean,
    padDp: androidx.compose.ui.unit.Dp,
    controller: EngineController,
    assetManager: RbxAssetManager,
    revision: Int
) {
    if (vertical) {
        FlowColumn(
            verticalArrangement = Arrangement.spacedBy(padDp),
            horizontalArrangement = Arrangement.spacedBy(padDp),
            modifier = Modifier.fillMaxSize()
        ) {
            for (c in children) {
                GuiNodeRenderer(c, containerWPx, containerHPx, density, true, controller, assetManager, revision)
            }
        }
    } else {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(padDp),
            verticalArrangement = Arrangement.spacedBy(padDp),
            modifier = Modifier.fillMaxSize()
        ) {
            for (c in children) {
                GuiNodeRenderer(c, containerWPx, containerHPx, density, true, controller, assetManager, revision)
            }
        }
    }
}

private fun isVisualGuiClass(className: String): Boolean = className in setOf(
    "Frame", "CanvasGroup", "ScrollingFrame", "ViewportFrame", "TextLabel", "TextButton", "TextBox", "ImageLabel", "ImageButton"
)

@Composable
private fun ProximityPromptPill(
    prompt: ActivePromptUi,
    containerWPx: Float,
    containerHPx: Float,
    density: Float,
    onTrigger: () -> Unit
) {
    var holding by remember(prompt.promptId) { mutableStateOf(false) }
    var holdProgress by remember(prompt.promptId) { mutableFloatStateOf(0f) }

    LaunchedEffect(holding, prompt.promptId, prompt.holdDuration) {
        if (!holding) {
            holdProgress = 0f
            return@LaunchedEffect
        }
        val dur = prompt.holdDuration
        if (dur <= 0.05f) {
            onTrigger()
            holding = false
            return@LaunchedEffect
        }
        val stepMs = 20L
        var elapsed = 0f
        while (holding && elapsed < dur) {
            delay(stepMs)
            elapsed += stepMs / 1000f
            holdProgress = (elapsed / dur).coerceIn(0f, 1f)
        }
        if (holding && elapsed >= dur) {
            onTrigger()
        }
        holding = false
        holdProgress = 0f
    }

    val scaleX = containerWPx / prompt.viewWidth.toFloat().coerceAtLeast(1f)
    val scaleY = containerHPx / prompt.viewHeight.toFloat().coerceAtLeast(1f)
    val pillW = 164f * density
    val pillH = 54f * density
    val px = (prompt.screenX * scaleX - pillW * 0.5f).coerceIn(16f * density, (containerWPx - pillW - 16f * density).coerceAtLeast(16f * density))
    val py = (prompt.screenY * scaleY - pillH * 0.5f).coerceIn(72f * density, (containerHPx - pillH - 96f * density).coerceAtLeast(72f * density))

    Surface(
        color = Color(0xE0111622),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.5.dp, Color(0xAA38BDF8)),
        modifier = Modifier
            .offset { IntOffset(px.roundToInt(), py.roundToInt()) }
            .defaultMinSize(minWidth = 140.dp, minHeight = 48.dp)
            .pointerInput(prompt.promptId, prompt.holdDuration) {
                detectTapGestures(
                    onPress = {
                        holding = true
                        tryAwaitRelease()
                        holding = false
                    }
                )
            }
            .testTag("proximity_prompt_card")
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF1E293B))
            ) {
                if (holdProgress > 0.01f) {
                    CircularProgressIndicator(
                        progress = { holdProgress },
                        strokeWidth = 3.dp,
                        color = Color(0xFF38BDF8),
                        modifier = Modifier.fillMaxSize()
                    )
                }
                Text(
                    text = prompt.keyboardKey.take(1).ifBlank { "E" },
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp
                )
            }
            Column {
                Text(
                    text = prompt.actionText,
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (prompt.objectText.isNotBlank()) {
                    Text(
                        text = prompt.objectText,
                        color = Color(0xFF94A3B8),
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun RobloxImageContent(
    bitmap: android.graphics.Bitmap,
    contentDescription: String,
    scaleType: String,
    sliceCenter: com.example.rbx.model.RbxRect,
    sliceScale: Float,
    alpha: Float,
    colorFilter: ColorFilter?,
    density: Float
) {
    val imgBmp = remember(bitmap) { bitmap.asImageBitmap() }
    val bw = bitmap.width
    val bh = bitmap.height
    val hasValidSlice = scaleType.equals("Slice", ignoreCase = true) &&
        bw > 2 && bh > 2 &&
        (sliceCenter.max.x > sliceCenter.min.x || sliceCenter.min.x > 0f || sliceCenter.min.y > 0f)

    when {
        hasValidSlice -> {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val dstW = size.width.roundToInt().coerceAtLeast(1)
                val dstH = size.height.roundToInt().coerceAtLeast(1)
                val sx1 = sliceCenter.min.x.roundToInt().coerceIn(0, bw - 1)
                val sy1 = sliceCenter.min.y.roundToInt().coerceIn(0, bh - 1)
                val sx2 = sliceCenter.max.x.roundToInt().coerceIn(sx1 + 1, bw)
                val sy2 = sliceCenter.max.y.roundToInt().coerceIn(sy1 + 1, bh)

                val sc = (sliceScale * density).coerceAtLeast(0.25f)
                val leftDst = (sx1 * sc).roundToInt().coerceIn(0, dstW / 2)
                val rightDst = ((bw - sx2) * sc).roundToInt().coerceIn(0, dstW - leftDst)
                val topDst = (sy1 * sc).roundToInt().coerceIn(0, dstH / 2)
                val bottomDst = ((bh - sy2) * sc).roundToInt().coerceIn(0, dstH - topDst)
                val midDstW = (dstW - leftDst - rightDst).coerceAtLeast(0)
                val midDstH = (dstH - topDst - bottomDst).coerceAtLeast(0)

                val srcXs = intArrayOf(0, sx1, sx2, bw)
                val srcYs = intArrayOf(0, sy1, sy2, bh)
                val dstXs = intArrayOf(0, leftDst, leftDst + midDstW, dstW)
                val dstYs = intArrayOf(0, topDst, topDst + midDstH, dstH)

                for (row in 0..2) {
                    val sh = srcYs[row + 1] - srcYs[row]
                    val dh = dstYs[row + 1] - dstYs[row]
                    if (sh <= 0 || dh <= 0) continue
                    for (col in 0..2) {
                        val sw = srcXs[col + 1] - srcXs[col]
                        val dw = dstXs[col + 1] - dstXs[col]
                        if (sw <= 0 || dw <= 0) continue
                        drawImage(
                            image = imgBmp,
                            srcOffset = IntOffset(srcXs[col], srcYs[row]),
                            srcSize = IntSize(sw, sh),
                            dstOffset = IntOffset(dstXs[col], dstYs[row]),
                            dstSize = IntSize(dw, dh),
                            alpha = alpha,
                            colorFilter = colorFilter
                        )
                    }
                }
            }
        }
        scaleType.equals("Tile", ignoreCase = true) && bw > 0 && bh > 0 -> {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val tileW = (bw * density).roundToInt().coerceIn(8, 2048)
                val tileH = (bh * density).roundToInt().coerceIn(8, 2048)
                val maxX = size.width.roundToInt()
                val maxY = size.height.roundToInt()
                var y = 0
                var rows = 0
                while (y < maxY && rows < 32) {
                    var x = 0
                    var cols = 0
                    while (x < maxX && cols < 32) {
                        drawImage(
                            image = imgBmp,
                            srcOffset = IntOffset.Zero,
                            srcSize = IntSize(bw, bh),
                            dstOffset = IntOffset(x, y),
                            dstSize = IntSize(tileW, tileH),
                            alpha = alpha,
                            colorFilter = colorFilter
                        )
                        x += tileW
                        cols++
                    }
                    y += tileH
                    rows++
                }
            }
        }
        else -> {
            val contentScale = when {
                scaleType.equals("Crop", ignoreCase = true) -> ContentScale.Crop
                scaleType.equals("Fit", ignoreCase = true) -> ContentScale.Fit
                else -> ContentScale.FillBounds
            }
            Image(
                bitmap = imgBmp,
                contentDescription = contentDescription,
                alpha = alpha,
                colorFilter = colorFilter,
                contentScale = contentScale,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

