package io.github.handsomevictor.accessmonitor

import android.os.Looper
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import org.robolectric.Shadows.shadowOf

/**
 * 停掉这个范围里的协程，并等它们真的停下来。
 *
 * 测试收尾时先调它再关数据库。只取消不等的话，还在路上的查询会撞上已经关掉的数据库，
 * 抛出的异常没人接，会被之后某一条不相干的测试捡到: 偶尔失败，报在别的测试头上。
 *
 * 按次数等，不按时钟等（这里的系统时钟是模拟的）。
 */
fun CoroutineScope.stopAndWait() = coroutineContext.job.stopAndWait()

/** 同上，停的是 ViewModel 自己的协程（它们不跟着测试的协程范围走）。 */
fun ViewModel.stopAndWait() = viewModelScope.stopAndWait()

private fun Job.stopAndWait() {
    cancel()
    repeat(STOP_ROUNDS) {
        // 有的协程要回到主线程才能结束。
        shadowOf(Looper.getMainLooper()).idle()
        if (isCompleted) return
        Thread.sleep(STOP_STEP_MS)
    }
    throw AssertionError("协程等了 ${STOP_ROUNDS * STOP_STEP_MS} 毫秒还没停")
}

private const val STOP_ROUNDS = 1000
private const val STOP_STEP_MS = 5L
