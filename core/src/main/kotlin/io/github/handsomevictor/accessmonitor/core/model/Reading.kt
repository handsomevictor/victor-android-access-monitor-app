package io.github.handsomevictor.accessmonitor.core.model

/**
 * 一次读取的结果: 读到了，或者读不到（带原因）。
 *
 * "读不到"和"没有"是两回事。读不到时界面要写"读不到"和原因，规则不下结论。
 */
sealed interface Reading<out T> {

    /** 读到了。[value] 可以是空的，那表示"确实没有"。 */
    data class Ok<out T>(val value: T) : Reading<T>

    /**
     * 读不到。
     *
     * [detail] 只放出错的类型名（比如异常的类名），不放可能带个人数据的报错内容。
     */
    data class Unavailable(val reason: Reason, val detail: String? = null) : Reading<Nothing>

    enum class Reason {
        /** 用户还没有给这项授权。 */
        NOT_GRANTED,

        /** 调用出错了。 */
        FAILED,

        /** 这台设备或这个系统版本上没有这个接口。 */
        UNSUPPORTED,
    }

    /** 读到的值；读不到时是 null。 */
    fun valueOrNull(): T? = when (this) {
        is Ok -> value
        is Unavailable -> null
    }

    /** 读不到的原因；读到了是 null。 */
    fun reasonOrNull(): Reason? = when (this) {
        is Ok -> null
        is Unavailable -> reason
    }

    /** 对读到的值做变换。读不到时原样传下去，原因不丢。 */
    fun <R> map(transform: (T) -> R): Reading<R> = when (this) {
        is Ok -> Ok(transform(value))
        is Unavailable -> this
    }
}
