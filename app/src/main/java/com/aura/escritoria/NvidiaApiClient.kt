package com.aura.escritoria

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Cliente HTTP nativo compativel com o padrao OpenAI da nuvem da NVIDIA.
 * Executa fora do WebView para evitar erros de CORS e permitir cancelamento real.
 */
class NvidiaApiClient(
    private val context: Context,
    private val secureStorage: SecureStorage
) {

    data class ApiResult(val ok: Boolean, val text: String, val error: String = "")

    private val activeConnections = ConcurrentHashMap<String, HttpURLConnection>()
    private val cancelledFlags = ConcurrentHashMap<String, AtomicBoolean>()

    private fun hasInternet(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun normalizeBaseUrl(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        return if (trimmed.endsWith("/chat/completions")) {
            trimmed.removeSuffix("/chat/completions")
        } else {
            trimmed
        }
    }

    fun cancel(requestId: String) {
        cancelledFlags[requestId]?.set(true)
        val conn = activeConnections.remove(requestId)
        if (conn != null) {
            Thread {
                try {
                    conn.disconnect()
                } catch (_: Exception) {
                }
            }.start()
        }
    }

    fun chatCompletion(requestId: String, payloadJson: String): ApiResult {
        if (!hasInternet()) {
            return ApiResult(
                false,
                "",
                "Sem conexão com a internet. Verifique seu Wi-Fi ou dados móveis."
            )
        }
        val apiKey = secureStorage.getApiKey()
        if (apiKey.isNullOrBlank()) {
            return ApiResult(
                false,
                "",
                "Nenhuma chave de API configurada. Vá em Configurações e adicione sua chave da nuvem da NVIDIA."
            )
        }

        val baseUrl = normalizeBaseUrl(secureStorage.getBaseUrl())
        if (!baseUrl.startsWith("https://")) {
            return ApiResult(
                false,
                "",
                "Por segurança, a URL base precisa começar com https://"
            )
        }

        val endpoint = "$baseUrl/chat/completions"
        val cancelFlag = AtomicBoolean(false)
        cancelledFlags[requestId] = cancelFlag

        var conn: HttpURLConnection? = null
        try {
            val payload = JSONObject(payloadJson)
            if (!payload.has("model") || payload.optString("model").isBlank()) {
                payload.put("model", secureStorage.getModelId())
            }
            payload.put("stream", false)

            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 20_000
                readTimeout = 90_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Authorization", "Bearer $apiKey")
            }
            activeConnections[requestId] = conn

            conn.outputStream.use { os ->
                os.write(payload.toString().toByteArray(Charsets.UTF_8))
                os.flush()
            }

            if (cancelFlag.get()) {
                return ApiResult(false, "", "Geração cancelada.")
            }

            val status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val body = if (stream != null) {
                BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
            } else {
                ""
            }

            if (cancelFlag.get()) {
                return ApiResult(false, "", "Geração cancelada.")
            }

            if (status !in 200..299) {
                return ApiResult(false, "", mapHttpError(status, body))
            }

            val json = JSONObject(body)
            val choices = json.optJSONArray("choices")
            if (choices == null || choices.length() == 0) {
                return ApiResult(false, "", "A IA retornou uma resposta vazia. Tente novamente.")
            }
            val msg = choices.getJSONObject(0).optJSONObject("message")
            val content = msg?.optString("content", "")?.trim() ?: ""
            if (content.isEmpty()) {
                return ApiResult(false, "", "A resposta veio sem texto. Tente reformular o pedido.")
            }
            return ApiResult(true, content)

        } catch (_: UnknownHostException) {
            return if (cancelFlag.get()) {
                ApiResult(false, "", "Geração cancelada.")
            } else {
                ApiResult(false, "", "Não foi possível encontrar o servidor. Verifique a URL base e sua internet.")
            }
        } catch (_: SocketTimeoutException) {
            return if (cancelFlag.get()) {
                ApiResult(false, "", "Geração cancelada.")
            } else {
                ApiResult(false, "", "A nuvem da NVIDIA demorou demais para responder. Tente um trecho menor ou tente novamente.")
            }
        } catch (e: Exception) {
            return if (cancelFlag.get()) {
                ApiResult(false, "", "Geração cancelada.")
            } else {
                ApiResult(false, "", "Falha ao comunicar com a IA: ${e.message ?: "erro desconhecido"}")
            }
        } finally {
            activeConnections.remove(requestId)
            cancelledFlags.remove(requestId)
            try {
                conn?.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    fun fetchModels(): ApiResult {
        if (!hasInternet()) {
            return ApiResult(false, "", "Sem conexão com a internet.")
        }
        val apiKey = secureStorage.getApiKey()
        if (apiKey.isNullOrBlank()) {
            return ApiResult(false, "", "Salve sua chave de API antes de buscar os modelos.")
        }
        val baseUrl = normalizeBaseUrl(secureStorage.getBaseUrl())
        if (!baseUrl.startsWith("https://")) {
            return ApiResult(false, "", "A URL base precisa começar com https://")
        }

        var conn: HttpURLConnection? = null
        return try {
            conn = (URL("$baseUrl/models").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15_000
                readTimeout = 20_000
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Authorization", "Bearer $apiKey")
            }
            val status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.let { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).use { r -> r.readText() } } ?: ""
            if (status !in 200..299) {
                return ApiResult(false, "", mapHttpError(status, body))
            }
            val data = JSONObject(body).optJSONArray("data") ?: JSONArray()
            val ids = JSONArray()
            for (i in 0 until data.length()) {
                val id = data.optJSONObject(i)?.optString("id", "") ?: ""
                if (id.isNotBlank()) ids.put(id)
            }
            ApiResult(true, ids.toString())
        } catch (e: Exception) {
            ApiResult(false, "", "Erro ao listar modelos: ${e.message ?: "desconhecido"}")
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    private fun mapHttpError(status: Int, body: String): String {
        val serverMsg = try {
            val obj = JSONObject(body)
            obj.optJSONObject("error")?.optString("message")
                ?: obj.optString("detail").ifBlank { null }
                ?: ""
        } catch (_: Exception) {
            ""
        }
        val suffix = if (serverMsg.isNotBlank()) " ($serverMsg)" else ""
        return when (status) {
            400 -> "Requisição inválida (400)$suffix. Confira o ID do modelo e o tamanho do texto."
            401, 403 -> "Chave de API inválida ou sem permissão ($status). Revise sua chave em Configurações."
            404 -> "Endpoint ou modelo não encontrado (404). Confira a URL base e o ID do modelo."
            429 -> "Limite de uso atingido (429). Aguarde um pouco antes de gerar novamente."
            in 500..599 -> "Servidor da NVIDIA indisponível ($status). Tente novamente em instantes."
            else -> "Erro da API ($status)$suffix."
        }
    }
}
