package com.commander.aimascot

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import android.webkit.WebResourceResponse
import androidx.webkit.WebViewAssetLoader
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.charset.Charset
import java.util.UUID
import java.util.zip.ZipInputStream

data class ModelEntry(
    val id: String,
    val name: String,
    val url: String,
    val type: String // pmx | vrm | glb | procedural
)

class ModelStorageManager(private val context: Context) {

    private val modelsRootDir: File = File(context.filesDir, "models").apply { mkdirs() }
    private val metaFile: File = File(modelsRootDir, "registry.json")

    fun getModelsDir(): File = modelsRootDir

    fun listModels(): List<ModelEntry> {
        val list = mutableListOf(
            ModelEntry(
                id = "builtin_dorothy",
                name = "Nikke_Dorothy（初期PMXモデル）",
                url = "https://appassets.androidplatform.net/assets/default_model/dorothy_mmd.pmx",
                type = "pmx"
            ),
            ModelEntry(
                id = "builtin_procedural",
                name = "簡易3Dマスコット（超軽量）",
                url = "procedural://default",
                type = "procedural"
            )
        )
        list.addAll(loadImportedModels())
        return list
    }

    fun getModelById(id: String): ModelEntry {
        return listModels().firstOrNull { it.id == id } ?: listModels().first()
    }

    private fun loadImportedModels(): MutableList<ModelEntry> {
        if (!metaFile.exists()) return mutableListOf()
        val result = mutableListOf<ModelEntry>()
        try {
            val arr = JSONArray(metaFile.readText(Charsets.UTF_8))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                result.add(
                    ModelEntry(
                        id = o.getString("id"),
                        name = o.getString("name"),
                        url = o.getString("url"),
                        type = o.getString("type")
                    )
                )
            }
        } catch (_: Exception) {
        }
        return result
    }

    private fun saveImportedModels(items: List<ModelEntry>) {
        val arr = JSONArray()
        for (m in items) {
            arr.put(JSONObject().apply {
                put("id", m.id)
                put("name", m.name)
                put("url", m.url)
                put("type", m.type)
            })
        }
        metaFile.writeText(arr.toString(), Charsets.UTF_8)
    }

    fun importModelFromUri(uri: Uri): ModelEntry {
        val displayName = resolveDisplayName(uri)
        val lower = displayName.lowercase()
        val modelId = "m_" + UUID.randomUUID().toString().substring(0, 8)
        val targetDir = File(modelsRootDir, modelId).apply { mkdirs() }

        val entryRelPath: String
        val modelType: String

        if (lower.endsWith(".zip")) {
            extractZipSmart(uri, targetDir)
            val modelFile = findPrimaryModelFile(targetDir)
                ?: throw IllegalArgumentException("ZIPの中に .pmx / .vrm / .glb ファイルが見つかりませんでした。")
            entryRelPath = modelFile.relativeTo(targetDir).path.replace("\\", "/")
            modelType = detectType(modelFile.name)
        } else if (lower.endsWith(".pmx") || lower.endsWith(".pmd") || lower.endsWith(".vrm") || lower.endsWith(".glb") || lower.endsWith(".gltf")) {
            val safeName = displayName.replace("/", "_").replace("\\", "_")
            val dest = File(targetDir, safeName)
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(dest).use { output -> input.copyTo(output) }
            } ?: throw IllegalArgumentException("ファイルを読み込めませんでした。")
            entryRelPath = safeName
            modelType = detectType(safeName)
        } else {
            targetDir.deleteRecursively()
            throw IllegalArgumentException("対応形式は .zip / .pmx / .vrm / .glb です。")
        }

        val encodedPath = entryRelPath.split("/").joinToString("/") { Uri.encode(it) }
        val url = "https://appassets.androidplatform.net/models/$modelId/$encodedPath"
        val cleanName = displayName.substringBeforeLast(".")
        val newEntry = ModelEntry(
            id = modelId,
            name = "$cleanName (${modelType.uppercase()})",
            url = url,
            type = modelType
        )

        val current = loadImportedModels()
        current.add(newEntry)
        saveImportedModels(current)
        return newEntry
    }

    private fun extractZipSmart(uri: Uri, targetDir: File) {
        try {
            extractZipWithCharset(uri, targetDir, Charsets.UTF_8)
        } catch (_: IllegalArgumentException) {
            targetDir.deleteRecursively()
            targetDir.mkdirs()
            extractZipWithCharset(uri, targetDir, Charset.forName("MS932"))
        }
    }

    private fun extractZipWithCharset(uri: Uri, targetDir: File, charset: Charset) {
        val canonicalRoot = targetDir.canonicalPath
        context.contentResolver.openInputStream(uri)?.use { raw ->
            ZipInputStream(raw, charset).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    val normalized = entry.name.replace("\\", "/").trimStart('/')
                    if (normalized.isNotEmpty() && !normalized.startsWith("__MACOSX/")) {
                        val outFile = File(targetDir, normalized)
                        if (outFile.canonicalPath.startsWith(canonicalRoot)) {
                            if (entry.isDirectory) {
                                outFile.mkdirs()
                            } else {
                                outFile.parentFile?.mkdirs()
                                FileOutputStream(outFile).use { fos ->
                                    zis.copyTo(fos)
                                }
                            }
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
        }
    }

    private fun findPrimaryModelFile(dir: File): File? {
        val all = dir.walkTopDown().filter { it.isFile }.toList()
        val priority = listOf(".pmx", ".vrm", ".glb", ".pmd", ".gltf")
        for (ext in priority) {
            val found = all.firstOrNull { it.name.lowercase().endsWith(ext) }
            if (found != null) return found
        }
        return null
    }

    private fun detectType(filename: String): String {
        val l = filename.lowercase()
        return when {
            l.endsWith(".pmx") || l.endsWith(".pmd") -> "pmx"
            l.endsWith(".vrm") -> "vrm"
            else -> "glb"
        }
    }

    private fun resolveDisplayName(uri: Uri): String {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) {
                val name = cursor.getString(idx)
                if (!name.isNullOrBlank()) return name
            }
        }
        return uri.lastPathSegment?.substringAfterLast("/") ?: "model.pmx"
    }

    companion object {
        private val FALLBACK_WHITE_PNG: ByteArray = Base64.decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8/5+hHgAHggJ/PchI7wAAAABJRU5ErkJggg==",
            Base64.DEFAULT
        )

        private fun isTextureExtension(path: String): Boolean {
            val l = path.lowercase()
            return l.endsWith(".png") || l.endsWith(".jpg") || l.endsWith(".jpeg") ||
                l.endsWith(".tga") || l.endsWith(".bmp") || l.endsWith(".spa") || l.endsWith(".sph")
        }

        private fun guessMimeType(path: String): String {
            val l = path.lowercase()
            return when {
                l.endsWith(".html") -> "text/html"
                l.endsWith(".js") -> "application/javascript"
                l.endsWith(".css") -> "text/css"
                l.endsWith(".json") -> "application/json"
                l.endsWith(".png") -> "image/png"
                l.endsWith(".jpg") || l.endsWith(".jpeg") -> "image/jpeg"
                l.endsWith(".webp") -> "image/webp"
                l.endsWith(".glb") || l.endsWith(".vrm") -> "model/gltf-binary"
                else -> "application/octet-stream"
            }
        }

        private fun createWhiteTextureResponse(): WebResourceResponse {
            return WebResourceResponse(
                "image/png",
                null,
                200,
                "OK",
                mapOf("Access-Control-Allow-Origin" to "*"),
                ByteArrayInputStream(FALLBACK_WHITE_PNG)
            )
        }
    }

    class SafeAssetsPathHandler(context: Context) : WebViewAssetLoader.PathHandler {
        private val delegate = WebViewAssetLoader.AssetsPathHandler(context)

        override fun handle(path: String): WebResourceResponse? {
            val clean = path.replace("\\", "/")
            val res = try {
                delegate.handle(clean)
            } catch (_: Exception) {
                null
            }
            if (res != null && res.data != null) return res
            if (isTextureExtension(clean)) {
                return createWhiteTextureResponse()
            }
            return null
        }
    }

    class CaseInsensitiveDirPathHandler(private val rootDir: File) : WebViewAssetLoader.PathHandler {
        override fun handle(path: String): WebResourceResponse? {
            val decoded = Uri.decode(path).replace("\\", "/").trimStart('/')
            val file = resolveCaseInsensitive(rootDir, decoded)
            if (file != null && file.isFile) {
                return WebResourceResponse(
                    guessMimeType(file.name),
                    null,
                    200,
                    "OK",
                    mapOf("Access-Control-Allow-Origin" to "*"),
                    FileInputStream(file)
                )
            }
            if (isTextureExtension(decoded)) {
                return createWhiteTextureResponse()
            }
            return null
        }

        private fun resolveCaseInsensitive(base: File, relPath: String): File? {
            val direct = File(base, relPath)
            if (direct.isFile) return direct

            var current = base
            val parts = relPath.split("/").filter { it.isNotEmpty() && it != "." }
            for (part in parts) {
                if (part == "..") return null
                val exact = File(current, part)
                if (exact.exists()) {
                    current = exact
                } else {
                    val match = current.listFiles()?.firstOrNull { it.name.equals(part, ignoreCase = true) }
                        ?: return null
                    current = match
                }
            }
            return if (current.isFile) current else null
        }
    }
}
