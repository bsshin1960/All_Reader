package com.roc.allviewer

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.RemoteViews

/** 홈 화면 위젯: 최근에 연 문서 4개를 바로 연다. */
class RecentWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        for (id in ids) manager.updateAppWidget(id, build(context))
    }

    companion object {
        private val ROWS = intArrayOf(R.id.wRow1, R.id.wRow2, R.id.wRow3, R.id.wRow4)
        private val NAMES = intArrayOf(R.id.wName1, R.id.wName2, R.id.wName3, R.id.wName4)
        private val BADGES = intArrayOf(R.id.wBadge1, R.id.wBadge2, R.id.wBadge3, R.id.wBadge4)

        /** 최근 목록이 바뀌면 부른다. */
        fun updateAll(c: Context) {
            try {
                val m = AppWidgetManager.getInstance(c)
                val ids = m.getAppWidgetIds(ComponentName(c, RecentWidget::class.java))
                if (ids.isEmpty()) return
                val v = build(c)
                for (id in ids) m.updateAppWidget(id, v)
            } catch (e: Exception) {
            }
        }

        private fun build(c: Context): RemoteViews {
            val v = RemoteViews(c.packageName, R.layout.widget_recent)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val home = PendingIntent.getActivity(c, 900, Intent(c, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), flags)
            v.setOnClickPendingIntent(R.id.wHead, home)
            v.setOnClickPendingIntent(R.id.wEmpty, home)
            val list = try { FileRepository(c).recents().take(4) } catch (e: Exception) { emptyList() }
            v.setViewVisibility(R.id.wEmpty, if (list.isEmpty()) View.VISIBLE else View.GONE)
            for (i in 0 until 4) {
                val d = list.getOrNull(i)
                if (d == null) {
                    v.setViewVisibility(ROWS[i], if (list.isEmpty()) View.GONE else View.INVISIBLE)
                    continue
                }
                v.setViewVisibility(ROWS[i], View.VISIBLE)
                v.setTextViewText(NAMES[i], d.name)
                v.setTextViewText(BADGES[i], d.format?.badge ?: "?")
                v.setInt(BADGES[i], "setBackgroundColor", d.format?.color ?: 0xFF8A93A3.toInt())
                val it = Intent(c, ViewerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (d.isUri) {
                    it.data = Uri.parse(d.id)
                    it.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } else {
                    it.putExtra(ViewerActivity.EXTRA_PATH, d.id)
                    it.data = Uri.parse("allreader://open/$i/${d.id.hashCode()}")   // 줄마다 다른 PendingIntent
                }
                v.setOnClickPendingIntent(ROWS[i], PendingIntent.getActivity(c, 910 + i, it, flags))
            }
            return v
        }
    }
}
