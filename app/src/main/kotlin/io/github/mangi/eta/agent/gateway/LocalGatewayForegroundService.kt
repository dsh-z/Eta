package io.github.mangi.eta.agent.gateway

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import io.github.mangi.eta.R
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.core.safeLogType
import io.github.mangi.eta.ui.MainActivity

/**
 * 原生网关的轻量前台保活服务。
 *
 * 只承担「让网关进程在后台不被系统回收」这一件事：低优先级常驻通知 + 「停止网关」动作，
 * 不做任何网络 I/O，也不改变 [LocalGatewayHost] 的启停语义。
 *
 * 设计约束：
 * - 启动入口 [startQuietly] 用 try/catch 包住 `ContextCompat.startForegroundService`：
 *   系统抛 `ForegroundServiceStartNotAllowedException`（Android 12+ 后台启动受限）或
 *   `IllegalStateException` 时静默降级为进程内守护运行，绝不影响网关监听本身；
 * - 服务内部 `startForeground` 失败同样只记日志并自停，异常不允许冒泡到宿主；
 * - 文案走 [AppStrings] 带 fallback，避免未初始化资源上下文时崩溃。
 */
internal class LocalGatewayForegroundService : Service() {
    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, CHANNEL_LABEL, NotificationManager.IMPORTANCE_LOW),
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            // 用户从通知点「停止网关」：先停宿主（内部会 stopService 拆掉本服务），再兜底自停。
            LocalGatewayHost.stop()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        val port = intent?.getIntExtra(EXTRA_PORT, DEFAULT_DISPLAY_PORT) ?: DEFAULT_DISPLAY_PORT
        try {
            val notification = buildNotification(port.coerceAtLeast(0))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (failure: RuntimeException) {
            // 前台化被拒（如通知权限缺失 / 后台限制）：降级为普通服务，网关监听不受影响。
            AndroidAgentLogger.warn("Local gateway keepalive foreground failed: type=${failure.safeLogType()}")
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun buildNotification(port: Int): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, LocalGatewayForegroundService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val title = AppStrings.get(R.string.gateway_keepalive_title, "原生网关运行中")
        val text = if (port > 0) {
            AppStrings.get(R.string.gateway_keepalive_text_port, "监听端口 %d", port)
        } else {
            AppStrings.get(R.string.gateway_keepalive_text, "网关正在本机监听")
        }
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(BRAND_COLOR)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(
                Notification.Action.Builder(null, AppStrings.get(R.string.gateway_keepalive_stop, "停止网关"), stop).build(),
            )
            .build()
    }

    companion object {
        private const val CHANNEL = "local_gateway_keepalive"
        private const val NOTIFICATION_ID = 1108
        private const val ACTION_STOP = "io.github.mangi.eta.action.STOP_LOCAL_GATEWAY"
        private const val EXTRA_PORT = "io.github.mangi.eta.extra.GATEWAY_PORT"
        private const val DEFAULT_DISPLAY_PORT = 0
        private const val BRAND_COLOR = 0xFF4285F4.toInt()

        /** 渠道名不占用 strings.xml 新增键位（白名单限制），直接以中文常量注册。 */
        private const val CHANNEL_LABEL = "本地网关保活"

        /**
         * 安全拉起保活服务。
         *
         * 任何平台异常（`ForegroundServiceStartNotAllowedException`、`IllegalStateException` 等）
         * 都收敛成一条 warn 日志：调用方的网关监听照常工作，只是失去前台优先级保护。
         */
        fun startQuietly(context: Context, port: Int) {
            val intent = Intent(context, LocalGatewayForegroundService::class.java)
                .putExtra(EXTRA_PORT, port)
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (failure: RuntimeException) {
                AndroidAgentLogger.warn("Local gateway keepalive start rejected: type=${failure.safeLogType()}")
            }
        }

        /** 安全停止保活服务；未运行时重复调用无副作用。 */
        fun stopQuietly(context: Context) {
            try {
                context.stopService(Intent(context, LocalGatewayForegroundService::class.java))
            } catch (failure: RuntimeException) {
                AndroidAgentLogger.warn("Local gateway keepalive stop failed: type=${failure.safeLogType()}")
            }
        }
    }
}
