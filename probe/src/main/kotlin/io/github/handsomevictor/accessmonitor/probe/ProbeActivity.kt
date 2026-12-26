package io.github.handsomevictor.accessmonitor.probe

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 探针 App 唯一的页面: 一个按钮，点了以后运行全部探针，把结果显示出来。
 *
 * 也可以用命令启动并自动运行（脚本用）:
 * `am start -n <包名>/.ProbeActivity --ez autorun true --es label <名字>`
 */
class ProbeActivity : ComponentActivity() {

    private var output by mutableStateOf("")
    private var running by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val label = safeLabel(intent.getStringExtra(EXTRA_LABEL))
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Column(modifier = Modifier.safeDrawingPadding().padding(16.dp)) {
                        Button(onClick = { runProbes(label) }, enabled = !running) {
                            Text(stringResource(if (running) R.string.probe_running else R.string.probe_run_all))
                        }
                        Text(
                            text = output.ifEmpty { stringResource(R.string.probe_hint) },
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            modifier = Modifier
                                .padding(top = 12.dp)
                                .verticalScroll(rememberScrollState())
                                .horizontalScroll(rememberScrollState()),
                        )
                    }
                }
            }
        }
        // 只在第一次创建时自动运行，旋转屏幕不会重复跑。
        if (savedInstanceState == null && intent.getBooleanExtra(EXTRA_AUTORUN, false)) {
            runProbes(label)
        }
    }

    private fun runProbes(label: String) {
        if (running) return
        running = true
        lifecycleScope.launch {
            // 探针里有批量的系统调用，放到后台线程，不卡界面。
            output = withContext(Dispatchers.IO) {
                try {
                    ProbeRunner(applicationContext).runAll(label)
                } catch (e: Exception) {
                    "${e.javaClass.name}: ${e.message}"
                }
            }
            running = false
        }
    }

    /** 名字会用在文件名里，只留小写字母、数字和短横线。 */
    private fun safeLabel(raw: String?): String {
        val cleaned = raw.orEmpty().lowercase().filter { it in 'a'..'z' || it in '0'..'9' || it == '-' }.take(MAX_LABEL_LENGTH)
        return cleaned.ifEmpty { DEFAULT_LABEL }
    }

    private companion object {
        const val EXTRA_AUTORUN = "autorun"
        const val EXTRA_LABEL = "label"
        const val DEFAULT_LABEL = "manual"
        const val MAX_LABEL_LENGTH = 32
    }
}
