package io.github.mangi.eta.data.repository.backup

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** 到期或首次备份时的最小提前量，避免闹钟设在“过去”被系统立即丢弃。 */
private const val AUTO_BACKUP_MIN_LEAD_MS = 60_000L

private const val HOUR_MS = 3_600_000L

/**
 * 计算下一次 WebDAV 自动备份的可触发时间点（纯函数，便于 JVM 单元测试）。
 *
 * @return `null` 表示无需调度（未配置服务器或自动备份已关闭）；否则为应注册闹钟的绝对毫秒时间。
 */
internal fun computeNextAutoBackupEpochMs(config: WebDavBackupConfig, nowEpochMs: Long): Long? {
    val intervalHours = config.autoBackupIntervalHours
    if (!config.isConfigured || intervalHours <= 0) return null
    if (config.lastBackupEpochMs <= 0L) return nowEpochMs + AUTO_BACKUP_MIN_LEAD_MS
    val dueAt = config.lastBackupEpochMs + intervalHours.toLong() * HOUR_MS
    return if (dueAt <= nowEpochMs) nowEpochMs + AUTO_BACKUP_MIN_LEAD_MS else dueAt
}

/**
 * WebDAV 后台定时自动备份的单闹钟调度器。
 *
 * 与 `ScheduledTaskAlarmScheduler` 一致只注册一个最近的触发点，进程被杀或重启后由
 * 系统广播与配置写入重新同步，避免多闹钟抢占 Doze 配额。
 */
internal object WebDavAutoBackupAlarmScheduler {
    const val ACTION_AUTO_BACKUP_FIRE = "io.github.mangi.eta.action.WEBDAV_AUTO_BACKUP_FIRE"
    const val REQUEST_CODE = 20499

    suspend fun syncNextAlarm(context: Context, nowMs: Long = System.currentTimeMillis()) {
        val appContext = context.applicationContext
        val alarmManager = appContext.getSystemService(AlarmManager::class.java) ?: return
        val pendingIntent = buildAlarmPendingIntent(appContext)
        val config = runCatching { WebDavBackupRepository.loadConfig(appContext) }.getOrNull()
        val triggerAt = config?.let { computeNextAutoBackupEpochMs(it, nowMs) }
        if (triggerAt == null) {
            runCatching { alarmManager.cancel(pendingIntent) }
            return
        }
        val canExact = runCatching { alarmManager.canScheduleExactAlarms() }.getOrDefault(false)
        try {
            if (canExact) {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pendingIntent)
            } else {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pendingIntent)
            }
            AndroidAgentLogger.debug {
                "WebDAV auto backup alarm synced: exact=$canExact delta_ms=${triggerAt - nowMs}"
            }
        } catch (security: SecurityException) {
            // 精确闹钟权限可能被并发撤销，降级为非精确唤醒。
            AndroidAgentLogger.warn("WebDAV exact alarm denied, falling back to inexact: type=${security.safeLogType()}")
            runCatching {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pendingIntent)
            }
        } catch (failure: RuntimeException) {
            AndroidAgentLogger.warn("WebDAV auto backup alarm sync failed: type=${failure.safeLogType()}")
        }
    }

    private fun buildAlarmPendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, WebDavAutoBackupReceiver::class.java).apply {
            action = ACTION_AUTO_BACKUP_FIRE
        }
        return PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}

/**
 * 内部闹钟与系统时间广播接收器（`exported="false"`）。
 *
 * 闹钟触发时在 `goAsync()` 保护内静默上传备份（始终脱敏，不含 API Key），无论成功与否都重排下一个闹钟。
 */
internal class WebDavAutoBackupReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val appContext = context.applicationContext
        val pending = goAsync()
        receiverScope.launch {
            try {
                when (action) {
                    WebDavAutoBackupAlarmScheduler.ACTION_AUTO_BACKUP_FIRE -> {
                        runAutoBackup(appContext)
                    }
                    Intent.ACTION_BOOT_COMPLETED,
                    Intent.ACTION_TIME_CHANGED,
                    Intent.ACTION_TIMEZONE_CHANGED -> {
                        WebDavAutoBackupAlarmScheduler.syncNextAlarm(appContext)
                    }
                }
            } catch (failure: Throwable) {
                AndroidAgentLogger.warn("WebDAV auto backup receiver failed: type=${failure.safeLogType()}")
            } finally {
                pending.finish()
            }
        }
    }

    private suspend fun runAutoBackup(appContext: Context) {
        val config = WebDavBackupRepository.loadConfig(appContext)
        if (config.isConfigured && shouldRunAutoBackup(config)) {
            runCatching {
                WebDavBackupRepository.uploadBackup(
                    context = appContext,
                    config = config,
                    includeApiKeys = false,
                    onExport = { output, includeApiKeys ->
                        EtaBackupRepository.export(appContext, output, includeApiKeys = includeApiKeys)
                    },
                )
            }.onFailure { failure ->
                AndroidAgentLogger.warn("WebDAV auto backup upload failed: type=${failure.safeLogType()}")
            }
        }
        WebDavAutoBackupAlarmScheduler.syncNextAlarm(appContext)
    }

    private companion object {
        private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
