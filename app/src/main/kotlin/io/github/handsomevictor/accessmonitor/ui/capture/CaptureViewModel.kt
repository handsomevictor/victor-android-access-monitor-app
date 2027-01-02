package io.github.handsomevictor.accessmonitor.ui.capture

import android.content.Intent
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.handsomevictor.accessmonitor.capture.CaptureDefaults
import io.github.handsomevictor.accessmonitor.capture.CaptureRequest
import io.github.handsomevictor.accessmonitor.capture.CaptureState
import io.github.handsomevictor.accessmonitor.capture.StartRefusal
import io.github.handsomevictor.accessmonitor.capture.StartResult
import io.github.handsomevictor.accessmonitor.capture.StopReason
import io.github.handsomevictor.accessmonitor.core.capture.AppGroup
import io.github.handsomevictor.accessmonitor.core.capture.CaptureViews
import io.github.handsomevictor.accessmonitor.core.capture.SessionLine
import io.github.handsomevictor.accessmonitor.core.capture.SessionResult
import io.github.handsomevictor.accessmonitor.core.capture.SessionSort
import io.github.handsomevictor.accessmonitor.core.model.AppRecord
import io.github.handsomevictor.accessmonitor.core.net.CaptureScope
import io.github.handsomevictor.accessmonitor.core.net.CaptureSession
import io.github.handsomevictor.accessmonitor.core.time.RetentionPeriod
import io.github.handsomevictor.accessmonitor.data.gateway.Grants
import io.github.handsomevictor.accessmonitor.data.repo.CaptureRepository
import io.github.handsomevictor.accessmonitor.data.repo.InstalledApp
import io.github.handsomevictor.accessmonitor.data.repo.MonitorRepository
import java.text.Collator
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 抓包页最上面那一块现在是什么样子。 */
@Immutable
sealed interface CapturePhase {

    /** 没有在抓: 选时长和范围，点开始。 */
    data object Ready : CapturePhase

    /** 系统还没有允许本应用建 VPN: 先说明接下来系统会问什么，等点了"继续"再请系统去问。 */
    data object Consent : CapturePhase

    /** 已经交给服务去开始，VPN 还没建好。 */
    data object Starting : CapturePhase

    /**
     * 正在抓。
     *
     * @param endsAt 到时间自动停止的时刻。不限时是 null。
     * @param selected 只抓选中的这些应用（包名）。null 是别的范围。
     * @param excluded 抓全部应用，只有这些（包名）不抓。null 是别的范围。和 [selected] 都是 null 时是全部应用。
     * @param lastWrittenAt 最近一次把记录写进库的时刻: 页面上"目前记到"的数是那时候的。还没有写过是 null。
     */
    data class Running(
        val sessionId: Long,
        val startedAt: Long,
        val endsAt: Long?,
        val selected: Set<String>?,
        val excluded: Set<String>? = null,
        val lastWrittenAt: Long? = null,
    ) : CapturePhase

    /** 正在收尾: 这一小段不能再点停止，也不能开始。 */
    data object Stopping : CapturePhase
}

/** 为什么没能开始。前六种是系统或者抓包的服务说的（[StartRefusal]），后两种出在请求同意的那一步。 */
enum class StartProblem {
    ALREADY_RUNNING,
    NO_NETWORK_PERMISSION,
    OTHER_VPN_ACTIVE,
    NO_NETWORK,
    NO_APP_TO_CAPTURE,
    NOT_IN_FOREGROUND,

    /** 系统问"允许建 VPN 吗"的时候没有点同意。 */
    CONSENT_DECLINED,

    /** 这台手机打不开系统的那个确认框。 */
    CONSENT_UNAVAILABLE;

    companion object {
        fun of(refusal: StartRefusal): StartProblem = when (refusal) {
            StartRefusal.ALREADY_RUNNING -> ALREADY_RUNNING
            StartRefusal.NO_NETWORK_PERMISSION -> NO_NETWORK_PERMISSION
            StartRefusal.OTHER_VPN_ACTIVE -> OTHER_VPN_ACTIVE
            StartRefusal.NO_NETWORK -> NO_NETWORK
            StartRefusal.NO_APP_TO_CAPTURE -> NO_APP_TO_CAPTURE
            StartRefusal.NOT_IN_FOREGROUND -> NOT_IN_FOREGROUND
        }
    }
}

/** 抓包期间通知栏里那条带"停止"按钮的通知，现在显示得出来吗。 */
enum class StopNotification {
    /** 显示得出来，或者还不知道（不知道时不说成"显示不出来"）。 */
    SHOWN,

    /** 系统没有允许本应用发通知。 */
    BLOCKED,

    /** 允许发通知，但"正在抓包"这一类在系统设置里被关掉了。 */
    CHANNEL_OFF,
}

/** 开始之前选的范围是哪一种。 */
enum class ScopeMode {
    /** 全部应用。 */
    ALL,

    /** 只抓选中的应用。 */
    ONLY,

    /** 全部应用，除了选中的。 */
    EXCEPT,
}

/**
 * 开始之前选好的东西。
 *
 * @param durationMinutes [CaptureDefaults.DURATION_OPTIONS_MINUTES] 里的一个。
 * @param mode 范围是哪一种。
 * @param selected 现在这种范围的清单里有几个应用（只数现在还装着的）。"只抓选中的"和"除了选中的"各有一份清单，互不影响。
 * @param selectedNames 清单里按名称排在最前面的几个，给页面写"已选 3 个：甲、乙、丙"。
 */
@Immutable
data class CaptureSetup(
    val durationMinutes: Int = CaptureDefaults.DEFAULT_DURATION_MINUTES,
    val mode: ScopeMode = ScopeMode.ALL,
    val selected: Int = 0,
    val selectedNames: List<String> = emptyList(),
) {
    /** 不限时。 */
    val unlimited: Boolean get() = durationMinutes == CaptureDefaults.UNLIMITED

    /** 要不要挑应用: 全部应用时不用。 */
    val picks: Boolean get() = mode != ScopeMode.ALL

    /** 挑的是不抓的应用。 */
    val excluding: Boolean get() = mode == ScopeMode.EXCEPT

    /**
     * 现在能不能点开始: 要挑应用的两种范围至少要选一个。
     * "除了选中的"一个都没选时也不让开始: 那和"全部应用"是一回事，悄悄当成全部应用去抓的话，
     * 用户以为有应用没被抓，其实都抓了。
     */
    val canStart: Boolean get() = !picks || selected > 0
}

/** 上一次抓包是怎么结束的。[sessionId] 不是 null 时有结果可看。 */
@Immutable
data class CaptureEnded(val reason: StopReason, val sessionId: Long?)

/** 抓包页要显示的全部内容。 */
@Immutable
data class CaptureUiState(
    /** 数据库的第一批结果还没到: 这时先不画"以前的抓包"。上面的开始区不等它。 */
    val loading: Boolean = true,

    /** 算这一屏内容时是哪一天（按手机的时区，从 1970-01-01 起的第几天），用来写"今天""昨天"。 */
    val today: Long = 0,

    /** 以前的抓包，新的在前。正在进行的那一次不在里面，它在 [live] 里。 */
    val sessions: List<SessionLine> = emptyList(),
    val phase: CapturePhase = CapturePhase.Ready,
    val setup: CaptureSetup = CaptureSetup(),

    /** 上一次点开始没成的原因。没有时是 null。 */
    val problem: StartProblem? = null,

    /** 上一次抓包是怎么结束的。没有要说的时是 null。 */
    val ended: CaptureEnded? = null,
    val notification: StopNotification = StopNotification.SHOWN,

    /** 正在进行的那一次目前记到了什么。库里还没有它的记录时是 null。 */
    val live: SessionLine? = null,

    /**
     * 范围里点了名的应用的名称（包名 → 名称）: "只抓选中的"里选中的，和"除了选中的"里不抓的。
     * 查不到名称的（已经卸载的、没有名称的）不在里面: 页面上写包名。
     */
    val names: Map<String, String> = emptyMap(),
)

/** 挑应用的页面上的一个应用。 */
@Immutable
data class PickerApp(
    val packageName: String,

    /** 应用的名称。没有名称的写包名。 */
    val name: String,
    val versionCode: Long,
    val selected: Boolean,

    /** 名称下面要不要写包名: 有别的应用和它同名，或者它没有名称时才写。 */
    val showPackage: Boolean,
)

/** 挑应用的页面要显示的全部内容。 */
@Immutable
data class PickerUiState(
    /** 应用列表还没从数据库里读出来。 */
    val loading: Boolean = true,

    /** 桌面上有图标的应用，按名称排。 */
    val apps: List<PickerApp> = emptyList(),

    /** 桌面上没有图标的应用（多半是系统自带的），按名称排。 */
    val hidden: List<PickerApp> = emptyList(),

    /** 选了几个（不管现在搜的是什么）。 */
    val selected: Int = 0,

    /** 手机上一共有几个应用。0 是应用列表是空的（还没读到过）。 */
    val total: Int = 0,

    /** 现在挑的是不抓的应用（范围是"全部应用，除了选中的"）。false 是挑要抓的。 */
    val excluding: Boolean = false,
) {
    /** 搜索没有搜到任何应用。 */
    val noMatch: Boolean get() = !loading && total > 0 && apps.isEmpty() && hidden.isEmpty()
}

/** 抓包结果页里的一个应用，和它在这次抓包里的连接。 */
@Immutable
data class SessionAppUi(
    /**
     * 应用列表里的名称。查不到时是 null（已经卸载的、应用列表里还没有的；"认不出是哪个应用"和"几个应用共用一个身份"的组也是）:
     * 页面上写包名，并写明查不到名称。
     */
    val name: String?,
    val versionCode: Long,
    val group: AppGroup,

    /** 这一组的连接来自几个应用共用的一个身份时，共用它的应用的名称，按名称排。别的组是空的。 */
    val sharedNames: List<String> = emptyList(),

    /** 这个应用是浏览器: 别的应用借它显示网页时，连接记在它这里，页面上加一句说明。拿不准的都是 false。 */
    val browser: Boolean = false,
) {
    /** 包名。"认不出是哪个应用"和"几个应用共用一个身份"的组是 null。 */
    val packageName: String? get() = group.packageName

    /** 几个应用共用一个身份，分不清是其中哪一个。 */
    val shared: Boolean get() = group.sharedUid != null

    /** 这一组在页面上的固定名字（记着哪些展开了、列表里的键都用它）。 */
    val key: String get() = packageName ?: group.sharedUid?.let(SessionExpansion::sharedKey) ?: SessionExpansion.UNKNOWN_APP
}

/** 抓包结果页要显示的全部内容。 */
@Immutable
data class SessionUiState(
    /** 这是哪一次抓包的内容。页面用它判断拿到的是不是自己要的那一次。 */
    val sessionId: Long? = null,

    /** 数据库的第一批结果还没到。 */
    val loading: Boolean = true,
    val today: Long = 0,

    /** 这次抓包的概况。库里没有这一次（比如已经删除）时是 null。 */
    val session: SessionLine? = null,

    /** 按应用分组，照 [sort] 排；几个应用共用一个身份的组在后面，认不出是哪个应用的那一组在最后。 */
    val apps: List<SessionAppUi> = emptyList(),

    /** [apps] 现在是照什么排的。 */
    val sort: SessionSort = SessionSort.TRAFFIC,

    /** 这一次还在进行: 没有结束时间不是因为被打断了。 */
    val live: Boolean = false,

    /**
     * 这一次正在抓，可以刷新: 页面上写"上次更新"，给刷新按钮，也可以下拉刷新。
     * 已经结束的、正在收尾的都是 false: 那时没有可刷新的东西。
     */
    val refreshable: Boolean = false,

    /** 最近一次把记录写进库的时刻: 页面上的数是那时候的。只在 [refreshable] 时有意义；这一次还没有写过是 null。 */
    val lastWrittenAt: Long? = null,

    /** 到现在为止做完了几次刷新。页面看到它变了，就知道自己要的那一次刷新结束了（有没有新记录都算结束）。 */
    val refreshes: Int = 0,

    /** 范围里点了名的应用的名称（包名 → 名称）: 选中的，或者不抓的。查不到名称的不在里面: 页面上写包名。 */
    val names: Map<String, String> = emptyMap(),

    /**
     * 这一次开得比现在选的保留期还久时，是那个保留期: 超过保留期没有再出现的连接记录会被清理删掉，
     * 合计可能不是从开始算起的全部，页面据此写一句说明。没有超过时是 null。
     */
    val pastRetention: RetentionPeriod? = null,
)

/**
 * 抓包页、挑应用的页面和抓包结果页的状态，以及开始和停止。
 *
 * - 抓包现在怎么样了，看 [CaptureControl.state]；以前的抓包和连接记录来自数据库。两边都是有变化才发新的内容，没有任何定时刷新。
 * - 开始之前选的时长、范围、选中的应用记在这里: 转屏、切到别的页面再回来都不丢。
 * - 整个 App 只有一个，[showSession] 决定结果页现在看哪一次。调用之后、新内容到之前，[session] 里还是上一次的:
 *   用 [SessionUiState.sessionId] 区分。
 *
 * 把记录整理成一行一行（按应用分组、按域名合并、合计）是纯计算，在 [compute] 上做，不占主线程。
 *
 * @param grants 本应用自己的授权现在有没有。这里只看能不能发通知。
 * @param channelOn "正在抓包"这一类通知在系统设置里是不是开着（null: 不知道）。
 * @param retention 用户现在选的保留期。结果页用它判断这一次是不是开得比保留期还久。
 * @param browsers 手机上哪些应用是浏览器（包名）。要问系统，调用的一方自己换到后台线程；问不到时给空的。
 * @param ownPackage 本应用自己的包名。它必须留在 VPN 里，所以挑"不抓的应用"时不列它，开始时也不会把它排除。
 * @param collation 按名字排的时候名称怎么比。默认是手机现在的语言的排序规则，不分大小写。
 */
@OptIn(ExperimentalCoroutinesApi::class)
// 整个 App 只有一个，不会被换掉；对外只有不会变的 Flow 和方法。标成稳定，界面拿着它不会因此多重画。
@Stable
class CaptureViewModel(
    private val captures: CaptureRepository,
    repository: MonitorRepository,
    private val control: CaptureControl,
    grants: StateFlow<Grants?>,
    private val channelOn: suspend () -> Boolean? = { null },
    retention: Flow<RetentionPeriod> = flowOf(RetentionPeriod.DEFAULT),
    private val browsers: suspend () -> Set<String> = { emptySet() },
    private val ownPackage: String = "",
    private val collation: () -> Comparator<String> = { localCollation() },
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    compute: CoroutineDispatcher = Dispatchers.Default,
    started: SharingStarted = SharingStarted.WhileSubscribed(STOP_AFTER_MS),
) : ViewModel() {

    /** 开始之前选好的东西。 */
    private data class Choice(
        val durationMinutes: Int = CaptureDefaults.DEFAULT_DURATION_MINUTES,
        val mode: ScopeMode = ScopeMode.ALL,
        /** "只抓选中的"那一份清单。 */
        val only: Set<String> = emptySet(),
        /** "全部应用，除了选中的"那一份清单。和上面那一份分开记: 来回切换范围，两份都不丢。 */
        val except: Set<String> = emptySet(),
    ) {
        /** 现在在挑的是不抓的应用。 */
        val excluding: Boolean get() = mode == ScopeMode.EXCEPT

        /** 现在这种范围用的那一份清单。全部应用时是"只抓选中的"那一份: 从全部应用点进去挑，挑的就是它。 */
        val packages: Set<String> get() = if (excluding) except else only
    }

    /** 一次抓包从库里读出来、整理好的内容。排序和"现在是不是正在抓"另外算: 它们变了不用重新整理。 */
    private class Loaded(
        val session: CaptureSession,
        val result: SessionResult,
        val known: Map<String, AppRecord>,
        val labels: Map<String, String>,
        val names: Map<String, String>,
        val browsers: Set<String>,
        val pastRetention: RetentionPeriod?,
    )

    /**
     * 页面自己记的事。
     *
     * @param problem 上一次点开始，当场就知道没成的原因。
     * @param awaitingConsent 正在等用户看完说明、去系统的确认框里点同意。
     * @param dismissed 用户已经看过、关掉了的那个状态（一次拒绝，或者一次结束）: 还是它的话不再显示。
     *   要让它不算数，得等抓包的状态已经不是它了再改（见 [start]）: 下一次的结果可以和它一模一样，只靠比较分不出来。
     */
    private data class Local(val problem: StartProblem? = null, val awaitingConsent: Boolean = false, val dismissed: CaptureState? = null)

    /** 页面上不用查数据库就知道的那一半。 */
    private data class Front(val state: CaptureState, val choice: Choice, val local: Local, val notification: StopNotification)

    private val target = MutableStateFlow<Long?>(null)
    private val choice = MutableStateFlow(Choice())
    private val local = MutableStateFlow(Local())
    private val channel = MutableStateFlow<Boolean?>(null)
    private val pickerFilter = MutableStateFlow("")
    private val sort = MutableStateFlow(SessionSort.TRAFFIC)
    private val refreshes = MutableStateFlow(0)

    // 有一次刷新正在做。只在主线程上读写。
    private var refreshing = false

    /** 挑应用的页面上搜索框里的字。输入框直接读它，打字不用等状态绕一圈。 */
    var pickerQuery: String by mutableStateOf("")
        private set

    /** 还装着的应用。null 是还没读出来。 */
    private val installed: StateFlow<List<InstalledApp>?> =
        repository.apps.map<List<InstalledApp>, List<InstalledApp>?> { it }.stateIn(viewModelScope, started, null)

    /** 库里的每一次抓包，新的在前，正在进行的那一次也在里面。null 是第一批结果还没到。 */
    private val lines: Flow<List<SessionLine>?> = flow {
        emit(null)
        emitAll(combine(captures.sessions, captures.allFlows) { sessions, flows -> CaptureViews.sessionLines(sessions, flows) })
    }

    private val front: Flow<Front> = combine(control.state, choice, local, grants, channel) { _, choice, _, grants, channel ->
        // 抓包的状态和页面自己记的事在这里现读，不用 combine 送来的那一对: 两样是各自送到的，可能一新一旧。
        // 拿已经不算"关掉了"的新记录去配还没送到的旧状态，关掉的那段说明会再出现一下。
        // 先读记录、再读状态: [start] 等状态变了才改记录，所以读到新记录时，读到的状态一定也是新的。
        val mine = local.value
        Front(control.state.value, choice, mine, notification(grants, channel))
    }

    /** 抓包页: 开始区（或者正在抓的样子），和以前的每一次抓包。 */
    val page: StateFlow<CaptureUiState> = combine(lines, front, installed) { lines, front, installed -> page(lines, front, installed) }
        .flowOn(compute)
        .stateIn(
            viewModelScope,
            started,
            // 页面一出来就照现在的状态画: 正在抓的时候不会先闪一下"开始抓包"。
            page(null, Front(control.state.value, choice.value, local.value, notification(grants.value, channel.value)), null),
        )

    /** 挑应用的页面。 */
    val picker: StateFlow<PickerUiState> = combine(installed, choice, pickerFilter) { installed, choice, query ->
        if (installed == null) PickerUiState(excluding = choice.excluding) else picker(installed, choice.packages, query, choice.excluding)
    }.flowOn(compute).stateIn(viewModelScope, started, PickerUiState())

    /** 抓包结果页: [showSession] 选的那一次。 */
    val session: StateFlow<SessionUiState> = target.flatMapLatest { id ->
        if (id == null) {
            flowOf(SessionUiState())
        } else {
            // 先把记录整理好（要算的多），再配上排序和抓包现在的状态（只是换个顺序、填几个字段）:
            // 换一种排法、写库的时刻变了，都不用把记录重新整理一遍。
            val loaded = combine(captures.session(id), captures.flows(id), repository.apps, retention, browsersNow()) { session, flows, apps, period, browsers ->
                if (session == null) return@combine null
                val known = apps.associate { it.app.packageName to it.app }
                val result = CaptureViews.result(session, flows, sharers = apps.groupBy({ it.app.uid }, { it.app.packageName }))
                Loaded(
                    session = session,
                    result = result,
                    known = known,
                    labels = known.mapValues { it.value.label },
                    names = scopeNames(listOfNotNull(result.session.selected, result.session.excluded), apps),
                    browsers = browsers,
                    // 还没结束的算到现在。不为它定时重算: 记录一变这里就重算一次，正在抓的那一次一直有新记录。
                    pastRetention = period.takeIf { CaptureViews.outlastsRetention(session, clock(), it) },
                )
            }
            combine(loaded, control.state, sort, refreshes) { content, state, order, done ->
                if (content == null) {
                    SessionUiState(sessionId = id, loading = false, today = today(), sort = order, refreshes = done)
                } else {
                    sessionState(id, content, state, order, done)
                }
            }
        }
    }.flowOn(compute).stateIn(viewModelScope, started, SessionUiState())

    // ---------------------------------------------------------------- 开始之前的选择

    /** 选时长。不在选项里的不理。 */
    fun setDuration(minutes: Int) {
        if (minutes in CaptureDefaults.DURATION_OPTIONS_MINUTES) choice.update { it.copy(durationMinutes = minutes) }
    }

    /** 选范围: 全部应用、只抓选中的，还是全部应用除了选中的。两份清单各记各的，不会因为来回切换而丢。 */
    fun setScopeMode(mode: ScopeMode) {
        choice.update { it.copy(mode = mode) }
    }

    /**
     * 挑应用的页面上点了一个应用: 选上，或者取消。改的是现在这种范围的那一份清单。
     *
     * 范围是"全部应用"时同时定成"只抓选中的应用": 在挑应用，要的就是这个。（进程被系统回收以后回到挑应用的页面时，
     * 之前选的范围已经不在了，不这样的话挑完回去看到的会是"全部应用"。）
     */
    fun toggleApp(packageName: String) {
        fun toggled(packages: Set<String>) = if (packageName in packages) packages - packageName else packages + packageName
        choice.update {
            if (it.excluding) it.copy(except = toggled(it.except)) else it.copy(mode = ScopeMode.ONLY, only = toggled(it.only))
        }
    }

    /** 一个都不选。清的是现在这种范围的那一份清单。 */
    fun clearSelection() {
        choice.update { if (it.excluding) it.copy(except = emptySet()) else it.copy(only = emptySet()) }
    }

    /** 挑应用的页面上搜索框里的字变了。 */
    fun onPickerQuery(text: String) {
        pickerQuery = text
        pickerFilter.value = text
    }

    // ---------------------------------------------------------------- 开始和停止

    /**
     * 点了"开始抓包"。
     *
     * 要挑应用的两种范围而一个都没选时什么都不做（页面上那时按钮是灰的，并写着原因）。
     * 系统还没允许建 VPN 时不直接弹系统的确认框，先让页面说明（[CapturePhase.Consent]）。
     */
    fun start() {
        val chosen = choice.value
        val scope = when (chosen.mode) {
            ScopeMode.ALL -> CaptureScope.All
            ScopeMode.ONLY -> {
                val packages = stillInstalled(chosen.only, installed.value)
                if (packages.isEmpty()) return
                CaptureScope.Selected(packages)
            }
            ScopeMode.EXCEPT -> {
                val packages = stillInstalled(excludable(chosen.except), installed.value)
                if (packages.isEmpty()) return
                CaptureScope.AllExcept(packages)
            }
        }
        // 新的一次尝试: 上一次的原因和已经关掉的说明都不算数了。
        // 先去开始，回来以后再一次改完: 这时抓包的状态已经不是上一次的结果了。先改的话，
        // 状态还是上一次的结果、"已经关掉"却不算数了，关掉的那段说明会再出现一下。
        val result = control.start(CaptureRequest(scope, chosen.durationMinutes))
        local.value = when (result) {
            StartResult.Started -> Local()
            StartResult.NeedsConsent -> Local(awaitingConsent = true)
            is StartResult.Refused -> Local(problem = StartProblem.of(result.reason))
        }
    }

    /** 系统的"允许建 VPN"确认框。已经允许过是 null: 这时直接再开始一次就行。 */
    fun consentIntent(): Intent? = control.consentIntent()

    /** 系统的确认框关掉了。同意了就接着开始；没同意就说明为什么没开始。 */
    fun onConsentResult(granted: Boolean) {
        if (granted) start() else local.value = Local(problem = StartProblem.CONSENT_DECLINED)
    }

    /** 系统的确认框打不开。 */
    fun onConsentUnavailable() {
        local.value = Local(problem = StartProblem.CONSENT_UNAVAILABLE)
    }

    /** 看完说明以后不想继续了。 */
    fun cancelConsent() {
        local.update { it.copy(awaitingConsent = false) }
    }

    /** 点了"停止抓包"。没有在抓时什么都不做。 */
    fun stop() {
        val _ = control.stop()
    }

    /** 把"没能开始"或者"上一次是怎么结束的"那段说明关掉。 */
    fun dismiss() {
        local.value = Local(dismissed = control.state.value)
    }

    /** 再看一次"正在抓包"这一类通知是不是开着。页面回到前台时调: 用户可能刚从系统设置里改完回来。 */
    fun refreshChannel() {
        viewModelScope.launch { channel.value = channelOn() }
    }

    // ---------------------------------------------------------------- 结果页

    /** 看这一次抓包的结果。 */
    fun showSession(id: Long) {
        target.value = id
    }

    /** 结果页里的应用照什么排。只记在这里: 换一次抓包看、转屏都还是它，下次打开应用回到按流量。 */
    fun setSessionSort(order: SessionSort) {
        sort.value = order
    }

    /**
     * 刷新: 让正在进行的抓包把攒着的记录马上写进库。写进去以后数据库自己会把新内容送到页面上。
     *
     * 做完（不管有没有新记录可写、是不是还在抓）就把 [SessionUiState.refreshes] 加一，页面据此收起转圈。
     * 上一次还没做完时再点不另起一次: 那一次做完时一样会加一。这里只是等，写库在抓包服务自己的后台协程上。
     */
    fun refresh() {
        if (refreshing) return
        refreshing = true
        viewModelScope.launch {
            try {
                val _ = control.writeNow()
            } finally {
                refreshing = false
                refreshes.update { it + 1 }
            }
        }
    }

    /** 删除一次抓包的记录（连同它记到的全部连接）。删完以后列表和结果页自己会跟着变。 */
    fun delete(id: Long) {
        // 那一次已经不在了时返回 false: 结果一样，不用另外处理。
        viewModelScope.launch { val _ = captures.delete(id) }
    }

    // ---------------------------------------------------------------- 整理

    private fun page(lines: List<SessionLine>?, front: Front, installed: List<InstalledApp>?): CaptureUiState {
        val state = front.state
        // 正在抓的那一次也在库里，也没有结束时间。它不算"以前的抓包"，更不是"没有正常结束"。
        // 同一时间只有一次抓包在跑，所以正在抓的时候没有结束时间的就是它。
        val liveId = (state as? CaptureState.Running)?.sessionId ?: (state as? CaptureState.Stopping)?.sessionId
        val (live, past) = lines.orEmpty().partition { it.id == liveId || (state.busy && it.durationMs == null) }
        val seen = state == front.local.dismissed
        val running = state as? CaptureState.Running
        val runningScope = (running?.scope as? CaptureScope.Selected)?.packages
        val runningExcluded = (running?.scope as? CaptureScope.AllExcept)?.packages
        return CaptureUiState(
            loading = lines == null,
            today = today(),
            sessions = past,
            phase = when (state) {
                is CaptureState.Starting -> CapturePhase.Starting
                is CaptureState.Running -> CapturePhase.Running(
                    sessionId = state.sessionId,
                    startedAt = state.startedAt,
                    endsAt = state.endsAt,
                    selected = runningScope,
                    excluded = runningExcluded,
                    lastWrittenAt = state.lastWrittenAt,
                )
                is CaptureState.Stopping -> CapturePhase.Stopping
                else -> if (front.local.awaitingConsent) CapturePhase.Consent else CapturePhase.Ready
            },
            setup = setup(front.choice, installed),
            // 当场知道的原因优先；抓包的服务后来才说的（没有网、选中的应用一个都没装）从状态里看。
            problem = front.local.problem ?: (state as? CaptureState.Refused)?.takeUnless { seen }?.let { StartProblem.of(it.reason) },
            ended = (state as? CaptureState.Stopped)?.takeUnless { seen }?.let { CaptureEnded(it.reason, it.sessionId) },
            notification = front.notification,
            live = live.firstOrNull(),
            names = scopeNames(
                lines.orEmpty().mapNotNull { it.selected ?: it.excluded } + listOfNotNull(runningScope, runningExcluded),
                installed,
            ),
        )
    }

    private fun sessionState(id: Long, content: Loaded, state: CaptureState, order: SessionSort, refreshes: Int): SessionUiState {
        val session = content.session
        // 只有状态说"正在抓的就是这一次"时才能刷新；正在收尾时最后一批已经在写，没有可刷新的。
        val running = (state as? CaptureState.Running)?.takeIf { it.sessionId == id && !session.finished }
        return SessionUiState(
            sessionId = id,
            loading = false,
            today = today(),
            session = content.result.session,
            apps = CaptureViews.sortGroups(content.result.apps, order, content.labels, collation()).map { group ->
                val record = group.packageName?.let(content.known::get)
                SessionAppUi(
                    name = record?.label?.ifBlank { null },
                    versionCode = record?.versionCode ?: 0,
                    group = group,
                    sharedNames = group.sharedBy.map { name -> content.known[name]?.label?.ifBlank { null } ?: name }.sortedWith(NAMES),
                    browser = group.packageName?.let { it in content.browsers } == true,
                )
            },
            sort = order,
            // 同一时间只有一次抓包在跑，所以正在抓的时候没有结束时间的就是正在抓的那一次。
            live = !session.finished && state.busy,
            refreshable = running != null,
            lastWrittenAt = running?.lastWrittenAt,
            refreshes = refreshes,
            names = content.names,
            pastRetention = content.pastRetention,
        )
    }

    /** 手机上哪些应用是浏览器。先给空的，不让页面等；问到了再补上。 */
    private fun browsersNow(): Flow<Set<String>> = flow {
        emit(emptySet())
        emit(browsers())
    }

    /** "不抓的应用"里真的能排除的: 本应用自己必须留在 VPN 里，不算。 */
    private fun excludable(packages: Set<String>): Set<String> = if (ownPackage in packages) packages - ownPackage else packages

    private fun setup(choice: Choice, installed: List<InstalledApp>?): CaptureSetup {
        val packages = stillInstalled(if (choice.excluding) excludable(choice.except) else choice.only, installed)
        val names = installed.orEmpty().filter { it.app.packageName in packages }.map(::displayName).sortedWith(NAMES)
        return CaptureSetup(
            durationMinutes = choice.durationMinutes,
            mode = choice.mode,
            selected = packages.size,
            selectedNames = names.take(NAMES_SHOWN),
        )
    }

    private fun picker(all: List<InstalledApp>, chosen: Set<String>, query: String, excluding: Boolean): PickerUiState {
        // 挑不抓的应用时不列本应用自己: 它必须留在 VPN 里，选了也排除不了。
        val installed = if (excluding) all.filter { it.app.packageName != ownPackage } else all
        val selected = if (excluding) excludable(chosen) else chosen
        val wanted = query.trim().lowercase(Locale.ROOT)
        val sameName = installed.groupingBy { displayName(it).lowercase(Locale.ROOT) }.eachCount()
        val (shown, hidden) = installed
            .filter { wanted.isEmpty() || wanted in it.app.label.lowercase(Locale.ROOT) || wanted in it.app.packageName.lowercase(Locale.ROOT) }
            .sortedWith(compareBy<InstalledApp, String>(NAMES) { displayName(it) }.thenBy { it.app.packageName })
            .partition { it.app.hasLauncher }
        fun row(app: InstalledApp) = PickerApp(
            packageName = app.app.packageName,
            name = displayName(app),
            versionCode = app.app.versionCode,
            selected = app.app.packageName in selected,
            showPackage = app.app.label.isBlank() || (sameName[displayName(app).lowercase(Locale.ROOT)] ?: 0) > 1,
        )
        return PickerUiState(
            loading = false,
            apps = shown.map(::row),
            hidden = hidden.map(::row),
            selected = stillInstalled(selected, installed).size,
            total = installed.size,
            excluding = excluding,
        )
    }

    private fun today(): Long = Instant.ofEpochMilli(clock()).atZone(zone()).toLocalDate().toEpochDay()

    companion object {
        /** 页面不显示以后，再等这么久才停止订阅数据库（转屏、切到别的页面马上回来时不用重新查）。 */
        const val STOP_AFTER_MS: Long = 5_000

        /** 抓包页上"已选 N 个"后面最多写几个名称。 */
        const val NAMES_SHOWN: Int = 3

        private val NAMES: Comparator<String> = String.CASE_INSENSITIVE_ORDER

        /**
         * 手机现在的语言的排序规则，不分大小写（重音还是分的）。
         * 按字符编码比的话，中文的名称是乱的，带重音的字母会排到 z 后面。
         */
        internal fun localCollation(): Comparator<String> {
            val collator = Collator.getInstance(Locale.getDefault()).apply { strength = Collator.SECONDARY }
            return Comparator { a, b -> collator.compare(a, b) }
        }

        private fun displayName(app: InstalledApp): String = app.app.label.ifBlank { app.app.packageName }

        /**
         * 选中的应用里现在还装着的。应用列表还没读出来时不知道，原样返回。
         * 选了以后又卸载掉的应用不该再算在"选了几个"里，也不该让抓包去等一个不存在的应用。
         */
        private fun stillInstalled(selected: Set<String>, installed: List<InstalledApp>?): Set<String> {
            if (installed == null) return selected
            val present = installed.mapTo(HashSet()) { it.app.packageName }
            return selected.filterTo(LinkedHashSet()) { it in present }
        }

        /**
         * 这些范围里点了名的应用（选中的，或者不抓的）的名称（包名 → 名称）。应用列表里查不到的、没有名称的不在里面。
         * 只留用得上的那几个: 页面拿到的不是整张应用列表。
         */
        private fun scopeNames(scopes: Collection<Set<String>>, installed: List<InstalledApp>?): Map<String, String> {
            if (scopes.isEmpty() || installed == null) return emptyMap()
            val wanted = scopes.flatMapTo(HashSet()) { it }
            val names = HashMap<String, String>()
            for (app in installed) {
                if (app.app.packageName in wanted && app.app.label.isNotBlank()) names[app.app.packageName] = app.app.label
            }
            return names
        }

        /** 通知栏里那条带"停止"按钮的通知显示得出来吗。不知道的都当成显示得出来。 */
        internal fun notification(grants: Grants?, channelOn: Boolean?): StopNotification = when {
            grants?.notifications == false -> StopNotification.BLOCKED
            channelOn == false -> StopNotification.CHANNEL_OFF
            else -> StopNotification.SHOWN
        }

        fun factory(
            captures: CaptureRepository,
            repository: MonitorRepository,
            control: CaptureControl,
            grants: StateFlow<Grants?>,
            channelOn: suspend () -> Boolean?,
            retention: Flow<RetentionPeriod>,
            browsers: suspend () -> Set<String>,
            ownPackage: String,
        ): ViewModelProvider.Factory =
            viewModelFactory { initializer { CaptureViewModel(captures, repository, control, grants, channelOn, retention, browsers, ownPackage) } }
    }
}
