package app.freeferry.phone

import android.Manifest.permission.CAMERA
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.view.PreviewView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import app.freeferry.ui.WithFonts
import app.freeferry.ui.touch.ScanScreen
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import java.util.concurrent.Executors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 扫二维码，画面只在本机认，不存也不传。 */
class ScanActivity : ComponentActivity() {
    class Contract : ActivityResultContract<Unit, String?>() {
        override fun createIntent(context: Context, input: Unit) = Intent(context, ScanActivity::class.java)
        override fun parseResult(resultCode: Int, intent: Intent?) = intent?.getStringExtra(TEXT)
    }

    private val worker = Executors.newSingleThreadExecutor()
    private val reader = MultiFormatReader().apply { setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE), DecodeHintType.TRY_HARDER to true)) }
    private val view by lazy { PreviewView(this) }
    private var note by mutableStateOf("将二维码放入框内")
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) start() else note = "未获得相机权限，可从相册选取" }
    private val album = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { if (it != null) read(it) }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        setContent {
            WithFonts {
                ScanScreen(note, ::finish, { album.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) { modifier -> AndroidView({ view }, modifier) }
            }
        }
        permission.launch(CAMERA)
    }

    override fun onDestroy() {
        worker.shutdown()
        super.onDestroy()
    }

    private fun start() {
        lifecycleScope.launch {
            val preview = Preview.Builder().build().apply { surfaceProvider = view.surfaceProvider }
            val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
            analysis.setAnalyzer(worker) { image -> image.use { decode(it.luminance()) }?.let(::done) }
            try {
                ProcessCameraProvider.awaitInstance(this@ScanActivity).run { unbindAll(); bindToLifecycle(this@ScanActivity, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis) }
            } catch (_: Exception) { note = "相机打不开，可从相册选取" }
        }
    }

    private fun read(uri: Uri) {
        lifecycleScope.launch {
            val text = withContext(Dispatchers.Default) { runCatching { decode(pixels(uri)) }.getOrNull() }
            if (text != null) done(text) else note = "图片里没有找到二维码"
        }
    }

    @Suppress("DEPRECATION")
    private fun pixels(uri: Uri): LuminanceSource {
        val bitmap = if (android.os.Build.VERSION.SDK_INT >= 28) ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, uri)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val longest = maxOf(info.size.width, info.size.height)
            if (longest > 2000) decoder.setTargetSize(info.size.width * 2000 / longest, info.size.height * 2000 / longest)
        } else MediaStore.Images.Media.getBitmap(contentResolver, uri)
        val all = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(all, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return RGBLuminanceSource(bitmap.width, bitmap.height, all)
    }

    private fun ImageProxy.luminance(): LuminanceSource = planes[0].run {
        val bytes = ByteArray(buffer.remaining()).also(buffer::get)
        PlanarYUVLuminanceSource(bytes, rowStride, height, 0, 0, width, height, false)
    }

    /** 有的码是深底浅字，反过来再认一次。 */
    private fun decode(source: LuminanceSource): String? = listOf(source, source.invert()).firstNotNullOfOrNull {
        try { reader.decodeWithState(BinaryBitmap(HybridBinarizer(it))).text } catch (_: Exception) { null } finally { reader.reset() }
    }

    private fun done(text: String) = runOnUiThread {
        if (isFinishing) return@runOnUiThread
        setResult(RESULT_OK, Intent().putExtra(TEXT, text)); finish()
    }
}

private const val TEXT = "text"
