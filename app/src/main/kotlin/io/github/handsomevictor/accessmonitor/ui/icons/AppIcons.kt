package io.github.handsomevictor.accessmonitor.ui.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * App 里用到的图标。自己画的线条图标（24dp 画布，1.75 的线宽，圆头）。
 *
 * 没有引入图标库: 用到的图标只有十几个，自己画可以少一个依赖，风格也统一。
 * 颜色由使用的地方决定（`Icon` 会给它上色），这里的黑色只是占位。
 */
object AppIcons {

    val Overview: ImageVector by lazy {
        icon("Overview") {
            line {
                moveTo(4f, 11f); lineTo(12f, 4f); lineTo(20f, 11f)
                moveTo(6f, 9.5f); lineTo(6f, 19.5f); lineTo(18f, 19.5f); lineTo(18f, 9.5f)
                moveTo(10f, 19.5f); lineTo(10f, 14f); lineTo(14f, 14f); lineTo(14f, 19.5f)
            }
        }
    }

    val Apps: ImageVector by lazy {
        icon("Apps") {
            line {
                roundRect(4f, 4f, 6.5f, 6.5f, 1.5f)
                roundRect(13.5f, 4f, 6.5f, 6.5f, 1.5f)
                roundRect(4f, 13.5f, 6.5f, 6.5f, 1.5f)
                roundRect(13.5f, 13.5f, 6.5f, 6.5f, 1.5f)
            }
        }
    }

    val Feed: ImageVector by lazy {
        icon("Feed") {
            line { moveTo(3f, 12f); lineTo(7f, 12f); lineTo(10f, 5f); lineTo(14f, 19f); lineTo(17f, 12f); lineTo(21f, 12f) }
        }
    }

    val Capture: ImageVector by lazy {
        icon("Capture") {
            line {
                moveTo(8f, 20f); lineTo(8f, 5f)
                moveTo(4.5f, 8.5f); lineTo(8f, 5f); lineTo(11.5f, 8.5f)
                moveTo(16f, 4f); lineTo(16f, 19f)
                moveTo(12.5f, 15.5f); lineTo(16f, 19f); lineTo(19.5f, 15.5f)
            }
        }
    }

    /** 齿轮: 八个齿的外圈，中间一个圆孔。"设置"在各处都是这个形状，不用猜。 */
    val Settings: ImageVector by lazy {
        icon("Settings") {
            line {
                gear(cx = 12f, cy = 12f, outer = 9.25f, inner = 7.1f, teeth = 8)
                circle(12f, 12f, 3f)
            }
        }
    }

    /** 返回箭头。从右往左书写的语言里自动翻转。 */
    val Back: ImageVector by lazy {
        icon("Back", autoMirror = true) {
            line { moveTo(20f, 12f); lineTo(4f, 12f); moveTo(10f, 6f); lineTo(4f, 12f); lineTo(10f, 18f) }
        }
    }

    val ChevronRight: ImageVector by lazy {
        icon("ChevronRight", autoMirror = true) {
            line { moveTo(9f, 6f); lineTo(15f, 12f); lineTo(9f, 18f) }
        }
    }

    /** 严重程度"高": 八边形里一个感叹号。四个严重程度的形状各不相同，不只靠颜色区分。 */
    val SeverityHigh: ImageVector by lazy {
        icon("SeverityHigh") {
            line {
                moveTo(8.3f, 3f); lineTo(15.7f, 3f); lineTo(21f, 8.3f); lineTo(21f, 15.7f)
                lineTo(15.7f, 21f); lineTo(8.3f, 21f); lineTo(3f, 15.7f); lineTo(3f, 8.3f); close()
                moveTo(12f, 7.5f); lineTo(12f, 13f)
                dot(12f, 16.5f)
            }
        }
    }

    /** 严重程度"中": 三角形里一个感叹号。 */
    val SeverityMedium: ImageVector by lazy {
        icon("SeverityMedium") {
            line {
                moveTo(12f, 3.5f); lineTo(21.5f, 20f); lineTo(2.5f, 20f); close()
                moveTo(12f, 10f); lineTo(12f, 14.5f)
                dot(12f, 17.3f)
            }
        }
    }

    /** 严重程度"低": 圆圈里一个 i。 */
    val SeverityLow: ImageVector by lazy {
        icon("SeverityLow") {
            line {
                circle(12f, 12f, 9f)
                dot(12f, 8f)
                moveTo(12f, 11.5f); lineTo(12f, 16.5f)
            }
        }
    }

    /** 严重程度"信息": 圆角方块里一个 i。 */
    val SeverityInfo: ImageVector by lazy {
        icon("SeverityInfo") {
            line {
                roundRect(3.5f, 3.5f, 17f, 17f, 4f)
                dot(12f, 8f)
                moveTo(12f, 11.5f); lineTo(12f, 16.5f)
            }
        }
    }

    val Search: ImageVector by lazy {
        icon("Search") {
            line { circle(10.5f, 10.5f, 6.5f); moveTo(15.5f, 15.5f); lineTo(20.5f, 20.5f) }
        }
    }

    val Close: ImageVector by lazy {
        icon("Close") {
            line { moveTo(6f, 6f); lineTo(18f, 18f); moveTo(18f, 6f); lineTo(6f, 18f) }
        }
    }

    /** 垃圾桶: 删除。 */
    val Delete: ImageVector by lazy {
        icon("Delete") {
            line {
                moveTo(4.5f, 7f); lineTo(19.5f, 7f)
                moveTo(9.5f, 7f); lineTo(9.5f, 4.5f); lineTo(14.5f, 4.5f); lineTo(14.5f, 7f)
                moveTo(6.5f, 7f); lineTo(7.5f, 19.5f); lineTo(16.5f, 19.5f); lineTo(17.5f, 7f)
                moveTo(10.5f, 10.5f); lineTo(10.5f, 16f)
                moveTo(13.5f, 10.5f); lineTo(13.5f, 16f)
            }
        }
    }

    val Sort: ImageVector by lazy {
        icon("Sort") {
            line { moveTo(4f, 7f); lineTo(20f, 7f); moveTo(4f, 12f); lineTo(15f, 12f); moveTo(4f, 17f); lineTo(10f, 17f) }
        }
    }

    val Check: ImageVector by lazy {
        icon("Check") {
            line { moveTo(5f, 12.5f); lineTo(10f, 17.5f); lineTo(19f, 7f) }
        }
    }

    val Copy: ImageVector by lazy {
        icon("Copy") {
            line {
                roundRect(8.5f, 8.5f, 11.5f, 11.5f, 2f)
                moveTo(15.5f, 4.5f); lineTo(6.5f, 4.5f); arcTo(2f, 2f, 0f, false, false, 4.5f, 6.5f); lineTo(4.5f, 15.5f)
            }
        }
    }

    /** 跳到本 App 之外（系统设置）。 */
    val OpenExternal: ImageVector by lazy {
        icon("OpenExternal", autoMirror = true) {
            line {
                moveTo(14f, 4.5f); lineTo(19.5f, 4.5f); lineTo(19.5f, 10f)
                moveTo(19.5f, 4.5f); lineTo(11f, 13f)
                moveTo(10f, 6.5f); lineTo(6.5f, 6.5f); lineTo(6.5f, 17.5f); lineTo(17.5f, 17.5f); lineTo(17.5f, 14f)
            }
        }
    }

    /** 转一圈的箭头: 再检查一次。 */
    val Refresh: ImageVector by lazy {
        icon("Refresh") {
            line {
                moveTo(19.2f, 14.6f)
                arcTo(7.65f, 7.65f, 0f, true, true, 17.4f, 6.6f)
                lineTo(21.3f, 10.3f)
                moveTo(21.3f, 5.2f); lineTo(21.3f, 10.3f); lineTo(16.2f, 10.3f)
            }
        }
    }

    val ExpandMore: ImageVector by lazy {
        icon("ExpandMore") {
            line { moveTo(6f, 9f); lineTo(12f, 15f); lineTo(18f, 9f) }
        }
    }

    /** 放大镜里一个加号。 */
    val ZoomIn: ImageVector by lazy {
        icon("ZoomIn") {
            line {
                circle(10.5f, 10.5f, 6.5f)
                moveTo(15.2f, 15.2f); lineTo(20f, 20f)
                moveTo(7.5f, 10.5f); lineTo(13.5f, 10.5f)
                moveTo(10.5f, 7.5f); lineTo(10.5f, 13.5f)
            }
        }
    }

    /** 放大镜里一个减号。 */
    val ZoomOut: ImageVector by lazy {
        icon("ZoomOut") {
            line {
                circle(10.5f, 10.5f, 6.5f)
                moveTo(15.2f, 15.2f); lineTo(20f, 20f)
                moveTo(7.5f, 10.5f); lineTo(13.5f, 10.5f)
            }
        }
    }

    private fun icon(name: String, autoMirror: Boolean = false, block: ImageVector.Builder.() -> Unit): ImageVector =
        ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
            autoMirror = autoMirror,
        ).apply(block).build()

    private fun ImageVector.Builder.line(shape: PathBuilder.() -> Unit) {
        path(
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.75f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            pathBuilder = shape,
        )
    }

    private fun PathBuilder.roundRect(x: Float, y: Float, w: Float, h: Float, r: Float) {
        moveTo(x + r, y)
        lineTo(x + w - r, y)
        arcTo(r, r, 0f, false, true, x + w, y + r)
        lineTo(x + w, y + h - r)
        arcTo(r, r, 0f, false, true, x + w - r, y + h)
        lineTo(x + r, y + h)
        arcTo(r, r, 0f, false, true, x, y + h - r)
        lineTo(x, y + r)
        arcTo(r, r, 0f, false, true, x + r, y)
        close()
    }

    /** 一个点: 长度几乎为零的线，靠圆头画成圆点。 */
    /**
     * 齿轮的外圈。每个齿占一圈的 1/[teeth]: 齿顶在 [outer] 上，齿根在 [inner] 上，中间用斜边连起来。
     * 第一个齿朝正上方。
     */
    private fun PathBuilder.gear(cx: Float, cy: Float, outer: Float, inner: Float, teeth: Int) {
        val step = 2 * PI / teeth
        fun point(radius: Float, angle: Double, first: Boolean) {
            val x = cx + (radius * cos(angle)).toFloat()
            val y = cy + (radius * sin(angle)).toFloat()
            if (first) moveTo(x, y) else lineTo(x, y)
        }
        for (tooth in 0 until teeth) {
            val center = tooth * step - PI / 2
            point(outer, center - GEAR_TIP * step, first = tooth == 0)
            point(outer, center + GEAR_TIP * step, first = false)
            point(inner, center + GEAR_ROOT * step, first = false)
            point(inner, center + (1 - GEAR_ROOT) * step, first = false)
        }
        close()
    }

    /** 齿顶的半宽、齿根从哪里开始，都按一个齿所占角度的比例算。 */
    private const val GEAR_TIP = 0.17
    private const val GEAR_ROOT = 0.3

    private fun PathBuilder.dot(x: Float, y: Float) {
        moveTo(x, y)
        lineTo(x + 0.01f, y)
    }

    private fun PathBuilder.circle(cx: Float, cy: Float, r: Float) {
        moveTo(cx - r, cy)
        arcTo(r, r, 0f, true, true, cx + r, cy)
        arcTo(r, r, 0f, true, true, cx - r, cy)
        close()
    }
}
