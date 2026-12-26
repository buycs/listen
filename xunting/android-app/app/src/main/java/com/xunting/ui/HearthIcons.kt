package com.xunting.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/**
 * 拾级伴听 · 炉边 Hearth 统一线性矢量图标库（24×24 画布，统一 1.75px 描边、圆头圆角，零 Emoji）。
 */
object HearthIcons {
    private const val STROKE = 1.75f

    private fun lineIcon(
        name: String,
        paths: List<String>,
        strokeWidth: Float = STROKE,
        filledPaths: List<String> = emptyList()
    ): ImageVector = ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        val stroke = SolidColor(Color.Black)
        val fill = SolidColor(Color.Black)
        paths.forEach { d ->
            addPath(
                pathData = PathParser().parsePathString(d).toNodes().toList(),
                fill = null,
                stroke = stroke,
                strokeLineWidth = strokeWidth,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            )
        }
        filledPaths.forEach { d ->
            addPath(
                pathData = PathParser().parsePathString(d).toNodes().toList(),
                fill = fill,
                stroke = null
            )
        }
    }.build()

    /** 品牌徽标：极简耳机 + 中央播放三角 */
    val BrandMark: ImageVector by lazy {
        lineIcon(
            name = "HearthBrandMark",
            paths = listOf(
                "M4.5 13.5v-1.5a7.5 7.5 0 0 1 15 0v1.5",
                "M4.5 14a2 2 0 0 1 2-2h1a1 1 0 0 1 1 1v4.5a1 1 0 0 1-1 1h-1a2 2 0 0 1-2-2z",
                "M15.5 13a1 1 0 0 1 1-1h1a2 2 0 0 1 2 2v2.5a2 2 0 0 1-2 2h-1a1 1 0 0 1-1-1z"
            ),
            filledPaths = listOf(
                "M10.5 11.2 14.8 13.8 10.5 16.4z"
            )
        )
    }

    /** 收音机 / 播控 Tab */
    val Radio: ImageVector by lazy {
        lineIcon(
            name = "HearthRadio",
            paths = listOf(
                "M4 9h16a2 2 0 0 1 2 2v7a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2v-7a2 2 0 0 1 2-2z",
                "M16.5 4.5 7 9",
                "M8.5 14.5m-2.5 0a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0 -5 0",
                "M14.5 13h4",
                "M14.5 16h4"
            )
        )
    }

    /** 日历 / 计划 Tab */
    val Calendar: ImageVector by lazy {
        lineIcon(
            name = "HearthCalendar",
            paths = listOf(
                "M5 5h14a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2z",
                "M16 3v4",
                "M8 3v4",
                "M3 10h18"
            )
        )
    }

    /** 资源库 / 文件夹 */
    val Folder: ImageVector by lazy {
        lineIcon(
            name = "HearthFolder",
            paths = listOf(
                "M3 7a2 2 0 0 1 2-2h4l2 2h8a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z"
            )
        )
    }

    /** 资源库书架 Tab */
    val Library: ImageVector by lazy {
        lineIcon(
            name = "HearthLibrary",
            paths = listOf(
                "M4 5v14",
                "M9 5v14",
                "M14 5l6 14",
                "M3 19h18"
            )
        )
    }

    /** 设置 / 滑杆 Tab */
    val Settings: ImageVector by lazy {
        lineIcon(
            name = "HearthSettings",
            paths = listOf(
                "M4 7h4",
                "M12 7h8",
                "M10 7m-2 0a2 2 0 1 0 4 0a2 2 0 1 0 -4 0",
                "M4 17h10",
                "M18 17h2",
                "M16 17m-2 0a2 2 0 1 0 4 0a2 2 0 1 0 -4 0",
                "M4 12h12",
                "M20 12h0"
            )
        )
    }

    /** 太阳（切换至日间暖纸） */
    val Sun: ImageVector by lazy {
        lineIcon(
            name = "HearthSun",
            paths = listOf(
                "M12 12m-4 0a4 4 0 1 0 8 0a4 4 0 1 0 -8 0",
                "M12 2.5v2",
                "M12 19.5v2",
                "M4.9 4.9l1.4 1.4",
                "M17.7 17.7l1.4 1.4",
                "M2.5 12h2",
                "M19.5 12h2",
                "M4.9 19.1l1.4-1.4",
                "M17.7 6.3l1.4-1.4"
            )
        )
    }

    /** 月亮（切换至夜间暖暗） */
    val Moon: ImageVector by lazy {
        lineIcon(
            name = "HearthMoon",
            paths = listOf(
                "M20.2 14.4A8.5 8.5 0 0 1 9.6 3.8a8.5 8.5 0 1 0 10.6 10.6z"
            )
        )
    }

    /** 播放（实心圆角三角） */
    val PlaySolid: ImageVector by lazy {
        lineIcon(
            name = "HearthPlaySolid",
            paths = emptyList(),
            filledPaths = listOf(
                "M8.2 5.4c0-1 1.1-1.6 1.9-1.1l9.7 6.6c.7.5.7 1.7 0 2.2l-9.7 6.6c-.8.5-1.9-.1-1.9-1.1z"
            )
        )
    }

    /** 暂停（实心双竖） */
    val PauseSolid: ImageVector by lazy {
        lineIcon(
            name = "HearthPauseSolid",
            paths = emptyList(),
            filledPaths = listOf(
                "M6.5 5a1.5 1.5 0 0 1 1.5-1.5h1.6A1.5 1.5 0 0 1 11.1 5v14a1.5 1.5 0 0 1-1.5 1.5H8A1.5 1.5 0 0 1 6.5 19z",
                "M12.9 5a1.5 1.5 0 0 1 1.5-1.5H16a1.5 1.5 0 0 1 1.5 1.5v14a1.5 1.5 0 0 1-1.5 1.5h-1.6a1.5 1.5 0 0 1-1.5-1.5z"
            )
        )
    }

    /** 圆圈播放 */
    val PlayCircle: ImageVector by lazy {
        lineIcon(
            name = "HearthPlayCircle",
            paths = listOf(
                "M12 12m-9 0a9 9 0 1 0 18 0a9 9 0 1 0 -18 0",
                "M10 8.8l5.2 3.2L10 15.2z"
            )
        )
    }

    /** 圆圈暂停 */
    val PauseCircle: ImageVector by lazy {
        lineIcon(
            name = "HearthPauseCircle",
            paths = listOf(
                "M12 12m-9 0a9 9 0 1 0 18 0a9 9 0 1 0 -18 0",
                "M10 9v6",
                "M14 9v6"
            )
        )
    }

    /** 上一首 */
    val SkipPrev: ImageVector by lazy {
        lineIcon(
            name = "HearthSkipPrev",
            paths = listOf(
                "M6 5v14",
                "M18 6.5 9.5 12 18 17.5z"
            )
        )
    }

    /** 下一首 */
    val SkipNext: ImageVector by lazy {
        lineIcon(
            name = "HearthSkipNext",
            paths = listOf(
                "M18 5v14",
                "M6 6.5 14.5 12 6 17.5z"
            )
        )
    }

    /** 播放列表 */
    val QueueList: ImageVector by lazy {
        lineIcon(
            name = "HearthQueueList",
            paths = listOf(
                "M4 6h16",
                "M4 12h16",
                "M4 18h10",
                "M18 15v6",
                "M18 21a1.5 1.5 0 1 0 -3 0a1.5 1.5 0 1 0 3 0"
            )
        )
    }

    /** 定时闹钟 */
    val Timer: ImageVector by lazy {
        lineIcon(
            name = "HearthTimer",
            paths = listOf(
                "M12 13m-8 0a8 8 0 1 0 16 0a8 8 0 1 0 -16 0",
                "M9 2.5h6",
                "M12 2.5v2.5",
                "M12 9.5v3.5l2.5 1.5"
            )
        )
    }

    /** 退 10 秒 */
    val Rewind10: ImageVector by lazy {
        lineIcon(
            name = "HearthRewind10",
            paths = listOf(
                "M5.5 7.5A8 8 0 1 1 4 12",
                "M4 4.5v3.5h3.5",
                "M12 9v6",
                "M9.8 11.2 12 9"
            )
        )
    }

    /** A-B 复读 */
    val AbLoop: ImageVector by lazy {
        lineIcon(
            name = "HearthAbLoop",
            paths = listOf(
                "M4 11V9a3 3 0 0 1 3-3h12",
                "M16 3l3 3-3 3",
                "M20 13v2a3 3 0 0 1-3 3H5",
                "M8 15l-3 3 3 3"
            )
        )
    }

    /** 精听耳朵 */
    val Ear: ImageVector by lazy {
        lineIcon(
            name = "HearthEar",
            paths = listOf(
                "M6 10a6 6 0 1 1 12 0c0 3-2 4.5-3 6s-1.5 3.5-3.5 3.5A2.5 2.5 0 0 1 9 17",
                "M10 10a2 2 0 1 1 4 0c0 1.4-1 2.2-1.6 3"
            )
        )
    }

    /** 喇叭 / 外放 */
    val Speaker: ImageVector by lazy {
        lineIcon(
            name = "HearthSpeaker",
            paths = listOf(
                "M4 9.5h4l5-4v13l-5-4H4z",
                "M16.5 9a4 4 0 0 1 0 6",
                "M19 6.5a7.5 7.5 0 0 1 0 11"
            )
        )
    }

    /** 耳机 */
    val Headphones: ImageVector by lazy {
        lineIcon(
            name = "HearthHeadphones",
            paths = listOf(
                "M4 14v-2a8 8 0 0 1 16 0v2",
                "M4 14a2 2 0 0 1 2-2h1.5v7H6a2 2 0 0 1-2-2z",
                "M16.5 12H18a2 2 0 0 1 2 2v3a2 2 0 0 1-2 2h-1.5z"
            )
        )
    }

    /** 响度波纹 */
    val Wave: ImageVector by lazy {
        lineIcon(
            name = "HearthWave",
            paths = listOf(
                "M3 12h2.5",
                "M8.5 7v10",
                "M12 4.5v15",
                "M15.5 8.5v7",
                "M18.5 12H21"
            )
        )
    }

    /** 倍速仪表 */
    val Gauge: ImageVector by lazy {
        lineIcon(
            name = "HearthGauge",
            paths = listOf(
                "M4.5 16.5a8.5 8.5 0 1 1 15 0",
                "M12 14l4-4.5",
                "M12 14m-1 0a1 1 0 1 0 2 0a1 1 0 1 0 -2 0"
            )
        )
    }

    /** 告警三角/圆叹号 */
    val AlertCircle: ImageVector by lazy {
        lineIcon(
            name = "HearthAlertCircle",
            paths = listOf(
                "M12 12m-9 0a9 9 0 1 0 18 0a9 9 0 1 0 -18 0",
                "M12 7.5v5.5",
                "M12 16.5h.01"
            )
        )
    }

    /** 信息 */
    val Info: ImageVector by lazy {
        lineIcon(
            name = "HearthInfo",
            paths = listOf(
                "M12 12m-9 0a9 9 0 1 0 18 0a9 9 0 1 0 -18 0",
                "M12 11v5",
                "M12 7.5h.01"
            )
        )
    }

    /** 加号 */
    val Plus: ImageVector by lazy {
        lineIcon(
            name = "HearthPlus",
            paths = listOf("M12 5v14", "M5 12h14")
        )
    }

    /** 减号 */
    val Minus: ImageVector by lazy {
        lineIcon(
            name = "HearthMinus",
            paths = listOf("M5 12h14")
        )
    }

    /** 关闭 X */
    val Close: ImageVector by lazy {
        lineIcon(
            name = "HearthClose",
            paths = listOf("M6 6l12 12", "M18 6l-12 12")
        )
    }

    /** 下箭头 */
    val ChevronDown: ImageVector by lazy {
        lineIcon(
            name = "HearthChevronDown",
            paths = listOf("M6 9l6 6 6-6")
        )
    }

    /** 右箭头 */
    val ChevronRight: ImageVector by lazy {
        lineIcon(
            name = "HearthChevronRight",
            paths = listOf("M9 6l6 6-6 6")
        )
    }

    /** 返回箭头 */
    val ArrowBack: ImageVector by lazy {
        lineIcon(
            name = "HearthArrowBack",
            paths = listOf("M19 12H5", "M11 6l-6 6 6 6")
        )
    }

    /** 勾选 */
    val Check: ImageVector by lazy {
        lineIcon(
            name = "HearthCheck",
            paths = listOf("M5 12.5l4.5 4.5L19 7.5")
        )
    }

    /** 局域网 / Wi-Fi */
    val Wifi: ImageVector by lazy {
        lineIcon(
            name = "HearthWifi",
            paths = listOf(
                "M3.5 9.5a12.5 12.5 0 0 1 17 0",
                "M6.5 13a8.5 8.5 0 0 1 11 0",
                "M9.8 16.4a4.2 4.2 0 0 1 4.4 0",
                "M12 19.2h.01"
            )
        )
    }

    /** 下载 / 离线 */
    val Download: ImageVector by lazy {
        lineIcon(
            name = "HearthDownload",
            paths = listOf(
                "M12 4v11",
                "M7.5 10.5L12 15l4.5-4.5",
                "M5 19.5h14"
            )
        )
    }

    /** 更多（横三点） */
    val MoreHorizontal: ImageVector by lazy {
        lineIcon(
            name = "HearthMoreHorizontal",
            paths = emptyList(),
            filledPaths = listOf(
                "M6 12m-1.5 0a1.5 1.5 0 1 0 3 0a1.5 1.5 0 1 0 -3 0",
                "M12 12m-1.5 0a1.5 1.5 0 1 0 3 0a1.5 1.5 0 1 0 -3 0",
                "M18 12m-1.5 0a1.5 1.5 0 1 0 3 0a1.5 1.5 0 1 0 -3 0"
            )
        )
    }

    /** 删除 */
    val Trash: ImageVector by lazy {
        lineIcon(
            name = "HearthTrash",
            paths = listOf(
                "M4 7h16",
                "M9 4h6",
                "M6.5 7l1 12.5a1.5 1.5 0 0 0 1.5 1.5h6a1.5 1.5 0 0 0 1.5-1.5L17.5 7",
                "M10 11v6",
                "M14 11v6"
            )
        )
    }

    /** 刷新 */
    val Refresh: ImageVector by lazy {
        lineIcon(
            name = "HearthRefresh",
            paths = listOf(
                "M19.5 12a7.5 7.5 0 1 1-2.2-5.3",
                "M19.5 4.5v4.5H15"
            )
        )
    }

    /** 音频文件 */
    val AudioFile: ImageVector by lazy {
        lineIcon(
            name = "HearthAudioFile",
            paths = listOf(
                "M9 18V6l11-2v12",
                "M9 18a3 3 0 1 1-6 0a3 3 0 1 1 6 0",
                "M20 16a3 3 0 1 1-6 0a3 3 0 1 1 6 0"
            )
        )
    }

    /** 计划库书本 */
    val Book: ImageVector by lazy {
        lineIcon(
            name = "HearthBook",
            paths = listOf(
                "M5 4.5A2.5 2.5 0 0 1 7.5 2H19v17H7.5A2.5 2.5 0 0 0 5 21.5z",
                "M5 21.5A2.5 2.5 0 0 1 7.5 19H19v3H7.5A2.5 2.5 0 0 1 5 21.5z"
            )
        )
    }

    /** 复制 */
    val Copy: ImageVector by lazy {
        lineIcon(
            name = "HearthCopy",
            paths = listOf(
                "M9 9h10a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H9a2 2 0 0 1-2-2V11a2 2 0 0 1 2-2z",
                "M5 15H4a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2v1"
            )
        )
    }

    /** 参数调节滑杆 */
    val Sliders: ImageVector by lazy {
        lineIcon(
            name = "HearthSliders",
            paths = listOf(
                "M4 7h10",
                "M18 7h2",
                "M16 7m-2 0a2 2 0 1 0 4 0a2 2 0 1 0 -4 0",
                "M4 17h4",
                "M12 17h8",
                "M10 17m-2 0a2 2 0 1 0 4 0a2 2 0 1 0 -4 0"
            )
        )
    }

    /** 上移 */
    val ArrowUp: ImageVector by lazy {
        lineIcon(
            name = "HearthArrowUp",
            paths = listOf("M12 19V5", "M6 11l6-6 6 6")
        )
    }

    /** 下移 */
    val ArrowDown: ImageVector by lazy {
        lineIcon(
            name = "HearthArrowDown",
            paths = listOf("M12 5v14", "M6 13l6 6 6-6")
        )
    }

    /** 左箭头 */
    val ChevronLeft: ImageVector by lazy {
        lineIcon(
            name = "HearthChevronLeft",
            paths = listOf("M15 6l-6 6 6 6")
        )
    }

    /** 任务列表 */
    val ListTasks: ImageVector by lazy {
        lineIcon(
            name = "HearthListTasks",
            paths = listOf(
                "M9 6h11",
                "M9 12h11",
                "M9 18h11",
                "M4 6h.01",
                "M4 12h.01",
                "M4 18h.01"
            )
        )
    }

    /** 已完成 / 已缓存勾选圆 */
    val CheckCircle: ImageVector by lazy {
        lineIcon(
            name = "HearthCheckCircle",
            paths = listOf(
                "M12 12m-9 0a9 9 0 1 0 18 0a9 9 0 1 0 -18 0",
                "M8.5 12.2l2.4 2.4 4.8-5"
            )
        )
    }

    /** 标准分享图标（1:1 复刻 Demo #i-share） */
    val Share: ImageVector by lazy {
        lineIcon(
            name = "HearthShare",
            paths = listOf(
                "M6 12m-2.5 0a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0 -5 0",
                "M18 6m-2.5 0a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0 -5 0",
                "M18 18m-2.5 0a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0 -5 0",
                "M8.3 10.9l7.4-3.7",
                "M8.3 13.1l7.4 3.7"
            )
        )
    }

    /** 恢复 / 导入备份图标（1:1 复刻 Demo #i-upload） */
    val Restore: ImageVector by lazy {
        lineIcon(
            name = "HearthRestore",
            paths = listOf(
                "M12 15.5V4",
                "M7 8.5L12 4l5 4.5",
                "M4.5 15v3.5A1.5 1.5 0 0 0 6 20h12a1.5 1.5 0 0 0 1.5-1.5V15"
            )
        )
    }

    /** 网盘云朵图标（1:1 复刻 Demo #i-cloud） */
    val Cloud: ImageVector by lazy {
        lineIcon(
            name = "HearthCloud",
            paths = listOf(
                "M7 18.5a4.5 4.5 0 0 1-.7-8.9 6 6 0 0 1 11.5 1.4 3.8 3.8 0 0 1-.3 7.5z"
            )
        )
    }

    /** 计划模式：顺序播放（对齐 Web #i-seq） */
    val ModeSeq: ImageVector by lazy {
        lineIcon(
            name = "HearthModeSeq",
            paths = listOf(
                "M4 6.5h11",
                "M4 12h11",
                "M4 17.5h6",
                "M18.5 9v10",
                "M16 16.5l2.5 2.5 2.5-2.5"
            )
        )
    }

    /** 计划模式：滑动窗口（对齐 Web #i-window） */
    val ModeWindow: ImageVector by lazy {
        lineIcon(
            name = "HearthModeWindow",
            paths = listOf(
                "M5 7h14a2 2 0 0 1 2 2v6a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V9a2 2 0 0 1 2-2z",
                "M9 7v10",
                "M15 7v10"
            )
        )
    }

    /** 计划模式：随机抽取（对齐 Web #i-shuffle） */
    val ModeShuffle: ImageVector by lazy {
        lineIcon(
            name = "HearthModeShuffle",
            paths = listOf(
                "M4 7h3c4.5 0 5.5 10 10 10h3",
                "M4 17h3c4.5 0 5.5-10 10-10h3",
                "M17.5 4.5L20 7l-2.5 2.5",
                "M17.5 14.5L20 17l-2.5 2.5"
            )
        )
    }

    /** 计划模式：艾宾浩斯记忆曲线（对齐 Web #i-curve） */
    val ModeCurve: ImageVector by lazy {
        lineIcon(
            name = "HearthModeCurve",
            paths = listOf(
                "M4 4v16h16",
                "M7 7c1 6.5 4.5 9.5 12 10"
            )
        )
    }
}
