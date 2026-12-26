package io.github.handsomevictor.accessmonitor.ui.icons

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.core.graphics.drawable.toBitmap
import coil3.ImageLoader
import coil3.asImage
import coil3.compose.AsyncImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.key.Keyer
import coil3.memory.MemoryCache
import coil3.request.Options
import coil3.size.Dimension
import kotlin.coroutines.CoroutineContext

/**
 * 要加载哪个 App 的图标。
 *
 * [version] 只用来区分缓存: App 更新后版本号变了，图标会重新取一次。
 */
data class AppIconKey(val packageName: String, val version: Long)

/**
 * 从系统取一个 App 的图标，画成显示所需大小的位图。
 *
 * 只读（`PackageManager.getApplicationIcon`）。由图片加载器在后台线程调用，不在主线程，也不在列表项里直接调系统。
 */
internal class AppIconFetcher(
    private val packages: PackageManager,
    private val key: AppIconKey,
    private val options: Options,
) : Fetcher {

    override suspend fun fetch(): FetchResult {
        // App 不在了（刚被卸载）会抛 NameNotFoundException: 交给加载器当成"加载失败"，界面显示占位块。
        val drawable = packages.getApplicationIcon(key.packageName)
        val side = sidePx(options.size.width)
        val bitmap = drawable.toBitmap(side, side, Bitmap.Config.ARGB_8888)
        return ImageFetchResult(image = bitmap.asImage(), isSampled = true, dataSource = DataSource.DISK)
    }

    class Factory(private val packages: PackageManager) : Fetcher.Factory<AppIconKey> {
        override fun create(data: AppIconKey, options: Options, imageLoader: ImageLoader): Fetcher =
            AppIconFetcher(packages, data, options)
    }

    companion object {
        /** 没说要多大时用的边长（像素）。 */
        const val DEFAULT_SIDE_PX: Int = 144

        /** 最大边长（像素）。再大只是白占内存。 */
        const val MAX_SIDE_PX: Int = 512

        fun sidePx(wanted: Dimension): Int =
            ((wanted as? Dimension.Pixels)?.px ?: DEFAULT_SIDE_PX).coerceIn(1, MAX_SIDE_PX)
    }
}

internal class AppIconKeyer : Keyer<AppIconKey> {
    override fun key(data: AppIconKey, options: Options): String = "appicon:${data.packageName}:${data.version}"
}

/**
 * App 图标的加载器: 按显示尺寸取图，放进内存缓存（最多占可用内存的十分之一）。
 *
 * 没有磁盘缓存（图标本来就在手机上），没有联网（没有引入 Coil 的联网模块）。
 *
 * @param coroutineContext 测试里传进来，让加载在当前线程上跑完。平时不传。
 */
fun appIconLoader(context: Context, coroutineContext: CoroutineContext? = null): ImageLoader =
    ImageLoader.Builder(context)
        .components {
            add(AppIconKeyer())
            add(AppIconFetcher.Factory(context.packageManager))
        }
        .memoryCache { MemoryCache.Builder().maxSizePercent(context, 0.10).build() }
        .diskCache(null)
        .apply { if (coroutineContext != null) coroutineContext(coroutineContext) }
        .build()

/** 页面从这里拿图标加载器。没有提供时（截图测试、预览）只画占位块。 */
val LocalAppIconLoader = staticCompositionLocalOf<ImageLoader?> { null }

/**
 * 一个 App 的图标。大小由 [modifier] 决定，图标按这个大小取。
 *
 * 加载之前、加载失败时画一个中性色的圆角方块。图标是装饰，读屏时不读（旁边有名称）。
 */
@Composable
fun AppIconImage(packageName: String, version: Long, modifier: Modifier = Modifier) {
    val color = MaterialTheme.colorScheme.surfaceContainerHighest
    val placeholder = remember(color) { IconPlaceholder(color) }
    val loader = LocalAppIconLoader.current
    if (loader == null) {
        Image(painter = placeholder, contentDescription = null, modifier = modifier)
    } else {
        AsyncImage(
            model = AppIconKey(packageName, version),
            contentDescription = null,
            imageLoader = loader,
            modifier = modifier,
            placeholder = placeholder,
            error = placeholder,
            fallback = placeholder,
        )
    }
}

private class IconPlaceholder(private val color: Color) : Painter() {
    override val intrinsicSize: Size get() = Size.Unspecified

    override fun DrawScope.onDraw() {
        val radius = size.minDimension * 0.25f
        drawRoundRect(color = color, cornerRadius = CornerRadius(radius, radius))
    }
}
