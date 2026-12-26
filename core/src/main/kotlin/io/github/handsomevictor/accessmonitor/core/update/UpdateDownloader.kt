package io.github.handsomevictor.accessmonitor.core.update

import java.io.File
import java.io.IOException

/**
 * 把一次发布的安装包下载下来并校验（docs/RELEASE.md"应用内更新"的第 4、5 步）。会阻塞，调用方放到后台线程上。
 *
 * - 文件放在 [dir] 里，名字是固定的（[FILE_NAME]），不用网络上给的文件名。
 * - 校验全部通过才返回文件。任何一步没过，下载到一半的文件都会删掉。
 *
 * @param dir App 缓存目录下专门放更新包的子目录。这个目录里的东西随时可以整个删掉。
 * @param inspect 读出一个安装包文件的包名、版本、签名证书；读不懂返回 null。真的实现在 `:data`。
 */
class UpdateDownloader(
    private val client: UpdateClient,
    private val dir: File,
    private val inspect: (File) -> ApkFacts?,
) {

    /**
     * @param installed 现在装着的本 App。
     * @param keepGoing 返回 false 就停（用户取消）。
     * @param onProgress 已经下载了多少字节（总数是 `release.apk.size`）。
     */
    fun fetch(release: Release, installed: ApkFacts, keepGoing: () -> Boolean, onProgress: (Long) -> Unit): Outcome<File> {
        clear()
        val file = File(dir, FILE_NAME)
        val result = fetchInto(file, release, installed, keepGoing, onProgress)
        if (result is Outcome.Failed) clear()
        return result
    }

    /** 删掉下载下来的东西。装完、失败、取消以后都调它；下次打开更新页时也调一次，清掉上次没来得及删的。 */
    fun clear() {
        dir.listFiles()?.forEach { val _ = it.delete() }
    }

    private fun fetchInto(file: File, release: Release, installed: ApkFacts, keepGoing: () -> Boolean, onProgress: (Long) -> Unit): Outcome<File> {
        // 先拿校验值（很小）。拿不到就不下载安装包。
        val expected = when (val checksum = client.checksum(release.checksum)) {
            is Outcome.Ok -> checksum.value
            is Outcome.Failed -> return checksum
        }
        if (!keepGoing()) return Outcome.Failed(UpdateFailure.CANCELLED)
        val downloaded = try {
            if (!dir.isDirectory && !dir.mkdirs()) return Outcome.Failed(UpdateFailure.STORAGE)
            file.outputStream().use { sink -> client.download(release.apk, sink, keepGoing, onProgress) }
        } catch (_: IOException) {
            Outcome.Failed(UpdateFailure.STORAGE)
        }
        if (downloaded is Outcome.Failed) return downloaded

        val matches = try {
            file.inputStream().use { Checksum.verify(it, expected) }
        } catch (_: IOException) {
            return Outcome.Failed(UpdateFailure.STORAGE)
        }
        if (!matches) return Outcome.Failed(UpdateFailure.CHECKSUM_MISMATCH)

        val problem = UpdateVerifier.problem(inspect(file), installed, release.version)
        return if (problem == null) Outcome.Ok(file) else Outcome.Failed(problem)
    }

    companion object {
        const val FILE_NAME: String = "update.apk"
    }
}
