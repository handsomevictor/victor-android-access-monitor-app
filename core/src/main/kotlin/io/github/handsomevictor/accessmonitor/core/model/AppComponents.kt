package io.github.handsomevictor.accessmonitor.core.model

/**
 * 一个 App 在清单里声明的、能让它在后台跑起来的组件。只在打开详情页时按单个 App 读（数据源 S1）。
 *
 * 都是类名，排好序。声明了不等于正在运行；被停用的组件也算在内。
 */
data class AppComponents(
    /** 声明的服务。 */
    val services: List<String>,

    /** 开机后会被系统叫起来的广播接收器。 */
    val bootReceivers: List<String>,
)
