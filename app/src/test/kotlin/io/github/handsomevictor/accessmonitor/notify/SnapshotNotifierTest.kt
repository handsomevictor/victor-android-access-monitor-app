package io.github.handsomevictor.accessmonitor.notify

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.MainActivity
import io.github.handsomevictor.accessmonitor.core.feed.FeedChange
import io.github.handsomevictor.accessmonitor.core.feed.PermissionShift
import io.github.handsomevictor.accessmonitor.core.model.DataCategory
import io.github.handsomevictor.accessmonitor.core.model.RuleId
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import io.github.handsomevictor.accessmonitor.core.notify.Notice
import io.github.handsomevictor.accessmonitor.core.notify.NoticeItem
import io.github.handsomevictor.accessmonitor.core.notify.NoticeKind
import io.github.handsomevictor.accessmonitor.data.notify.PlannedNotice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 交给系统的那一条通知: 发没发、发了几条、上面写的是什么。系统是假的（Robolectric）。 */
@RunWith(AndroidJUnit4::class)
class SnapshotNotifierTest {

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val manager: NotificationManager = app.getSystemService(NotificationManager::class.java)
    private val shadow = shadowOf(manager)
    private val notifier = SnapshotNotifier(app)

    private val chat = "com.example.chat"
    private val maps = "com.example.maps"
    private val notes = "com.example.notes"
    private val labels = mapOf(chat to "Chat", maps to "Maps")
    private val time = 1_700_000_000_000L

    private val denied = NoticeItem.Alert(chat, NoticeKind.DENIED_ACCESS, RuleId.R19)
    private val admin = NoticeItem.Change(maps, NoticeKind.SPECIAL_ACCESS, FeedChange.Special(SpecialAccessType.DEVICE_ADMIN, enabled = true))
    private val granted = NoticeItem.Change(
        notes,
        NoticeKind.PERMISSION_GRANTED,
        FeedChange.Permissions(PermissionShift.GRANTED, listOf("android.permission.CAMERA", "android.permission.RECORD_AUDIO")),
    )
    private val background = NoticeItem.Change(chat, NoticeKind.BACKGROUND_ACCESS, FeedChange.BackgroundAccess(DataCategory.LOCATION, "FINE_LOCATION", time))

    private fun planned(vararg items: NoticeItem) = PlannedNotice(Notice(items.toList(), emptySet()), labels, time)

    private fun posted(): Notification = shadow.getNotification(SnapshotNotifier.NOTIFICATION_ID)

    private fun Notification.title(): String = extras.getCharSequence(Notification.EXTRA_TITLE).toString()
    private fun Notification.text(): String = extras.getCharSequence(Notification.EXTRA_TEXT).toString()
    private fun Notification.lines(): List<String> = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES).orEmpty().map { it.toString() }

    // ---------------------------------------------------------------- 通知类别

    @Test
    fun `通知类别 - 只有一个，名字是人话，重要程度是默认，锁屏上不显示内容；重复建不会多出来`() {
        notifier.ensureChannel()
        notifier.ensureChannel()
        val channel = manager.notificationChannels.single()
        assertEquals(SnapshotNotifier.CHANNEL_ID, channel.id)
        assertEquals("Changes worth knowing about", channel.name.toString())
        assertEquals("At most one summary after each automatic check, and only for the kinds of change chosen in Settings.", channel.description)
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, channel.importance)
        assertEquals(Notification.VISIBILITY_PRIVATE, channel.lockscreenVisibility)
    }

    @Test
    @Config(qualifiers = "zh-rCN")
    fun `通知类别 - 中文的名字`() {
        notifier.ensureChannel()
        assertEquals("值得知道的变化", manager.notificationChannels.single().name.toString())
    }

    // ---------------------------------------------------------------- 发

    @Test
    fun `一件事 - 发一条，标题是应用的名字，正文是发生了什么`() {
        assertTrue(notifier.ready())
        assertTrue(notifier.post(planned(admin)))
        assertEquals(1, shadow.allNotifications.size)
        val notification = posted()
        assertEquals("Maps", notification.title())
        assertEquals("Turned on: Device admin", notification.text())
        assertEquals(SnapshotNotifier.CHANNEL_ID, notification.channelId)
        assertEquals(time, notification.`when`)
        assertTrue("点了以后自己消失", notification.flags and Notification.FLAG_AUTO_CANCEL != 0)
    }

    @Test
    fun `一条提示 - 正文是那条规则的标题`() {
        assertTrue(notifier.post(planned(denied)))
        assertEquals("Chat", posted().title())
        assertEquals("Permission is off, yet access was recorded", posted().text())
    }

    @Test
    fun `几件事 - 还是一条，标题说有几件，列出最要紧的两件，其余只说还有几条`() {
        assertTrue(notifier.post(planned(denied, admin, granted, background)))
        assertEquals(1, shadow.allNotifications.size)
        val notification = posted()
        assertEquals("4 changes worth a look", notification.title())
        assertEquals("Chat  Permission is off, yet access was recorded", notification.text())
        assertEquals(
            listOf("Chat  Permission is off, yet access was recorded", "Maps  Turned on: Device admin", "and 2 more"),
            notification.lines(),
        )
    }

    @Test
    fun `正好两件事 - 两件都列出来，没有还有几条`() {
        assertTrue(notifier.post(planned(admin, granted)))
        assertEquals("2 changes worth a look", posted().title())
        // 查不到名字的应用写包名。
        assertEquals(listOf("Maps  Turned on: Device admin", "$notes  Newly granted: Camera · Microphone"), posted().lines())
    }

    @Test
    fun `三件事 - 还有 1 条`() {
        assertTrue(notifier.post(planned(denied, admin, background)))
        assertEquals("and 1 more", posted().lines().last())
    }

    @Test
    @Config(qualifiers = "zh-rCN")
    fun `中文 - 标题、每一行、还有几条都是中文`() {
        assertTrue(notifier.post(planned(denied, admin, background)))
        val notification = posted()
        assertEquals("有 3 项变化值得看一下", notification.title())
        assertEquals(listOf("Chat  权限关着，却有访问记录", "Maps  新开启：设备管理员", "还有 1 条"), notification.lines())
    }

    @Test
    fun `下一次快照又有事 - 盖掉上一条，通知栏里还是只有一条`() {
        assertTrue(notifier.post(planned(admin)))
        assertTrue(notifier.post(planned(denied)))
        assertEquals(1, shadow.allNotifications.size)
        assertEquals("Chat", posted().title())
    }

    // ---------------------------------------------------------------- 锁屏和点击

    @Test
    fun `锁屏上 - 只说有几项变化，不出现应用的名字和发生了什么`() {
        assertTrue(notifier.post(planned(denied, admin)))
        val notification = posted()
        assertEquals(Notification.VISIBILITY_PRIVATE, notification.visibility)
        val public = notification.publicVersion
        assertNotNull(public)
        assertEquals("2 changes worth a look", public.title())
        assertEquals("Open Watchful to see what changed.", public.text())
        assertEquals(emptyList<String>(), public.lines())
        assertEquals(Notification.VISIBILITY_PRIVATE, public.visibility)
    }

    @Test
    fun `一件事的时候锁屏上也只说条数`() {
        assertTrue(notifier.post(planned(admin)))
        assertEquals("1 change worth a look", posted().publicVersion.title())
    }

    @Test
    fun `点通知 - 打开本应用的动态页；通知带的打开方式之后改不了`() {
        assertTrue(notifier.post(planned(admin)))
        val pending = posted().contentIntent
        assertTrue(pending.isImmutable)
        assertTrue(pending.isActivity)
        val intent = shadowOf(pending).savedIntent
        assertEquals(MainActivity::class.java.name, intent.component?.className)
        assertEquals(app.packageName, intent.component?.packageName)
        assertEquals(true, intent.getBooleanExtra(MainActivity.EXTRA_OPEN_FEED, false))
    }

    // ---------------------------------------------------------------- 不发

    @Test
    fun `系统里没允许通知 - 不发，不报错`() {
        shadow.setNotificationsEnabled(false)
        assertEquals(false, notifier.ready())
        assertEquals(false, notifier.post(planned(denied)))
        assertEquals(0, shadow.allNotifications.size)
    }

    @Test
    fun `用户在系统里把这个类别关了 - 不发`() {
        manager.createNotificationChannel(NotificationChannel(SnapshotNotifier.CHANNEL_ID, "x", NotificationManager.IMPORTANCE_NONE))
        assertEquals(false, notifier.ready())
        assertEquals(false, notifier.post(planned(denied)))
        assertEquals(0, shadow.allNotifications.size)
        // 重新保证类别存在也不会把用户关掉的打开。
        notifier.ensureChannel()
        assertEquals(NotificationManager.IMPORTANCE_NONE, manager.getNotificationChannel(SnapshotNotifier.CHANNEL_ID).importance)
    }

    @Test
    fun `没有要说的事 - 不发`() {
        assertEquals(false, notifier.post(planned()))
        assertNull(shadow.getNotification(SnapshotNotifier.NOTIFICATION_ID))
    }
}
