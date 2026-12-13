package io.github.mangi.eta.ui.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.voice.EtaVoiceAssistActivity
import io.github.mangi.eta.ui.MainActivity

/**
 * iOS 液态玻璃风格桌面捷径小组件：
 * 提供「新对话」「语音」「对比」「终端」「用量」一键直达入口。
 */
class EtaGlassWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        appWidgetIds.forEach { widgetId ->
            appWidgetManager.updateAppWidget(widgetId, buildRemoteViews(context))
        }
    }

    companion object {
        private const val REQ_ASK = 32001
        private const val REQ_VOICE = 32002
        private const val REQ_ARENA = 32003
        private const val REQ_TERMINAL = 32004
        private const val REQ_USAGE = 32005

        internal fun buildRemoteViews(context: Context): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.eta_glass_widget)
            views.setOnClickPendingIntent(
                R.id.widget_ask_bar,
                mainActivityIntent(context, MainActivity.ACTION_QUICK_ASK, REQ_ASK),
            )
            views.setOnClickPendingIntent(
                R.id.widget_btn_voice,
                PendingIntent.getActivity(
                    context,
                    REQ_VOICE,
                    Intent(context, EtaVoiceAssistActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    },
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            views.setOnClickPendingIntent(
                R.id.widget_btn_arena,
                mainActivityIntent(context, MainActivity.ACTION_OPEN_MODEL_ARENA, REQ_ARENA),
            )
            views.setOnClickPendingIntent(
                R.id.widget_btn_terminal,
                mainActivityIntent(context, MainActivity.ACTION_OPEN_TERMINAL, REQ_TERMINAL),
            )
            views.setOnClickPendingIntent(
                R.id.widget_btn_usage,
                mainActivityIntent(context, MainActivity.ACTION_OPEN_USAGE_DASHBOARD, REQ_USAGE),
            )
            return views
        }

        private fun mainActivityIntent(context: Context, action: String, requestCode: Int): PendingIntent {
            val intent = Intent(context, MainActivity::class.java).apply {
                this.action = action
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            return PendingIntent.getActivity(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
    }
}
