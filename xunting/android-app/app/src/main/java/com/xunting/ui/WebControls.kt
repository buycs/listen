package com.xunting.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xunting.ui.theme.LocalHearthColors

/*
 * 炉边 Hearth 统一基础滑块与倍速刻度控件（全面适配日夜双主题，完整保留 SliderTouchPolicy 防误触算法）。
 */

/** 与网页等距 7 点细刻度一致（0.5 ~ 2.0，每 0.25 一格） */
private val speedScaleMarks = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f)

/**
 * 与网页「设 A 点复读」按钮内联 SVG 同款图标：两段带间隙的圆角折线箭头
 * （16 视口、1.5 描边、圆头圆角），随按钮文字颜色着色
 */
val WebAbLoopIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "WebAbLoop",
        defaultWidth = 16.dp,
        defaultHeight = 16.dp,
        viewportWidth = 16f,
        viewportHeight = 16f
    ).apply {
        val stroke = SolidColor(Color.Black)
        listOf(
            "M2.5 7.5V6a2 2 0 0 1 2-2h9",
            "M11 1.5 13.5 4 11 6.5",
            "M13.5 8.5v1.5a2 2 0 0 1-2 2h-9",
            "M5 9.5 2.5 12 5 14.5"
        ).forEach { d ->
            // 每段路径必须用独立的解析器：PathParser 复用内部节点列表，共享会让后一段覆盖前一段
            addPath(
                pathData = PathParser().parsePathString(d).toNodes().toList(),
                fill = null,
                stroke = stroke,
                strokeLineWidth = 1.5f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            )
        }
    }.build()
}

/**
 * 滑块防误触与步进吸附纯算法策略（便于单测验证）：
 * - 进度条：禁用轨道单点跳变，仅允许按住拇指拖动或按住 ≥ 250ms 后横向拖动，纵向划屏放行给页面滚动。
 * - 倍速 / 音量：按步进（0.05x / 5%）离散吸附，要求明显横向拖动才接管，避免纵向滚屏划飞数值。
 */
internal object SliderTouchPolicy {
    const val LONG_PRESS_DRAG_MS = 250L

    enum class DragDecision {
        CONTINUE,
        START_DRAG,
        YIELD_TO_SCROLL
    }

    /** 按步进吸附并钳制到合法范围，规避二进制浮点尾差（如 1.1500001f） */
    fun snapValue(
        raw: Float,
        valueRange: ClosedFloatingPointRange<Float>,
        step: Float
    ): Float {
        val clamped = raw.coerceIn(valueRange.start, valueRange.endInclusive)
        if (step <= 0f) return clamped
        val stepCount = kotlin.math.round((clamped - valueRange.start) / step)
        val snapped = valueRange.start + stepCount * step
        val rounded = (kotlin.math.round(snapped.toDouble() * 10000.0) / 10000.0).toFloat()
        return rounded.coerceIn(valueRange.start, valueRange.endInclusive)
    }

    /** 判断落点是否在滑块拇指触控热区内 */
    fun isInsideThumbHitArea(
        downX: Float,
        thumbCenterX: Float,
        hitRadiusPx: Float
    ): Boolean = kotlin.math.abs(downX - thumbCenterX) <= hitRadiusPx

    /** 判定当前指针移动应继续等待、正式接管滑块拖动，还是让给外层纵向滚动 */
    fun evaluateDragStart(
        dx: Float,
        dy: Float,
        touchSlop: Float,
        startedOnThumb: Boolean,
        holdDurationMs: Long,
        requireThumbOrLongPressDrag: Boolean
    ): DragDecision {
        val absDx = kotlin.math.abs(dx)
        val absDy = kotlin.math.abs(dy)
        // 纵向位移主导时优先交还外层页面滚动
        if (absDy >= touchSlop && absDy >= absDx) {
            return DragDecision.YIELD_TO_SCROLL
        }
        val thumbSlop = (touchSlop * 0.5f).coerceAtLeast(1f)
        if (requireThumbOrLongPressDrag) {
            if (startedOnThumb) {
                return if (absDx >= thumbSlop && absDx > absDy) {
                    DragDecision.START_DRAG
                } else {
                    DragDecision.CONTINUE
                }
            }
            return if (holdDurationMs >= LONG_PRESS_DRAG_MS && absDx >= touchSlop && absDx > absDy * 1.15f) {
                DragDecision.START_DRAG
            } else {
                DragDecision.CONTINUE
            }
        }
        val requiredDx = if (startedOnThumb) thumbSlop else touchSlop
        val dominanceRatio = if (startedOnThumb) 1.0f else 1.15f
        return if (absDx >= requiredDx && absDx > absDy * dominanceRatio) {
            DragDecision.START_DRAG
        } else {
            DragDecision.CONTINUE
        }
    }
}

/**
 * 与网页 v230 防误触滑块同款的滑动条：6dp 圆角轨道 + 主色进度填充 + 20dp 空心圆环滑块
 * （内部 surface 填充 + 2.5dp accent 描边 + 轻投影）。
 * 滑块圆心可移动范围与网页一致：两端各留一个滑块半径。
 *
 * @param step > 0 时按该步进离散吸附（如倍速 0.05f、音量 5f）
 * @param allowTapToJump 为 false 时禁止轨道单点直接跳变，仅支持横向拖动
 * @param requireThumbOrLongPressDrag 为 true 时仅允许按住拇指拖动或按住 ≥250ms 后横向拖动（防误触进度条）
 */
@Composable
fun WebSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    enabled: Boolean = true,
    step: Float = 0f,
    allowTapToJump: Boolean = true,
    requireThumbOrLongPressDrag: Boolean = false,
    containerHeight: Dp = 8.dp,
    onValueChangeFinished: (() -> Unit)? = null
) {
    val currentOnValueChange by rememberUpdatedState(onValueChange)
    val currentOnValueChangeFinished by rememberUpdatedState(onValueChangeFinished)
    val primary = MaterialTheme.colorScheme.primary
    val surface = MaterialTheme.colorScheme.surface
    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    val extended = LocalHearthColors.current
    val trackHeight = 6.dp
    val thumbSize = 20.dp
    val thumbRadius = thumbSize / 2
    val thumbHitRadius = 24.dp
    val resolvedHeight = containerHeight.coerceAtLeast(trackHeight)
    val touchHeight = if (resolvedHeight > 28.dp) resolvedHeight else 28.dp
    val span = (valueRange.endInclusive - valueRange.start).takeIf { it > 0f } ?: 1f
    val fraction = ((value - valueRange.start) / span).coerceIn(0f, 1f)
    val currentFraction by rememberUpdatedState(fraction)

    BoxWithConstraints(
        // 默认 8dp 轨道高度保持兼容；播控倍速/音量等场景传入 32dp 完整包裹 20dp 空心圆环手柄且无多余上下空白
        // 横向必须左对齐：滑块以左端为起点按比例偏移；纵向居中于轨道
        modifier = modifier
            .fillMaxWidth()
            .height(resolvedHeight),
        contentAlignment = Alignment.CenterStart
    ) {
        val travel = (maxWidth - thumbSize).coerceAtLeast(0.dp)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(trackHeight)
                .background(trackColor, CircleShape)
        )
        Box(
            modifier = Modifier
                .width(thumbRadius + travel * fraction)
                .height(trackHeight)
                .background(primary, CircleShape)
        )
        Box(
            modifier = Modifier
                .offset(x = travel * fraction)
                // 滑块 20dp 高于 8dp 的布局高度，必须用 requiredSize 才不会被父约束压扁
                .requiredSize(thumbSize)
                .shadow(
                    elevation = 3.dp,
                    shape = CircleShape,
                    clip = false,
                    ambientColor = Color.Black.copy(alpha = if (extended.isDark) 0.36f else 0.18f),
                    spotColor = Color.Black.copy(alpha = if (extended.isDark) 0.36f else 0.18f)
                )
                .background(surface, CircleShape)
                .border(2.5.dp, primary, CircleShape)
        )
        // 触控区：至少 28dp 方便捏住拇指，不额外撑高布局
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .requiredHeight(touchHeight)
                .wrapContentHeight(Alignment.CenterVertically, unbounded = true)
                .semantics {
                    progressBarRangeInfo = ProgressBarRangeInfo(value, valueRange)
                    if (enabled) {
                        setProgress { target ->
                            val snapped = SliderTouchPolicy.snapValue(target, valueRange, step)
                            currentOnValueChange(snapped)
                            currentOnValueChangeFinished?.invoke()
                            true
                        }
                    }
                }
                .pointerInput(enabled, valueRange, step, allowTapToJump, requireThumbOrLongPressDrag) {
                    if (!enabled) return@pointerInput
                    fun valueFromX(x: Float): Float {
                        val radius = thumbRadius.toPx()
                        val usable = (size.width - 2f * radius).coerceAtLeast(1f)
                        val f = ((x - radius) / usable).coerceIn(0f, 1f)
                        val raw = valueRange.start + f * span
                        return SliderTouchPolicy.snapValue(raw, valueRange, step)
                    }
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val radius = thumbRadius.toPx()
                        val usable = (size.width - 2f * radius).coerceAtLeast(1f)
                        val thumbCenterX = radius + currentFraction * usable
                        val startedOnThumb = SliderTouchPolicy.isInsideThumbHitArea(
                            downX = down.position.x,
                            thumbCenterX = thumbCenterX,
                            hitRadiusPx = thumbHitRadius.toPx()
                        )
                        val downTimeMs = down.uptimeMillis
                        var dragging = false
                        var released = false
                        var lastX = down.position.x
                        var lastEmitted: Float? = null
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            lastX = change.position.x
                            if (!change.pressed) {
                                released = true
                                break
                            }
                            if (!dragging) {
                                val dx = change.position.x - down.position.x
                                val dy = change.position.y - down.position.y
                                val holdMs = (change.uptimeMillis - downTimeMs).coerceAtLeast(0L)
                                when (
                                    SliderTouchPolicy.evaluateDragStart(
                                        dx = dx,
                                        dy = dy,
                                        touchSlop = viewConfiguration.touchSlop,
                                        startedOnThumb = startedOnThumb,
                                        holdDurationMs = holdMs,
                                        requireThumbOrLongPressDrag = requireThumbOrLongPressDrag
                                    )
                                ) {
                                    SliderTouchPolicy.DragDecision.YIELD_TO_SCROLL -> return@awaitEachGesture
                                    SliderTouchPolicy.DragDecision.CONTINUE -> continue
                                    SliderTouchPolicy.DragDecision.START_DRAG -> dragging = true
                                }
                            }
                            change.consume()
                            val nextValue = valueFromX(change.position.x)
                            if (lastEmitted == null || nextValue != lastEmitted) {
                                lastEmitted = nextValue
                                currentOnValueChange(nextValue)
                            }
                        }
                        if (!dragging) {
                            // 禁用单点跳变时直接忽略轻点轨道；允许点按跳变时仅在正常抬起后生效
                            if (!allowTapToJump || !released) return@awaitEachGesture
                            currentOnValueChange(valueFromX(lastX))
                        }
                        currentOnValueChangeFinished?.invoke()
                    }
                }
        )
    }
}

/**
 * 与网页 button.sm 同款的小号按钮（12sp 半粗、深绿文字、9dp 圆角）：
 * tonal=true 为浅绿底（网页 .tonal），否则为透明底 + 浅灰绿 1dp 描边（网页 .outline）。
 * 上下留白 4dp：配合播控标题行局部关闭 M3 48dp 最小交互高度，避免按钮撑高标题行后与滑条之间出现宽缝。
 */
@Composable
fun WebSmallButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, tonal: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
        Surface(
            onClick = onClick,
            modifier = modifier,
            shape = RoundedCornerShape(999.dp),
            color = if (tonal) colors.primaryContainer else colors.surface,
            contentColor = if (tonal) colors.onPrimaryContainer else colors.onSurfaceVariant,
            border = if (tonal) null else BorderStroke(1.dp, extended.lineStrong)
        ) {
            Text(
                text = label,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                fontSize = 12.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.SemiBold,
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

/**
 * 等距 7 点细刻度标尺（每 0.25 一格：0.5 / 0.75 / 1.0 / 1.25 / 1.5 / 1.75 / 2.0）：
 * 1dp 短竖线 + 11sp 等宽数字标签，当前倍速附近的刻度高亮并加粗竖线为 2dp，点击任意刻度直达。
 */
@Composable
fun SpeedScaleRuler(speed: Float, onPick: (Float) -> Unit, modifier: Modifier = Modifier) {
    val primary = MaterialTheme.colorScheme.primary
    val muted = LocalHearthColors.current.ink3
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp)
            .height(24.dp)
    ) {
        val innerWidth = maxWidth
        val markWidth = 36.dp
        speedScaleMarks.forEach { mark ->
            val fraction = (mark - 0.5f) / 1.5f
            val isNear = kotlin.math.abs(speed - mark) < 0.03f
            val label = if (mark % 0.25f == 0f && mark % 0.5f != 0f) {
                "%.2f".format(mark)
            } else {
                "%.1f".format(mark)
            }
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .offset(x = innerWidth * fraction - markWidth / 2)
                    .width(markWidth)
                    .clickable { onPick(mark) }
            ) {
                Box(
                    modifier = Modifier
                        .width(if (isNear) 2.dp else 1.dp)
                        .height(6.dp)
                        .background(if (isNear) primary else muted.copy(alpha = 0.45f))
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = label,
                    fontSize = 11.sp,
                    lineHeight = 13.sp,
                    fontWeight = if (isNear) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (isNear) primary else muted,
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}
