package io.github.handsomevictor.accessmonitor.notify

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.StyleSpan
import io.github.handsomevictor.accessmonitor.MainActivity
import io.github.handsomevictor.accessmonitor.R
import io.github.handsomevictor.accessmonitor.core.notify.NoticeItem
import io.github.handsomevictor.accessmonitor.data.notify.NoticePoster
import io.github.handsomevictor.accessmonitor.data.notify.PlannedNotice
import io.github.handsomevictor.accessmonitor.ui.detail.DetailText
import io.github.handsomevictor.accessmonitor.ui.feed.FeedText

/**
 * 把定时快照的那一条汇总通知交给系统。
 *
 * - 只有一个通知类别，一个固定的通知编号: 新的一条盖掉上一条还没划掉的，通知栏里最多一条。
 * - 发不出去（系统里没允许通知、类别被用户关了）就什么都不做。这里从不请求权限: 请求只能在界面上、用户点了以后做。
 * - 锁屏上只显示"有几项变化"，不显示是哪个应用、什么事；解锁以后才看得到。
 * - 点通知打开动态页。
 *
 * 这里没有任何后台工作: 什么时候发由调用方决定（定时快照跑完时）。
 */
class SnapshotNotifier(context: Context) : NoticePoster {

    private val appContext: Context = context.applicationContext

    private val manager: NotificationManager? get() = appContext.getSystemService(NotificationManager::class.java)

    /**
     * 保证通知类别存在。重复调用没有副作用: 类别已经在时，系统只更新它的名字和说明
     * （界面语言换了以后名字跟着变），用户自己改过的重要程度、声音不会被改回去。
     */
    fun ensureChannel() {
        val channel = NotificationChannel(CHANNEL_ID, appContext.getString(R.string.notify_channel_name), NotificationManager.IMPORTANCE_DEFAULT)
        channel.description = appContext.getString(R.string.notify_channel_description)
        channel.lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        manager?.createNotificationChannel(channel)
    }

    /**
     * 系统设置里这一类通知是不是开着。用户可以只关掉这一类，而不收回整个通知权限；设置页要分得清这两种情况。
     * 问不到（没有通知服务）时是 null: 不知道，不说成"关着"。类别还没建出来的算开着: 建的时候默认就是开的。
     */
    fun channelOn(): Boolean? {
        val manager = manager ?: return null
        val channel = manager.getNotificationChannel(CHANNEL_ID) ?: return true
        return channel.importance != NotificationManager.IMPORTANCE_NONE
    }

    override fun ready(): Boolean {
        val manager = manager ?: return false
        if (!manager.areNotificationsEnabled()) return false
        ensureChannel()
        val channel = manager.getNotificationChannel(CHANNEL_ID) ?: return false
        return channel.importance != NotificationManager.IMPORTANCE_NONE
    }

    override fun post(planned: PlannedNotice): Boolean {
        if (planned.notice.items.isEmpty() || !ready()) return false
        return try {
            manager?.notify(NOTIFICATION_ID, build(planned))
            manager != null
        } catch (_: SecurityException) {
            // 检查完到发出去之间权限被收回了: 和没有权限一样，不发。
            false
        }
    }

    internal fun build(planned: PlannedNotice): Notification {
        val resources = appContext.resources
        val feed = FeedText(resources)
        val rules = DetailText(resources)
        val items = planned.notice.items
        val count = items.size
        val countTitle = resources.getQuantityString(R.plurals.notify_title, count, count)

        fun label(item: NoticeItem): String = planned.labels[item.packageName] ?: item.packageName
        fun sentence(item: NoticeItem): String = when (item) {
            is NoticeItem.Alert -> rules.rule(item.rule)
            is NoticeItem.Change -> feed.change(item.change)
        }
        // 应用的名字加粗，后面是发生了什么。
        fun line(item: NoticeItem): CharSequence = SpannableStringBuilder(label(item)).apply {
            setSpan(StyleSpan(Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            append("  ").append(sentence(item))
        }

        val builder = base()
            .setWhen(planned.time)
            .setShowWhen(true)
            .setAutoCancel(true)
            .setContentIntent(openFeed())
            // 锁屏上显示的版本: 只有条数。
            .setPublicVersion(base().setContentTitle(countTitle).setContentText(appContext.getString(R.string.notify_public_text)).build())
        if (count == 1) {
            val text = sentence(items[0])
            builder.setContentTitle(label(items[0])).setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
        } else {
            val style = Notification.InboxStyle()
            for (item in items.take(LISTED)) style.addLine(line(item))
            val more = count - LISTED
            if (more > 0) style.addLine(resources.getQuantityString(R.plurals.notify_more, more, more))
            builder.setContentTitle(countTitle).setContentText(line(items[0])).setStyle(style)
        }
        return builder.build()
    }

    private fun base(): Notification.Builder = Notification.Builder(appContext, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_notification)
        .setCategory(Notification.CATEGORY_STATUS)
        .setVisibility(Notification.VISIBILITY_PRIVATE)

    /** 点通知: 打开本 App 的动态页。只指向本 App 自己的页面，内容之后不能被别人改。 */
    private fun openFeed(): PendingIntent {
        val intent = Intent(appContext, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_OPEN_FEED, true)
            // 已经开着时不在原来的页面上面再叠一层，而是重新从动态页开始。
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(appContext, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    companion object {
        /** 通知类别的编号。改了它，用户在系统里对这个类别做过的设置就丢了。 */
        const val CHANNEL_ID: String = "changes"

        const val NOTIFICATION_ID: Int = 1

        /** 汇总里写出来的最多几件事（最要紧的在前），其余的只说还有几条。 */
        const val LISTED: Int = 2
    }
}
