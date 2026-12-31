package app.freeferry

import android.Manifest.permission.POST_NOTIFICATIONS
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import app.freeferry.core.AndroidFerry
import app.freeferry.core.FerryState
import app.freeferry.core.ImportRequest
import app.freeferry.core.PhoneReceiver
import app.freeferry.core.importRequest
import app.freeferry.kernel.Kernel
import app.freeferry.res.Res
import app.freeferry.ui.AppEntry
import app.freeferry.ui.AppShelf
import app.freeferry.ui.Host
import app.freeferry.ui.PhoneDesk
import app.freeferry.ui.WithFonts
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** 手机版和电视版共用的部分：系统授权、应用清单、从别处送进来的链接。 */
abstract class FerryActivity(private val tv: Boolean) : ComponentActivity() {
    private var host: Host? = null
    private var waiting: ImportRequest? = null
    /** 没同意也交给后端，由它说「未获得系统授权」。 */
    private val permission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { AndroidFerry.open() }

    /** 通知栏要显示速度和断开按钮，系统得先问一次。不给也照样连。 */
    private val notice = registerForActivityResult(ActivityResultContracts.RequestPermission()) { connect() }

    protected open val scan: (suspend () -> String?)? = null
    protected open val pickFile: (suspend () -> String?)? = null

    @Composable
    protected abstract fun Screen(host: Host)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) take(intent)
        lifecycleScope.launch {
            AndroidFerry.init(this@FerryActivity).join()
            val version = checkNotNull(packageManager.getPackageInfo(packageName, 0).versionName)
            val kernel = withContext(Dispatchers.IO) { Kernel.version() }
            val made = Host(AndroidFerry, version, { kernel }, ::toggle, ::paste, scan, pickFile, shelf, if (tv) desk else null)
            made.request = waiting
            host = made
            setContent { WithFonts { Screen(made) } }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        take(intent)
    }

    private fun take(intent: Intent) {
        val text = when (intent.action) {
            Intent.ACTION_VIEW -> intent.dataString
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)?.trim()
            else -> null
        } ?: return
        // 认不出的也照样弹出来，点了添加再告诉用户哪里不对
        (importRequest(text) ?: ImportRequest(text, null)).let { waiting = it; host?.request = it }
    }

    private fun toggle() = when (AndroidFerry.state.value) {
        FerryState.Closed, is FerryState.Broken ->
            if (!tv && Build.VERSION.SDK_INT >= 33 && checkSelfPermission(POST_NOTIFICATIONS) != PERMISSION_GRANTED) notice.launch(POST_NOTIFICATIONS) else connect()
        else -> AndroidFerry.close()
    }

    /** 有的电视盒子没带授权界面，打开会直接抛错。 */
    private fun connect() {
        val ask = runCatching { AndroidFerry.prepareIntent(this)?.let(permission::launch) }
        if (ask.getOrNull() == null) AndroidFerry.open()
    }

    private suspend fun paste(): String? = getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()

    private val shelf = object : AppShelf {
        private val side by lazy { (56 * resources.displayMetrics.density).roundToInt() }
        override suspend fun list() = AndroidFerry.apps().map { AppEntry(it.packageName, it.name, it.system) }
        override suspend fun icon(id: String): ImageBitmap? = withContext(Dispatchers.IO) { runCatching { packageManager.getApplicationIcon(id).toBitmap(side, side).asImageBitmap() }.getOrNull() }
    }

    private val desk = object : PhoneDesk {
        private val receiver by lazy { PhoneReceiver(this@FerryActivity) }
        override suspend fun open(ended: () -> Unit, receive: suspend (String) -> String?): PhoneDesk.Code? {
            val page = Res.readBytes("files/phone.html").decodeToString()
            val code = withContext(Dispatchers.IO) { receiver.open(page, ended = ended, receive = receive) }?.qr ?: return null
            return PhoneDesk.Code(code.size) { x, y -> code[y][x] }
        }
        override fun close() = receiver.close()
    }
}
