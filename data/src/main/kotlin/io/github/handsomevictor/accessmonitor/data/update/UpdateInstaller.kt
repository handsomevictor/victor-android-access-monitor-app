package io.github.handsomevictor.accessmonitor.data.update

import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import io.github.handsomevictor.accessmonitor.core.update.Outcome
import io.github.handsomevictor.accessmonitor.core.update.UpdateFailure
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 把一个已经校验过的安装包交给系统安装。 */
fun interface UpdateInstaller {
    /**
     * 等到系统给出结果才返回。系统会弹出确认框，用户点一下。
     * 装成功时本 App 会被系统结束掉再换成新版本，所以一般等不到"成功"这个返回值。
     */
    suspend fun install(file: File): Outcome<Unit>
}

/** 系统对一次安装说了什么。 */
sealed interface InstallStep {
    /** 要用户确认: 把系统给的确认页面打开。 */
    data object NeedsConfirmation : InstallStep
    data class Done(val outcome: Outcome<Unit>) : InstallStep

    companion object {
        /** 系统的状态码归类。不认识的状态码一律算失败。 */
        fun of(status: Int): InstallStep = when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> NeedsConfirmation
            PackageInstaller.STATUS_SUCCESS -> Done(Outcome.Ok(Unit))
            // 用户在确认框里点了取消。
            PackageInstaller.STATUS_FAILURE_ABORTED -> Done(Outcome.Failed(UpdateFailure.CANCELLED))
            else -> Done(Outcome.Failed(UpdateFailure.INSTALL_FAILED))
        }
    }
}

/**
 * 用系统的 `PackageInstaller` 会话安装（docs/RELEASE.md"应用内更新"的第 6 步）。
 *
 * - 只能装本 App 自己: 会话写明了包名，系统会拒绝包名不同的安装包；签名不同的系统也会拒绝。
 * - 结果通过一条只发给本 App 的广播回来。接收器只在安装期间注册，不写在清单里，别的 App 发不进来。
 * - 中途取消（协程被取消）时放弃会话，不留半截的安装。
 */
class SystemUpdateInstaller(context: Context, private val io: CoroutineDispatcher = Dispatchers.IO) : UpdateInstaller {

    private val appContext = context.applicationContext

    override suspend fun install(file: File): Outcome<Unit> {
        val installer = appContext.packageManager.packageInstaller
        val result = CompletableDeferred<Outcome<Unit>>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                // 系统发来的结果一定带状态。不带状态的广播什么也没说，不理它，接着等。
                if (!intent.hasExtra(PackageInstaller.EXTRA_STATUS)) return
                val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
                when (val step = InstallStep.of(status)) {
                    is InstallStep.Done -> result.complete(step.outcome)
                    InstallStep.NeedsConfirmation -> if (!showConfirmation(context, intent)) {
                        result.complete(Outcome.Failed(UpdateFailure.INSTALL_FAILED))
                    }
                }
            }
        }
        val action = appContext.packageName + ACTION_SUFFIX
        val _ = ContextCompat.registerReceiver(appContext, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        var sessionId = NO_SESSION
        var committed = false
        try {
            sessionId = withContext(io) { writeSession(installer, file) }
            val status = PendingIntent.getBroadcast(
                appContext,
                sessionId,
                // 写明包名: 这条广播只发给本 App。系统要往里填结果，所以必须是可变的。
                Intent(action).setPackage(appContext.packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
            installer.openSession(sessionId).use { it.commit(status.intentSender) }
            committed = true
            return result.await()
        } catch (_: IOException) {
            return Outcome.Failed(UpdateFailure.INSTALL_FAILED)
        } catch (_: SecurityException) {
            return Outcome.Failed(UpdateFailure.INSTALL_FAILED)
        } catch (_: IllegalStateException) {
            return Outcome.Failed(UpdateFailure.INSTALL_FAILED)
        } catch (_: IllegalArgumentException) {
            return Outcome.Failed(UpdateFailure.INSTALL_FAILED)
        } finally {
            appContext.unregisterReceiver(receiver)
            // 没交出去、或者交出去了但没等到结果（取消、出错）: 放弃这个会话。已经有结果的会话系统自己会收掉。
            if (sessionId != NO_SESSION && !(committed && result.isCompleted)) abandon(installer, sessionId)
        }
    }

    private fun writeSession(installer: PackageInstaller, file: File): Int {
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(appContext.packageName)
        params.setSize(file.length())
        params.setInstallReason(PackageManager.INSTALL_REASON_USER)
        val sessionId = installer.createSession(params)
        try {
            installer.openSession(sessionId).use { session ->
                session.openWrite(ENTRY_NAME, 0, file.length()).use { out ->
                    file.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
            }
        } catch (e: IOException) {
            abandon(installer, sessionId)
            throw e
        }
        return sessionId
    }

    /** 打开系统给的确认页面。打不开返回 false。 */
    private fun showConfirmation(context: Context, intent: Intent): Boolean {
        val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java) ?: return false
        return try {
            context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    private fun abandon(installer: PackageInstaller, sessionId: Int) {
        try {
            installer.abandonSession(sessionId)
        } catch (_: SecurityException) {
            // 会话已经不在了（系统已经收掉）。
        }
    }

    private companion object {
        const val ACTION_SUFFIX = ".UPDATE_INSTALL_STATUS"
        const val ENTRY_NAME = "update.apk"
        const val NO_SESSION = -1
    }
}
