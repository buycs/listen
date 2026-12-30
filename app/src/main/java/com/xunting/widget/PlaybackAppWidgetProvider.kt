package com.xunting.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.widget.RemoteViews
import com.xunting.MainActivity
import com.xunting.R
import com.xunting.XuntingApplication
import com.xunting.media.PlaybackControlReceiver
import com.xunting.media.PlaybackHub
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 家庭熏听机 4x2 桌面小组件（事件驱动刷新，零高频轮询）：
 * - 顶部状态区：状态标签（播放中 / 已暂停 / HH:mm 恢复 / 待机中）+ 当前曲目名（待机时显示下一场定时计划摘要），点击打开主界面；
 * - 主控行：上一首 / 主绿色播放暂停 / 下一首；
 * - 快捷行：暂停 5 分钟 / 暂停 10 分钟（激活态高亮并显示恢复时刻，点击已激活项或播放可立即取消并恢复）。
 */
class PlaybackAppWidgetProvider : AppWidgetProvider() {

    companion object {
        private const val REQ_CODE_OPEN_APP = 5100
        private const val REQ_CODE_PREV = 5101
        private const val REQ_CODE_PLAY_PAUSE = 5102
        private const val REQ_CODE_NEXT = 5103
        private const val REQ_CODE_PAUSE_5 = 5104
        private const val REQ_CODE_PAUSE_10 = 5105
        private val TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

        /**
         * 事件驱动刷新入口：由 XuntingPlaybackService 在播放/曲目/临时暂停/下一场计划变化时调用。
         */
        fun requestUpdate(context: Context) {
            val appContext = context.applicationContext
            val manager = AppWidgetManager.getInstance(appContext)
            val component = ComponentName(appContext, PlaybackAppWidgetProvider::class.java)
            val ids = runCatching { manager.getAppWidgetIds(component) }.getOrNull() ?: return
            if (ids.isEmpty()) return
            updateWidgets(appContext, manager, ids)
        }

        private fun updateWidgets(
            context: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetIds: IntArray
        ) {
            val views = buildRemoteViews(context)
            appWidgetIds.forEach { widgetId ->
                runCatching { appWidgetManager.updateAppWidget(widgetId, views) }
            }
        }

        private fun buildRemoteViews(context: Context): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_playback)
            val pb = PlaybackHub.state.value
            val activeTrack = pb.activeTrack
            val tempResumeAt = pb.tempPauseResumeAtMs?.takeIf { it > 0L }
            val tempResumeText = tempResumeAt?.let {
                Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).format(TIME_FORMATTER)
            }
            val nextSummary = buildNextScheduleSummary(context)

            // 1. 顶部状态标签（临时暂停态用浅绿底+绿框+深绿字，确保中间播放键为唯一实心深绿中心）
            val badgeText = when {
                tempResumeText != null -> "$tempResumeText 恢复"
                pb.playing -> "播放中"
                activeTrack != null -> "已暂停"
                else -> "待机中"
            }
            views.setTextViewText(R.id.widget_status_badge, badgeText)
            if (tempResumeText != null) {
                views.setInt(R.id.widget_status_badge, "setBackgroundResource", R.drawable.widget_pill_active_bg)
                views.setTextColor(R.id.widget_status_badge, Color.parseColor("#1B5E20"))
            } else {
                views.setInt(R.id.widget_status_badge, "setBackgroundResource", R.drawable.widget_status_badge_bg)
                views.setTextColor(R.id.widget_status_badge, Color.parseColor("#2E7D32"))
            }

            // 2. 顶部主标题（有曲目显示曲名，待机时显示下一场定时计划摘要）
            val titleText = activeTrack?.title?.takeIf { it.isNotBlank() } ?: nextSummary
            views.setTextViewText(R.id.widget_title, titleText)

            // 3. 播放/暂停图标
            views.setImageViewResource(
                R.id.widget_btn_play_pause,
                if (pb.playing) R.drawable.ic_notif_pause else R.drawable.ic_notif_play
            )

            // 4. 暂停 5 分钟 / 10 分钟胶囊：激活态弱化为浅绿底 + 深绿字 + 细绿框，精简文案「取消暂停」避免与顶栏恢复时间重复
            val is5Active = tempResumeText != null && pb.tempPauseMinutes == 5
            val is10Active = tempResumeText != null && pb.tempPauseMinutes == 10

            views.setTextViewText(
                R.id.widget_btn_pause_5,
                if (is5Active) "取消暂停" else "暂停 5 分钟"
            )
            views.setInt(
                R.id.widget_btn_pause_5,
                "setBackgroundResource",
                if (is5Active) R.drawable.widget_pill_active_bg else R.drawable.widget_pill_normal_bg
            )
            views.setTextColor(
                R.id.widget_btn_pause_5,
                Color.parseColor(if (is5Active) "#1B5E20" else "#2E5B32")
            )

            views.setTextViewText(
                R.id.widget_btn_pause_10,
                if (is10Active) "取消暂停" else "暂停 10 分钟"
            )
            views.setInt(
                R.id.widget_btn_pause_10,
                "setBackgroundResource",
                if (is10Active) R.drawable.widget_pill_active_bg else R.drawable.widget_pill_normal_bg
            )
            views.setTextColor(
                R.id.widget_btn_pause_10,
                Color.parseColor(if (is10Active) "#1B5E20" else "#2E5B32")
            )

            // 5. 绑定点击事件（全部使用 FLAG_IMMUTABLE | FLAG_UPDATE_CURRENT）
            val openAppIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val openAppPi = PendingIntent.getActivity(
                context,
                REQ_CODE_OPEN_APP,
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_header, openAppPi)

            views.setOnClickPendingIntent(
                R.id.widget_btn_prev,
                buildControlPi(context, PlaybackControlReceiver.ACTION_PREV, REQ_CODE_PREV)
            )
            views.setOnClickPendingIntent(
                R.id.widget_btn_play_pause,
                buildControlPi(context, PlaybackControlReceiver.ACTION_PLAY_PAUSE, REQ_CODE_PLAY_PAUSE)
            )
            views.setOnClickPendingIntent(
                R.id.widget_btn_next,
                buildControlPi(context, PlaybackControlReceiver.ACTION_NEXT, REQ_CODE_NEXT)
            )
            views.setOnClickPendingIntent(
                R.id.widget_btn_pause_5,
                buildControlPi(context, PlaybackControlReceiver.ACTION_TEMP_PAUSE_5, REQ_CODE_PAUSE_5, allowToggleOff = true)
            )
            views.setOnClickPendingIntent(
                R.id.widget_btn_pause_10,
                buildControlPi(context, PlaybackControlReceiver.ACTION_TEMP_PAUSE_10, REQ_CODE_PAUSE_10, allowToggleOff = true)
            )

            return views
        }

        private fun buildControlPi(
            context: Context,
            action: String,
            requestCode: Int,
            allowToggleOff: Boolean = false
        ): PendingIntent {
            val intent = Intent(context, PlaybackControlReceiver::class.java).apply {
                this.action = action
                if (allowToggleOff) {
                    putExtra(PlaybackControlReceiver.EXTRA_ALLOW_TOGGLE_OFF, true)
                }
            }
            return PendingIntent.getBroadcast(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        private fun buildNextScheduleSummary(context: Context): String {
            val app = context.applicationContext as? XuntingApplication ?: return "暂无待播计划"
            val next = runCatching { app.slotScheduler.nextTrigger.value }.getOrNull() ?: return "暂无待播计划"
            val timeStr = next.triggerAt.format(TIME_FORMATTER)
            val customModeName = app.scheduleSnapshotRepository.snapshotFlow.value.customModeName
            val modeLabel = com.xunting.domain.schedule.ScheduleModeResolver.displayName(
                next.slot.mode,
                customModeName
            )
            val label = next.slot.label.trim()
            return if (label.isNotEmpty()) {
                "下一场 $timeStr $label·$modeLabel"
            } else {
                "下一场 $timeStr $modeLabel"
            }
        }
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        updateWidgets(context, appWidgetManager, appWidgetIds)
    }
}
