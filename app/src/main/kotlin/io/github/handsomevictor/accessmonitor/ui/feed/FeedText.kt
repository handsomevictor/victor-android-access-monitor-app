package io.github.handsomevictor.accessmonitor.ui.feed

import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.compose.runtime.Stable
import io.github.handsomevictor.accessmonitor.R
import io.github.handsomevictor.accessmonitor.core.feed.FeedChange
import io.github.handsomevictor.accessmonitor.core.feed.FeedKind
import io.github.handsomevictor.accessmonitor.core.feed.FeedVersion
import io.github.handsomevictor.accessmonitor.core.feed.InfoDetail
import io.github.handsomevictor.accessmonitor.core.feed.PermissionShift
import io.github.handsomevictor.accessmonitor.core.feed.SignatureShift
import io.github.handsomevictor.accessmonitor.ui.apps.label
import io.github.handsomevictor.accessmonitor.ui.detail.DetailText
import java.text.DateFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Date
import java.util.Locale

/**
 * 动态页上的文字: 把一条变化写成一句话，把时间写成人看的样子。都是普通函数（不是 Composable），所以能直接测。
 *
 * 权限、特殊权限的名称和签名的写法用详情页的那一套（[DetailText]），两个页面说的是同一个词。
 *
 * @param resources 当前语言的资源。
 */
// 同一种语言下，同样的输入永远给出同样的文字；里面没有会变的状态。
@Stable
class FeedText(private val resources: Resources) {

    private val names = DetailText(resources)
    private val locale: Locale = resources.configuration.locales[0]
    private val clock: DateFormat = DateFormat.getTimeInstance(DateFormat.SHORT, locale)
    private val date: DateTimeFormatter = DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale)

    private fun text(@StringRes id: Int, vararg args: Any): String = resources.getString(id, *args)

    /** 一组的标题: 今天、昨天，再早的写日期（带星期，按当前语言）。[day] 和 [today] 都是从 1970-01-01 起的第几天。 */
    fun day(day: Long, today: Long): String = when (day) {
        today -> text(R.string.feed_today)
        today - 1 -> text(R.string.feed_yesterday)
        else -> date.format(LocalDate.ofEpochDay(day))
    }

    /** 几点几分，按当前语言和时区。哪一天已经写在组的标题里了。 */
    fun clock(millis: Long): String = clock.format(Date(millis))

    /** 一条变化写成一句话。几件事（一次改了名称又没了桌面图标）一行一件。 */
    fun change(change: FeedChange): String = when (change) {
        is FeedChange.Installed -> text(R.string.feed_installed, version(change.version))
        FeedChange.Removed -> text(R.string.feed_removed)
        is FeedChange.Updated -> updated(change.from, change.to)
        is FeedChange.Info -> change.details.joinToString("\n", transform = ::info)
        is FeedChange.Signature -> signature(change)
        is FeedChange.Permissions -> text(change.shift.text, permissions(change.permissions))
        is FeedChange.Special -> text(if (change.enabled) R.string.feed_special_on else R.string.feed_special_off, names.special(change.type))
        is FeedChange.BackgroundAccess -> text(R.string.feed_background_first, text(change.category.label))
    }

    private fun version(version: FeedVersion): String = version.name ?: version.code.toString()

    private fun updated(from: FeedVersion, to: FeedVersion): String {
        val before = version(from)
        val after = version(to)
        return when {
            from == to -> text(R.string.feed_updated_same, after)
            // 版本名没变、版本号变了: 两个都写上版本号，不然看不出区别。
            before == after -> text(
                R.string.feed_updated,
                text(R.string.detail_version_value, before, from.code),
                text(R.string.detail_version_value, after, to.code),
            )
            else -> text(R.string.feed_updated, before, after)
        }
    }

    private fun info(detail: InfoDetail): String = when (detail) {
        is InfoDetail.Renamed -> text(R.string.feed_renamed, detail.from, detail.to)
        is InfoDetail.Launcher -> text(if (detail.present) R.string.feed_launcher_added else R.string.feed_launcher_gone)
        is InfoDetail.Installer -> detail.packageName?.let { text(R.string.feed_installer_changed, it) } ?: text(R.string.feed_installer_cleared)
        InfoDetail.Other -> text(R.string.feed_info_other)
    }

    private fun signature(change: FeedChange.Signature): String = when (change.shift) {
        SignatureShift.REPLACED -> text(R.string.feed_signature_replaced, names.digests(change.old), names.digests(change.new))
        SignatureShift.PARTIAL -> text(R.string.feed_signature_partial, names.digests(change.old), names.digests(change.new))
        SignatureShift.FIRST_READ -> text(R.string.feed_signature_first, names.digests(change.new))
        SignatureShift.UNREAD -> text(R.string.feed_signature_unread, names.digests(change.old))
    }

    /** 一批权限的名称。太多时只写前 [LISTED_PERMISSIONS] 个，后面写还有几个。 */
    private fun permissions(permissions: List<String>): String {
        val listed = permissions.take(LISTED_PERMISSIONS).map(names::permission)
        val more = permissions.size - listed.size
        return (if (more > 0) listed + text(R.string.apps_summary_more, more) else listed).joinToString(SEPARATOR)
    }

    companion object {
        /** 一行里最多写几项权限的名称。 */
        const val LISTED_PERMISSIONS: Int = 4

        private const val SEPARATOR = " · "
    }
}

internal val FeedKind.label: Int
    @StringRes get() = when (this) {
        FeedKind.INSTALL -> R.string.feed_kind_install
        FeedKind.UPDATE -> R.string.feed_kind_update
        FeedKind.PERMISSION -> R.string.feed_kind_permission
        FeedKind.SIGNATURE -> R.string.feed_kind_signature
        FeedKind.BACKGROUND_ACCESS -> R.string.feed_kind_background
        FeedKind.INFO -> R.string.feed_kind_info
    }

private val PermissionShift.text: Int
    @StringRes get() = when (this) {
        PermissionShift.REQUESTED_GRANTED -> R.string.feed_perm_requested_granted
        PermissionShift.REQUESTED -> R.string.feed_perm_requested
        PermissionShift.GRANTED -> R.string.feed_perm_granted
        PermissionShift.REVOKED -> R.string.feed_perm_revoked
        PermissionShift.DROPPED -> R.string.feed_perm_dropped
        PermissionShift.OTHER -> R.string.feed_perm_other
    }
