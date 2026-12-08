package com.example.rbx.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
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
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.rbx.engine.ActivePromptUi
import com.example.rbx.engine.EngineController
import com.example.rbx.engine.EngineHudState
import com.example.rbx.engine.RbxAssetManager
import com.example.rbx.model.RbxInstance
import kotlinx.coroutines.delay
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Renders live cloned PlayerGui ScreenGuis (ScrollingFrame, UIListLayout, UIGridLayout, UIPageLayout,
 * UITableLayout, UIAspectRatioConstraint, UIScale, UIGradient, UIPadding, TextBox, UICorner, UIStroke),
 * BillboardGuis, and perspective-projected 3D SurfaceGuis.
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
    overrideHeightPx: Float? = null
) {
    if (!inst.guiVisible) return

    val uiScaleChild = inst.findFirstChildOfClass("UIScale")
    val scaleFactor = (uiScaleChild?.uiScale ?: 1f).coerceIn(0.1f, 5f)
    val aspectChild = inst.findFirstChildOfClass("UIAspectRatioConstraint")

    var wPx = overrideWidthPx
        ?: (inst.guiSize.xScale * parentWidthPx + inst.guiSize.xOffset * density).coerceAtLeast(1f)
    var hPx = overrideHeightPx
        ?: (inst.guiSize.yScale * parentHeightPx + inst.guiSize.yOffset * density).coerceAtLeast(1f)

    if (aspectChild != null) {
        val ratio = aspectChild.aspectRatio.coerceIn(0.1f, 10f)
        if (wPx / hPx > ratio) {
            wPx = hPx * ratio
        } else {
            hPx = wPx / ratio
        }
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
        Modifier
    } else {
        Modifier.offset { IntOffset(xPx.roundToInt(), yPx.roundToInt()) }
    }

    mod = mod
        .size(width = (wPx / density).dp, height = (hPx / density).dp)
        .let { if (isButton) it.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp) else it }
        .clip(shape)
        .background(bgBrush, shape)

    if (strokeChild != null) {
        mod = mod.border(
            BorderStroke(strokeChild.strokeThickness.dp, Color(strokeChild.strokeColor.toIntArgb())),
            shape
        )
    } else if (inst.borderSizePixel > 0 && bgAlpha > 0.05f && cornerChild == null) {
        mod = mod.border(
            BorderStroke(1.dp, Color(0x44000000)),
            shape
        )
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
        // Image content
        if ((inst.className == "ImageLabel" || inst.className == "ImageButton") && inst.imageUrl.isNotBlank()) {
            val bmp = remember(inst.imageUrl, revision) {
                assetManager.normalizeAssetId(inst.imageUrl)?.let { assetManager.decodedBitmaps[it] }
            }
            if (bmp != null) {
                val imgTint = if (inst.imageColor != com.example.rbx.model.Color3.WHITE) {
                    ColorFilter.tint(Color(inst.imageColor.toIntArgb()), BlendMode.Modulate)
                } else null
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = inst.name,
                    alpha = (1f - inst.imageTransparency).coerceIn(0f, 1f),
                    colorFilter = imgTint,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }

        // Static text content (TextLabel / TextButton)
        if (inst.className == "TextLabel" || inst.className == "TextButton") {
            val fontSizeSp = if (inst.textScaled) {
                ((hPx / density) * 0.42f).coerceIn(8f, 44f)
            } else {
                (inst.textSize * scaleFactor).coerceIn(6f, 96f)
            }
            val textAlpha = (1f - inst.textTransparency).coerceIn(0f, 1f)
            Text(
                text = inst.labelText,
                color = Color(inst.textColor.toIntArgb()).copy(alpha = textAlpha),
                fontSize = fontSizeSp.sp,
                fontWeight = if (isButton) FontWeight.Bold else FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                maxLines = if (inst.textWrapped) 6 else 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = if (wPx / density > 44f) 6.dp else 2.dp)
            )
        }

        // Interactive TextBox (BasicTextField synced with Luau Focused/FocusLost/Text)
        if (inst.className == "TextBox") {
            val focusManager = LocalFocusManager.current
            var textValue by remember(inst.id, revision, inst.labelText) {
                mutableStateOf(inst.labelText)
            }
            var hadFocus by remember(inst.id) { mutableStateOf(false) }
            val safeTag = "gui_textbox_${inst.name.lowercase().replace(Regex("[^a-z0-9]+"), "_")}"

            BasicTextField(
                value = textValue,
                onValueChange = { next ->
                    if (inst.textEditable) {
                        textValue = next
                        controller.updateTextBoxText(inst.id, next)
                    }
                },
                enabled = inst.textEditable,
                singleLine = !inst.textWrapped,
                textStyle = TextStyle(
                    color = Color(inst.textColor.toIntArgb()),
                    fontSize = (inst.textSize * scaleFactor).coerceIn(8f, 48f).sp,
                    textAlign = TextAlign.Start
                ),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(
                    onDone = {
                        focusManager.clearFocus()
                        controller.fireTextBoxFocusLost(inst.id, enterPressed = true)
                        hadFocus = false
                    }
                ),
                cursorBrush = SolidColor(Color(inst.textColor.toIntArgb())),
                decorationBox = { inner ->
                    Box(
                        contentAlignment = Alignment.CenterStart,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        if (textValue.isEmpty() && inst.placeholderText.isNotEmpty()) {
                            Text(
                                text = inst.placeholderText,
                                color = Color(inst.placeholderColor.toIntArgb()),
                                fontSize = (inst.textSize * scaleFactor).coerceIn(8f, 48f).sp,
                                maxLines = 1,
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
                            if (inst.clearTextOnFocus && textValue.isNotEmpty()) {
                                textValue = ""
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
                val canvasWPx = max(innerW, inst.canvasSize.xScale * innerW + inst.canvasSize.xOffset * density)
                val canvasHPx = max(innerH, inst.canvasSize.yScale * innerH + inst.canvasSize.yOffset * density)
                val needVert = canvasHPx > innerH + 2f || listLayout?.fillDirectionVertical == true || gridLayout != null
                val needHoriz = canvasWPx > innerW + 2f || (listLayout != null && !listLayout.fillDirectionVertical)

                var scrollMod = contentModifier
                if (needVert) scrollMod = scrollMod.verticalScroll(rememberScrollState())
                if (needHoriz) scrollMod = scrollMod.horizontalScroll(rememberScrollState())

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
            if (listLayout.fillDirectionVertical) {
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
                        GuiNodeRenderer(c, containerWPx, containerHPx, density, true, controller, assetManager, revision)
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
                        GuiNodeRenderer(c, containerWPx, containerHPx, density, true, controller, assetManager, revision)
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

private fun isVisualGuiClass(className: String): Boolean = className in setOf(
    "Frame", "ScrollingFrame", "TextLabel", "TextButton", "TextBox", "ImageLabel", "ImageButton"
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
