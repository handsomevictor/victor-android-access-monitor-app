package io.github.handsomevictor.accessmonitor.core.update

/**
 * 更新为什么没成。界面给每一种显示一句原因，并提供"在浏览器中打开发布页"的按钮（docs/RELEASE.md）。
 */
enum class UpdateFailure {
    /** 连不上: 没有网络、没有网络权限、超时、连接中断。 */
    NO_NETWORK,

    /** 没填 token，GitHub 说找不到: 仓库是私有的。 */
    TOKEN_NEEDED,

    /** 填了 token，GitHub 不认（过期、被撤销、没有这个仓库的读权限）。 */
    TOKEN_REJECTED,

    /** 请求太多，被 GitHub 暂时限制。 */
    RATE_LIMITED,

    /** GitHub 返回了别的错误（比如 5xx）。 */
    SERVER_ERROR,

    /** 返回的内容读不懂，或者不是一次能用来更新的发布。 */
    BAD_RESPONSE,

    /** 被带到了白名单之外的地址，或者跳转太多次。已中止。 */
    HOST_NOT_ALLOWED,

    /** 下载下来的文件比发布信息里写的大，或者大小对不上。 */
    SIZE_MISMATCH,

    /** 写不进缓存目录（多半是空间不够）。 */
    STORAGE,

    /** 文件的 SHA-256 和 `.sha256` 文件里的不一样。 */
    CHECKSUM_MISMATCH,

    /** 下载下来的不是一个读得懂的安装包。 */
    UNREADABLE_APK,

    /** 安装包的包名不是本 App 的。 */
    WRONG_PACKAGE,

    /** 安装包的版本不比现在装的新，或者和发布信息里写的版本不是同一个。 */
    NOT_NEWER,

    /** 安装包的签名证书和现在装的不一样。 */
    SIGNER_MISMATCH,

    /** 系统拒绝安装。 */
    INSTALL_FAILED,

    /** 用户自己取消了: 取消下载，或者在系统的安装确认框里点了取消。不算出错，界面回到"有新版本"。 */
    CANCELLED,
}

/** 一次 HTTP 请求的结果按状态码归类。 */
object HttpStatus {

    private const val OK = 200
    private const val UNAUTHORIZED = 401
    private const val FORBIDDEN = 403
    private const val NOT_FOUND = 404
    private const val TOO_MANY = 429

    /**
     * 状态码对应哪一种失败。成功（200）返回 null。跳转（3xx）不在这里处理，见 [Redirects]。
     *
     * @param hasToken 这次请求带没带 token。
     * @param rateLimitRemaining 响应头 `x-ratelimit-remaining` 的值，没有就是 null。
     */
    fun failure(status: Int, hasToken: Boolean, rateLimitRemaining: Long?): UpdateFailure? = when {
        status == OK -> null
        status == TOO_MANY -> UpdateFailure.RATE_LIMITED
        // GitHub 用 403 表示"次数用完了"，这时剩余次数是 0。
        status == FORBIDDEN && rateLimitRemaining == 0L -> UpdateFailure.RATE_LIMITED
        status == UNAUTHORIZED || status == FORBIDDEN -> if (hasToken) UpdateFailure.TOKEN_REJECTED else UpdateFailure.TOKEN_NEEDED
        // 404 有两种可能，从响应里分不开，界面的提示里两种都会提到:
        // - 没带 token: 仓库是私有的；或者仓库公开但还没有任何发布。
        // - 带了 token: token 对这个仓库没有读权限；或者还没有任何发布。
        status == NOT_FOUND -> if (hasToken) UpdateFailure.TOKEN_REJECTED else UpdateFailure.TOKEN_NEEDED
        else -> UpdateFailure.SERVER_ERROR
    }
}
