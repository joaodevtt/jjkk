package com.aura.escritoria

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var secureStorage: SecureStorage
    private lateinit var nvidiaClient: NvidiaApiClient
    private val executor = Executors.newCachedThreadPool()

    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null
    private var pendingSaveBytes: ByteArray? = null
    private var pendingSaveName: String? = null

    private val pdfBoxLock = Any()
    @Volatile
    private var pdfBoxInitialized = false

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uris = WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
        fileChooserCallback?.onReceiveValue(uris)
        fileChooserCallback = null
    }

    private val createDocLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uri = result.data?.data
        val bytes = pendingSaveBytes
        val name = pendingSaveName ?: "arquivo"
        pendingSaveBytes = null
        pendingSaveName = null

        if (result.resultCode == RESULT_OK && uri != null && bytes != null) {
            try {
                contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                notifyJsFileSaved(true, "Salvo como $name")
            } catch (e: Exception) {
                notifyJsFileSaved(false, "Erro ao salvar arquivo: ${e.message}")
            }
        } else {
            notifyJsFileSaved(false, "Salvamento cancelado.")
        }
    }

    private val pdfPickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uri = result.data?.data
        if (result.resultCode == RESULT_OK && uri != null) {
            notifyJs("onNativePdfImportStatus", "Extraindo texto do PDF, aguarde...")
            extractPdfTextFromUri(uri)
        } else {
            notifyJs("onNativePdfImported", "false", "", "", "Seleção de PDF cancelada.")
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        secureStorage = SecureStorage(this)
        nvidiaClient = NvidiaApiClient(this, secureStorage)

        webView = WebView(this)
        setContentView(webView)

        applySystemBarsTheme(true)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            useWideViewPort = true
            loadWithOverviewMode = true
            cacheMode = WebSettings.LOAD_DEFAULT
            textZoom = 100
        }

        webView.setBackgroundColor(Color.parseColor("#0D0F14"))
        webView.addJavascriptInterface(AndroidBridge(), "AndroidBridge")
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: android.webkit.WebResourceRequest?
            ): Boolean {
                val url = request?.url ?: return false
                return if (url.scheme == "http" || url.scheme == "https") {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, url))
                    } catch (_: Exception) {
                    }
                    true
                } else {
                    false
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                view: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                fileChooserCallback?.onReceiveValue(null)
                fileChooserCallback = filePathCallback
                return try {
                    val intent = fileChooserParams?.createIntent() ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "*/*"
                    }
                    fileChooserLauncher.launch(intent)
                    true
                } catch (_: Exception) {
                    fileChooserCallback = null
                    false
                }
            }
        }

        webView.loadUrl("file:///android_asset/www/index.html")

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                webView.evaluateJavascript(
                    "(window.handleAndroidBack ? window.handleAndroidBack() : false)"
                ) { result ->
                    if (result != "true") {
                        if (webView.canGoBack()) {
                            webView.goBack()
                        } else {
                            finish()
                        }
                    }
                }
            }
        })
    }

    private fun applySystemBarsTheme(isDark: Boolean) {
        val statusBg = if (isDark) "#0D0F14" else "#F5F6FA"
        val navBg = if (isDark) "#161923" else "#FFFFFF"
        @Suppress("DEPRECATION")
        window.statusBarColor = Color.parseColor(statusBg)
        @Suppress("DEPRECATION")
        window.navigationBarColor = Color.parseColor(navBg)
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.isAppearanceLightStatusBars = !isDark
        controller.isAppearanceLightNavigationBars = !isDark
    }

    private fun sanitizeFileName(name: String): String {
        return name.replace(Regex("[^a-zA-Z0-9._ -]"), "_").trim().ifEmpty { "aura-livro" }
    }

    private fun getFileNameFromUri(uri: Uri): String {
        var name = "Livro Importado"
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val raw = cursor.getString(idx)
                        if (!raw.isNullOrBlank()) name = raw
                    }
                }
            }
        } catch (_: Exception) {
        }
        return name.replace(Regex("\\.pdf$", RegexOption.IGNORE_CASE), "").trim().ifEmpty { "Livro Importado" }
    }

    private fun extractPdfTextFromUri(uri: Uri) {
        executor.execute {
            var tempFile: File? = null
            try {
                val bookTitle = getFileNameFromUri(uri)
                val file = File.createTempFile("aura_import_", ".pdf", cacheDir)
                tempFile = file

                val input = contentResolver.openInputStream(uri)
                    ?: throw IllegalStateException("Não foi possível abrir o PDF selecionado.")
                input.use { src ->
                    FileOutputStream(file).use { dst ->
                        val buf = ByteArray(16 * 1024)
                        var total = 0L
                        val maxBytes = 60L * 1024L * 1024L
                        while (true) {
                            val n = src.read(buf)
                            if (n == -1) break
                            total += n
                            if (total > maxBytes) {
                                throw IllegalStateException("O PDF é muito grande (máx. 60 MB).")
                            }
                            dst.write(buf, 0, n)
                        }
                    }
                }

                if (file.length() == 0L) {
                    throw IllegalStateException("O arquivo PDF está vazio.")
                }

                synchronized(pdfBoxLock) {
                    if (!pdfBoxInitialized) {
                        PDFBoxResourceLoader.init(applicationContext)
                        pdfBoxInitialized = true
                    }
                }

                val maxChars = 500_000
                val sb = StringBuilder()
                var totalPages = 0
                var readPages = 0
                var truncated = false

                PDDocument.load(file).use { doc ->
                    totalPages = doc.numberOfPages
                    val stripper = PDFTextStripper().apply {
                        lineSeparator = "\n"
                        sortByPosition = true
                    }
                    for (page in 1..totalPages) {
                        stripper.startPage = page
                        stripper.endPage = page
                        val pageText = stripper.getText(doc) ?: ""
                        val cleanedPage = pageText
                            .replace("\r\n", "\n")
                            .replace("\r", "\n")
                            .replace("\u0000", "")
                            .replace("\u2028", "\n")
                            .replace("\u2029", "\n")
                        if (cleanedPage.isNotBlank()) {
                            if (sb.isNotEmpty()) sb.append("\n\n")
                            val remaining = maxChars - sb.length
                            if (remaining <= 0) {
                                truncated = true
                                break
                            }
                            if (cleanedPage.length > remaining) {
                                sb.append(cleanedPage, 0, remaining)
                                readPages = page
                                truncated = true
                                break
                            }
                            sb.append(cleanedPage)
                        }
                        readPages = page
                    }
                }

                val finalText = sb.toString()
                    .replace(Regex("[ \\t]+\n"), "\n")
                    .replace(Regex("\n{3,}"), "\n\n")
                    .trim()

                if (finalText.isEmpty()) {
                    notifyJs(
                        "onNativePdfImported",
                        "false",
                        "",
                        "",
                        "Nenhum texto selecionável encontrado. Se o PDF for escaneado (só imagens), é preciso OCR antes de importar."
                    )
                    return@execute
                }

                val info = if (truncated) {
                    "Texto extraído até a página $readPages de$totalPages (limite de segurança para não travar o app). Revise antes de importar."
                } else {
                    "PDF carregado ($totalPages página(s)). Confira o texto e toque em Importar."
                }
                notifyJs("onNativePdfImported", "true", bookTitle, finalText, info)
            } catch (e: InvalidPasswordException) {
                notifyJs(
                    "onNativePdfImported",
                    "false",
                    "",
                    "",
                    "Este PDF está protegido por senha. Remova a senha antes de importar."
                )
            } catch (e: Exception) {
                val msg = "Erro ao ler PDF: ${e.message ?: "arquivo inválido"}"
                notifyJs("onNativePdfImported", "false", "", "", msg)
            } finally {
                try {
                    tempFile?.delete()
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun saveBytesToDownloads(fileName: String, mimeType: String, bytes: ByteArray, onDone: (Boolean, String) -> Unit) {
        val safeName = sanitizeFileName(fileName)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                    put(MediaStore.Downloads.MIME_TYPE, mimeType)
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/AuraEscritor")
                }
                val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("Não foi possível criar arquivo em Downloads.")
                contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                    ?: throw IllegalStateException("Não foi possível abrir fluxo de escrita.")
                onDone(true, "Salvo em Downloads/AuraEscritor/$safeName")
            } catch (e: Exception) {
                onDone(false, "Erro ao salvar arquivo: ${e.message}")
            }
        } else {
            runOnUiThread {
                try {
                    pendingSaveBytes = bytes
                    pendingSaveName = safeName
                    val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = mimeType
                        putExtra(Intent.EXTRA_TITLE, safeName)
                    }
                    createDocLauncher.launch(intent)
                } catch (e: Exception) {
                    try {
                        val dir = File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "AuraEscritor")
                        dir.mkdirs()
                        val file = File(dir, safeName)
                        FileOutputStream(file).use { it.write(bytes) }
                        onDone(true, "Salvo em ${file.absolutePath}")
                    } catch (err: Exception) {
                        onDone(false, "Erro ao salvar: ${err.message}")
                    }
                }
            }
        }
    }

    private fun notifyJs(fn: String, vararg args: String) {
        val joined = args.joinToString(",") { JSONObject.quote(it) }
        runOnUiThread {
            webView.evaluateJavascript("window.$fn && window.$fn($joined);", null)
        }
    }

    private fun notifyJsFileSaved(ok: Boolean, msg: String) {
        notifyJs("onNativeFileSaved", if (ok) "true" else "false", msg)
        runOnUiThread {
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        }
    }

    inner class AndroidBridge {

        @JavascriptInterface
        fun isNativeAndroid(): Boolean = true

        @JavascriptInterface
        fun getApiConfig(): String {
            return JSONObject().apply {
                put("baseUrl", secureStorage.getBaseUrl())
                put("modelId", secureStorage.getModelId())
                put("hasKey", secureStorage.hasApiKey())
                put("maskedKey", secureStorage.getMaskedApiKey())
            }.toString()
        }

        @JavascriptInterface
        fun saveApiConfig(apiKey: String, baseUrl: String, modelId: String, keepExistingKey: Boolean): String {
            return try {
                secureStorage.saveBaseUrl(baseUrl)
                secureStorage.saveModelId(modelId)
                if (!keepExistingKey || apiKey.trim().isNotEmpty()) {
                    secureStorage.saveApiKey(apiKey)
                }
                JSONObject().apply {
                    put("ok", true)
                    put("hasKey", secureStorage.hasApiKey())
                    put("maskedKey", secureStorage.getMaskedApiKey())
                }.toString()
            } catch (e: Exception) {
                JSONObject().apply {
                    put("ok", false)
                    put("error", e.message ?: "Erro ao salvar configuracao")
                }.toString()
            }
        }

        @JavascriptInterface
        fun clearApiKey(): String {
            secureStorage.clearApiKey()
            return JSONObject().put("ok", true).toString()
        }

        @JavascriptInterface
        fun generateText(requestId: String, payloadJson: String) {
            executor.execute {
                val res = nvidiaClient.chatCompletion(requestId, payloadJson)
                notifyJs("onNativeAiResult", requestId, if (res.ok) "true" else "false", res.text, res.error)
            }
        }

        @JavascriptInterface
        fun cancelGeneration(requestId: String) {
            nvidiaClient.cancel(requestId)
        }

        @JavascriptInterface
        fun fetchModels(requestId: String) {
            executor.execute {
                val res = nvidiaClient.fetchModels()
                notifyJs("onNativeModelsResult", requestId, if (res.ok) "true" else "false", res.text, res.error)
            }
        }

        @JavascriptInterface
        fun saveBase64File(fileName: String, mimeType: String, base64Data: String) {
            executor.execute {
                try {
                    val clean = if (base64Data.contains(",")) base64Data.substringAfter(",") else base64Data
                    val bytes = Base64.decode(clean, Base64.DEFAULT)
                    saveBytesToDownloads(fileName, mimeType, bytes) { ok, msg ->
                        notifyJsFileSaved(ok, msg)
                    }
                } catch (e: Exception) {
                    notifyJsFileSaved(false, "Erro ao preparar arquivo: ${e.message}")
                }
            }
        }

        @JavascriptInterface
        fun exportBookPdf(bookJson: String, coverBase64: String, fileName: String) {
            executor.execute {
                try {
                    val pdfBytes = PdfExporter.generate(bookJson, coverBase64)
                    val finalName = if (fileName.lowercase().endsWith(".pdf")) fileName else "$fileName.pdf"
                    saveBytesToDownloads(finalName, "application/pdf", pdfBytes) { ok, msg ->
                        notifyJs("onNativePdfResult", if (ok) "true" else "false", msg)
                        runOnUiThread {
                            Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                        }
                    }
                } catch (e: Exception) {
                    val errMsg = "Erro ao gerar PDF: ${e.message ?: "desconhecido"}"
                    notifyJs("onNativePdfResult", "false", errMsg)
                    runOnUiThread {
                        Toast.makeText(this@MainActivity, errMsg, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }

        @JavascriptInterface
        fun pickPdfForImport() {
            runOnUiThread {
                t command -v python3 >/dev/null 2>&1 || pkg install -y python
python3 << 'EOF'
from pathlib import Path

path = Path("app/src/main/assets/www/index.html")
html = path.read_text(encoding="utf-8")

old_modal = '''      <label class="label">Carregar arquivo (.txt ou .md)</label>
      <input type="file" accept=".txt,.md,text/plain,text/markdown" class="input" onchange="loadImportFile(event)" />'''

new_modal = old_modal + '''
      <label class="label">Ou importar livro em PDF (offline)</label>
      <div style="display:flex;gap:8px;align-items:center;flex-wrap:wrap;margin-bottom:4px;">
        <button type="button" id="impPdfBtn" class="btn btn-gold" onclick="pickImportPdf()">📄 Escolher PDF do celular</button>
        <span id="impPdfStatus" style="font-size:12px;opacity:.85;"></span>
      </div>
      <div style="font-size:11px;opacity:.7;margin-bottom:8px;">Funciona em PDFs com texto selecionável. PDFs escaneados (só imagem) precisam de OCR.</div>'''

old_js = '''function openImportModal() {
  document.getElementById('impTitle').value = '';
  document.getElementById('impText').value = '';
  openOverlay('importModal');
}'''

new_js = '''function openImportModal() {
  document.getElementById('impTitle').value = '';
  document.getElementById('impText').value = '';
  const st = document.getElementById('impPdfStatus');
  if (st) st.textContent = '';
  const btn = document.getElementById('impPdfBtn');
  if (btn) btn.disabled = false;
  openOverlay('importModal');
}

function pickImportPdf() {
  const statusEl = document.getElementById('impPdfStatus');
  const btn = document.getElementById('impPdfBtn');
  if (!(isNative && window.AndroidBridge && typeof window.AndroidBridge.pickPdfForImport === 'function')) {
    if (statusEl) statusEl.textContent = 'Disponível no app Android instalado.';
    showToast('A importação de PDF offline funciona no app Android instalado.');
    return;
  }
  if (btn) btn.disabled = true;
  if (statusEl) statusEl.textContent = 'Abrindo seletor de PDF...';
  try {
    window.AndroidBridge.pickPdfForImport();
  } catch (e) {
    if (btn) btn.disabled = false;
    if (statusEl) statusEl.textContent = 'Erro ao abrir seletor.';
    showToast('Erro ao abrir seletor de PDF.');
  }
}

window.onNativePdfImportStatus = function(msg) {
  const statusEl = document.getElementById('impPdfStatus');
  if (statusEl) statusEl.textContent = msg || '';
};

window.onNativePdfImported = function(okStr, bookTitle, text, infoMsg) {
  const btn = document.getElementById('impPdfBtn');
  const statusEl = document.getElementById('impPdfStatus');
  if (btn) btn.disabled = false;
  if (okStr === 'true') {
    const titleInput = document.getElementById('impTitle');
    if (titleInput && !titleInput.value.trim() && bookTitle) {
      titleInput.value = bookTitle;
    }
    document.getElementById('impText').value = text || '';
    if (statusEl) statusEl.textContent = infoMsg || 'PDF carregado!';
    showToast(infoMsg || 'Texto do PDF extraído! Revise e toque em Importar.');
  } else {
    if (statusEl) statusEl.textContent = infoMsg || '';
    if (infoMsg && infoMsg !== 'Seleção de PDF cancelada.') {
      showToast(infoMsg);
    }
  }
};'''

assert old_modal in html, "Trecho do modal não encontrado em index.html"
assert old_js in html, "Função openImportModal não encontrada em index.html"
assert "pickImportPdf" not in html, "Importação de PDF já parece aplicada em index.html"

html = html.replace(old_modal, new_modal, 1).replace(old_js, new_js, 1)
path.write_text(html, encoding="utf-8")
print("OK: index.html atualizado com sucesso!")
