package io.github.handsomevictor.accessmonitor.probe

import android.net.VpnService
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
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
 * 探针 App 唯一的页面: 两个按钮，一个运行全部只读探针，一个运行 VPN 探针，把结果显示出来。
 *
 * 也可以用命令启动并自动运行（脚本用）:
 * - 只读探针: `am start -n <包名>/.ProbeActivity --ez autorun true --es label <名字>`
 * - VPN 探针: `am start -n <包名>/.ProbeActivity --es vpn <模式> --es dns <none|system> --es label <名字> --ei hold <秒>`
 *   模式见 [VpnProbeConfig]。按钮运行的是"只有探针自己的流量进 VPN"的那一种。
 * - 只当客户端: `am start -n <包名>/.ProbeActivity --ez client true --es label <名字>`
 *   不建 VPN，只解析一次测试主机的域名、对它发一个 HTTPS 的 HEAD（见 [ClientProbe]）。
 * - 套接字动作: `am start -n <包名>/.ProbeActivity --es socket <动作> --ei port <端口> --es label <名字>`，
 *   另可带 `--es end <reset|close>`、`--ei hold <秒>`、`--es ask <flood|flood-reset>`、`--el bytes <字节数>`、`--ei count <个数>`。
 *   不建 VPN，按指定的方式用一条连接，另一头也是探针自己（见 [SocketProbe]）。只在模拟器上做抓包的端到端检查时有意义。
 */
class ProbeActivity : ComponentActivity() {

    private var output by mutableStateOf("")
    private var running by mutableStateOf(false)

    // 正在等系统的 VPN 授权对话框时，记着要跑的是哪一次。
    private var pendingVpn: VpnProbeConfig? = null

    private val vpnConsent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val config = pendingVpn
        pendingVpn = null
        if (config != null) {
            if (result.resultCode == RESULT_OK) {
                startService(config.toIntent(this))
            } else {
                lifecycleScope.launch(Dispatchers.IO) { VpnProbeService.publishRefusal(applicationContext, config, "consent denied") }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val label = safeLabel(intent.getStringExtra(EXTRA_LABEL))
        val vpnMode = intent.getStringExtra(VpnProbeConfig.EXTRA_MODE)
        val vpnDns = intent.getStringExtra(VpnProbeConfig.EXTRA_DNS)
        val socketMode = intent.getStringExtra(EXTRA_SOCKET)
        // 按钮永远只跑"只有探针自己的流量进 VPN"的那一种；别的模式只能由启动参数指定。
        val buttonVpnConfig = VpnProbeConfig.of(VpnProbeConfig.MODE_ONLY_SELF, vpnDns, label, holdSeconds = 0)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Column(modifier = Modifier.safeDrawingPadding().padding(16.dp)) {
                        Button(onClick = { runProbes(label) }, enabled = !running) {
                            Text(stringResource(if (running) R.string.probe_running else R.string.probe_run_all))
                        }
                        Button(onClick = { runVpnProbe(buttonVpnConfig) }, enabled = !running) {
                            Text(stringResource(if (running) R.string.probe_running else R.string.probe_run_vpn))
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
        // VPN 探针在服务里运行，结果从这里收。
        lifecycleScope.launch {
            VpnProbeService.results.collect { text ->
                if (text != null) {
                    output = text
                    running = false
                }
            }
        }
        // 只在第一次创建时自动运行，旋转屏幕不会重复跑。
        if (savedInstanceState == null) {
            if (vpnMode != null) {
                runVpnProbe(VpnProbeConfig.of(vpnMode, vpnDns, label, intent.getIntExtra(VpnProbeConfig.EXTRA_HOLD, 0)))
            } else if (intent.getBooleanExtra(EXTRA_CLIENT, false)) {
                runClient(label)
            } else if (socketMode != null) {
                runSocket(
                    label,
                    SocketProbe.Plan.of(
                        mode = socketMode,
                        port = intent.getIntExtra(EXTRA_PORT, 0),
                        end = intent.getStringExtra(EXTRA_END),
                        holdSeconds = intent.getIntExtra(VpnProbeConfig.EXTRA_HOLD, 0),
                        ask = intent.getStringExtra(EXTRA_ASK),
                        bytes = intent.getLongExtra(EXTRA_BYTES, 1),
                        count = intent.getIntExtra(EXTRA_COUNT, 1),
                    ),
                )
            } else if (intent.getBooleanExtra(EXTRA_AUTORUN, false)) {
                runProbes(label)
            }
        }
    }

    /**
     * 运行 VPN 探针。系统还没有授权这个 App 建 VPN 时，先弹系统的授权对话框，点了同意才开始；
     * 点了取消就只写一份"拒绝"的结果。
     */
    private fun runVpnProbe(config: VpnProbeConfig) {
        if (running) return
        running = true
        VpnProbeService.results.value = null
        val consent = VpnService.prepare(this)
        if (consent == null) {
            startService(config.toIntent(this))
        } else {
            pendingVpn = config
            vpnConsent.launch(consent)
        }
    }

    /** 只当客户端: 解析一次域名、发一个 HEAD。联网放到后台线程。 */
    private fun runClient(label: String) {
        if (running) return
        running = true
        lifecycleScope.launch {
            output = withContext(Dispatchers.IO) {
                try {
                    ClientProbe.run(applicationContext, label)
                } catch (e: Exception) {
                    "${e.javaClass.name}: ${e.message}"
                }
            }
            running = false
        }
    }

    /** 套接字动作: 联网和等待都在后台线程上。 */
    private fun runSocket(label: String, plan: SocketProbe.Plan) {
        if (running) return
        running = true
        lifecycleScope.launch {
            output = withContext(Dispatchers.IO) {
                try {
                    SocketProbe.run(applicationContext, label, plan)
                } catch (e: Exception) {
                    "${e.javaClass.name}: ${e.message}"
                }
            }
            running = false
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
        const val EXTRA_CLIENT = "client"
        const val EXTRA_SOCKET = "socket"
        const val EXTRA_PORT = "port"
        const val EXTRA_END = "end"
        const val EXTRA_ASK = "ask"
        const val EXTRA_BYTES = "bytes"
        const val EXTRA_COUNT = "count"
        const val EXTRA_LABEL = "label"
        const val DEFAULT_LABEL = "manual"
        const val MAX_LABEL_LENGTH = 48
    }
}
