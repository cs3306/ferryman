package app.freeferry.phone

import android.net.Uri
import androidx.activity.result.ActivityResultCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import app.freeferry.FerryActivity
import app.freeferry.ui.Host
import app.freeferry.ui.touch.TouchApp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MainActivity : FerryActivity(tv = false) {
    /** 打开另一个界面，等它给回结果。 */
    private class Answer<T> : ActivityResultCallback<T?> {
        private var waiting: CompletableDeferred<T?>? = null
        override fun onActivityResult(result: T?) { waiting?.complete(result); waiting = null }
        suspend fun after(launch: () -> Unit): T? {
            waiting?.complete(null)
            return CompletableDeferred<T?>().also { waiting = it; launch() }.await()
        }
    }

    private val code = Answer<String>()
    private val file = Answer<Uri>()
    private val scanner = registerForActivityResult(ScanActivity.Contract(), code)
    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument(), file)

    override val scan = suspend { code.after { scanner.launch(Unit) } }

    /** 有的文件管理器把 yaml 认成别的类型，所以不挑类型，内容由后端去认。 */
    override val pickFile = suspend { file.after { picker.launch(arrayOf("*/*")) }?.let { read(it) } }

    private suspend fun read(uri: Uri) = withContext(Dispatchers.IO) {
        runCatching {
            contentResolver.openInputStream(uri)?.use { input ->
                // 多读一点就行，超没超由后端判断
                val bytes = ByteArray(LIMIT)
                var size = 0
                while (size < LIMIT) { val n = input.read(bytes, size, LIMIT - size); if (n < 0) break; size += n }
                String(bytes, 0, size)
            }
        }.getOrNull()
    }

    @Composable
    override fun Screen(host: Host) = TouchApp(host)
}

private const val LIMIT = 17 shl 20
