package io.github.handsomevictor.accessmonitor.ui.apps

import io.github.handsomevictor.accessmonitor.core.list.AppFilter
import io.github.handsomevictor.accessmonitor.core.list.AppSort
import io.github.handsomevictor.accessmonitor.core.model.DataCategory
import io.github.handsomevictor.accessmonitor.core.model.Severity
import io.github.handsomevictor.accessmonitor.ui.onboarding.MissingGrants

/** 测试和截图用的例子。名字和数字都是编的。 */
internal object AppsSamples {

    private const val HOUR = 3_600_000L
    private const val DAY = 24 * HOUR

    /** 2026-06-15 12:00 UTC。 */
    const val NOW: Long = 1_781_524_800_000L

    fun row(
        name: String,
        packageName: String,
        severity: Severity? = null,
        granted: List<DataCategory> = emptyList(),
        background: Long? = null,
        shared: Boolean = false,
        latestAccess: Long? = null,
        installed: Long = NOW - 200 * DAY,
    ) = AppRowUi(packageName, name, 1, severity, granted, background, shared, latestAccess, installed)

    val rows: List<AppRowUi> = listOf(
        row("Example Maps", "com.example.maps", Severity.HIGH, listOf(DataCategory.LOCATION, DataCategory.CAMERA), 120_000_000, latestAccess = NOW - 2 * HOUR),
        row("Example Chat", "com.example.chat", Severity.MEDIUM, listOf(DataCategory.CAMERA, DataCategory.MICROPHONE, DataCategory.CONTACTS, DataCategory.STORAGE, DataCategory.NEARBY), 3_400_000, latestAccess = NOW - 26 * HOUR, installed = NOW - 3 * DAY),
        row("示例笔记", "com.example.notes", Severity.LOW, listOf(DataCategory.STORAGE)),
        row("Example Weather", "com.example.weather", Severity.INFO, listOf(DataCategory.LOCATION), 80_000),
        row("com.example.service", "com.example.service", background = 1_200_000_000, shared = true),
        row("Example Calculator", "com.example.calculator"),
    )

    fun state(
        rows: List<AppRowUi> = this.rows,
        total: Int = rows.size,
        filter: AppFilter = AppFilter(),
        sort: AppSort = AppSort.SEVERITY,
        unreadable: List<UnreadableUi> = emptyList(),
        loading: Boolean = false,
        refreshing: Boolean = false,
        refreshFailed: Boolean = false,
        missingGrants: MissingGrants? = null,
        appsLastOk: Long? = null,
    ) = AppsUiState(
        loading = loading,
        total = total,
        rows = rows,
        filter = filter,
        sort = sort,
        unreadable = unreadable,
        appsLastOk = appsLastOk,
        missingGrants = missingGrants,
        refreshing = refreshing,
        refreshFailed = refreshFailed,
        now = NOW,
    )
}
