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
 * 权限和特殊权限的名称用详情页的那一套（[DetailText]），两个页面说的是同一个词。
 * 这里是列表: 一行只说发生了什么，不摆原始的权限名、包名和签名摘要，那些在详情页的"技术信息"里。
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

    /**
     * 一条变化写成一句话。几件事（一次改了名称又没了桌面图标）一行一件。
     *
     * @param installerLabel 新的安装来源那个应用的名称。不知道时传 null，句子里写包名。
     */
    fun change(change: FeedChange, installerLabel: String? = null): String = when (change) {
        is FeedChange.Installed -> text(R.string.feed_installed, version(change.version))
        FeedChange.Removed -> text(R.string.feed_removed)
        is FeedChange.Updated -> updated(change.from, change.to)
        is FeedChange.Info -> change.details.joinToString("\n") { info(it, installerLabel) }
        is FeedChange.Signature -> text(change.shift.text)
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

    private fun info(detail: InfoDetail, installerLabel: String?): String = when (detail) {
        is InfoDetail.Renamed -> text(R.string.feed_renamed, detail.from, detail.to)
        is InfoDetail.Launcher -> text(if (detail.present) R.string.feed_launcher_added else R.string.feed_launcher_gone)
        is InfoDetail.Installer ->
            detail.packageName?.let { text(R.string.feed_installer_changed, installerLabel ?: it) } ?: text(R.string.feed_installer_cleared)
        InfoDetail.Other -> text(R.string.feed_info_other)
    }

    /**
     * 一批权限的名称。只写有通俗名称的，最多 [LISTED_PERMISSIONS] 个；
     * 没有名称的和写不下的合成一项"其他权限（N 项）"，放在最后。全部权限的原始名字在详情页里。
     */
    private fun permissions(permissions: List<String>): String {
        val listed = LinkedHashSet<String>()
        var shown = 0
        for (permission in permissions) {
            val label = names.permissionLabel(permission) ?: continue
            if (label !in listed && listed.size == LISTED_PERMISSIONS) continue
            // 两个权限叫同一个名称时（比如两种"闹钟和提醒"）只写一次，但两个都算写出来了。
            listed += label
            shown++
        }
        val others = permissions.size - shown
        return (if (others > 0) listed + text(R.string.feed_perm_others, others) else listed).joinToString(SEPARATOR)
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

private val SignatureShift.text: Int
    @StringRes get() = when (this) {
        SignatureShift.REPLACED -> R.string.feed_signature_replaced
        SignatureShift.PARTIAL -> R.string.feed_signature_partial
        SignatureShift.FIRST_READ -> R.string.feed_signature_first
        SignatureShift.UNREAD -> R.string.feed_signature_unread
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
