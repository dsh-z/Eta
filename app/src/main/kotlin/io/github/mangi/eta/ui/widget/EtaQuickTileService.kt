package io.github.mangi.eta.ui.widget

import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import io.github.mangi.eta.R
import io.github.mangi.eta.ui.MainActivity

/**
 * 系统控制中心（下拉快捷设置）磁贴：
 * 无需 Root 或 LSPosed，点击一键呼起 Eta iOS 并开启新对话。
 */
class EtaQuickTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            state = Tile.STATE_INACTIVE
            label = getString(R.string.quick_tile_label)
            subtitle = getString(R.string.quick_tile_subtitle)
            icon = Icon.createWithResource(this@EtaQuickTileService, R.drawable.ic_eta_quick_tile)
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        val intent = Intent(this, MainActivity::class.java).apply {
            action = MainActivity.ACTION_QUICK_ASK
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            REQUEST_CODE_TILE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        startActivityAndCollapse(pendingIntent)
    }

    private companion object {
        const val REQUEST_CODE_TILE = 31001
    }
}
