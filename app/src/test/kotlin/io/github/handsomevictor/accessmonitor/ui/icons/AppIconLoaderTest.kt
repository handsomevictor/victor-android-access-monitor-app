package io.github.handsomevictor.accessmonitor.ui.icons

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import coil3.decode.DataSource
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.size.Dimension
import coil3.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** App 图标加载器: 按要的大小取图，同一个 App 同一个版本只取一次，App 不在了算加载失败。 */
@RunWith(AndroidJUnit4::class)
class AppIconLoaderTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private val installed = "com.example.app"
    private val loader = appIconLoader(context, coroutineContext = Dispatchers.Unconfined)

    @Before
    fun giveTheAppAnIcon() {
        // 模拟的系统里 App 没有图标，要先登记一个，不然一律报"找不到这个 App"。
        shadowOf(context.packageManager).setApplicationIcon(installed, ColorDrawable(Color.RED))
    }

    private fun load(packageName: String, version: Long, side: Int) = runBlocking {
        loader.execute(ImageRequest.Builder(context).data(AppIconKey(packageName, version)).size(side, side).build())
    }

    @Test
    fun `图标按要的大小取`() {
        val loaded = load(installed, version = 1, side = 96)
        if (loaded is ErrorResult) throw AssertionError("加载失败", loaded.throwable)
        val result = loaded as SuccessResult
        val bitmap = result.image.toBitmap()
        assertEquals(96 to 96, bitmap.width to bitmap.height)
        assertEquals("画出来的就是系统给的那个图标", Color.RED, bitmap.getPixel(48, 48))
        assertEquals("第一次是真的去系统取的", DataSource.DISK, result.dataSource)
    }

    @Test
    fun `同一个 App 同一个版本第二次从内存缓存拿，版本变了重新取`() {
        load(installed, version = 1, side = 96)
        assertEquals(DataSource.MEMORY_CACHE, (load(installed, version = 1, side = 96) as SuccessResult).dataSource)
        assertEquals(DataSource.DISK, (load(installed, version = 2, side = 96) as SuccessResult).dataSource)
    }

    @Test
    fun `App 不在了算加载失败，不崩溃`() {
        val result = load("com.example.not.installed", version = 1, side = 96)
        assertTrue(result.toString(), result is ErrorResult)
        assertTrue((result as ErrorResult).throwable is PackageManager.NameNotFoundException)
    }

    @Test
    fun `边长有上下限，没说多大时用默认值`() {
        assertEquals(AppIconFetcher.DEFAULT_SIDE_PX, AppIconFetcher.sidePx(Dimension.Undefined))
        assertEquals(96, AppIconFetcher.sidePx(Dimension.Pixels(96)))
        assertEquals(AppIconFetcher.MAX_SIDE_PX, AppIconFetcher.sidePx(Dimension.Pixels(4000)))
    }

    @Test
    fun `缓存的键含包名和版本`() {
        val keyer = AppIconKeyer()
        val options = coil3.request.Options(context)
        assertEquals("appicon:com.example.app:7", keyer.key(AppIconKey("com.example.app", 7), options))
    }
}
