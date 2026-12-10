package dev.pocketcad.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import dev.pocketcad.model.Assembly
import dev.pocketcad.model.Feature
import dev.pocketcad.model.Project
import org.json.JSONObject
import java.io.File

/** Projects are stored on the device, in the app's private storage (files/projects/<id>.json). */
class ProjectStore(context: Context) {
    private val dir = File(context.filesDir, "projects").apply { mkdirs() }

    fun list(): List<Project> = dir.listFiles { f -> f.extension == "json" }
        ?.mapNotNull { f -> runCatching { Project.fromJson(JSONObject(f.readText())) }.getOrNull() }
        ?.sortedByDescending { it.updated }
        ?: emptyList()

    fun load(id: String): Project? = File(dir, "$id.json").takeIf { it.exists() }
        ?.let { runCatching { Project.fromJson(JSONObject(it.readText())) }.getOrNull() }

    fun save(p: Project) {
        val tmp = File(dir, "${p.id}.json.tmp")
        tmp.writeText(p.toJson().toString(2))
        val dst = File(dir, "${p.id}.json")
        if (!tmp.renameTo(dst)) {
            dst.writeText(tmp.readText())
            tmp.delete()
        }
    }

    fun delete(id: String) {
        File(dir, "$id.json").delete()
    }
}

/** Assemblies, stored as files/assemblies/<id>.json. */
class AssemblyStore(context: Context) {
    private val dir = File(context.filesDir, "assemblies").apply { mkdirs() }

    fun list(): List<Assembly> = dir.listFiles { f -> f.extension == "json" }
        ?.mapNotNull { f -> runCatching { Assembly.fromJson(JSONObject(f.readText())) }.getOrNull() }
        ?.sortedByDescending { it.updated }
        ?: emptyList()

    fun load(id: String): Assembly? = File(dir, "$id.json").takeIf { it.exists() }
        ?.let { runCatching { Assembly.fromJson(JSONObject(it.readText())) }.getOrNull() }

    fun save(a: Assembly) {
        val tmp = File(dir, "${a.id}.json.tmp")
        tmp.writeText(a.toJson().toString(2))
        val dst = File(dir, "${a.id}.json")
        if (!tmp.renameTo(dst)) {
            dst.writeText(tmp.readText())
            tmp.delete()
        }
    }

    fun delete(id: String) {
        File(dir, "$id.json").delete()
    }

    /** Assemblies that use part [partId]. */
    fun usersOf(partId: String): List<Assembly> = list().filter { a -> a.items.any { it.partId == partId } }
}

/** Preview images of parts and assemblies: files/thumbs/<id>.png, newer than the thing they show. */
class Thumbs(context: Context) {
    val dir = File(context.filesDir, "thumbs").apply { mkdirs() }
    fun file(id: String) = File(dir, "$id.png")
    fun isFresh(id: String, updated: Long) = file(id).let { it.exists() && it.lastModified() >= updated }
    fun delete(id: String) { file(id).delete() }
}

object Templates {
    val names = listOf("空", "直方体", "L字ブラケット", "ケース (中空箱)", "穴あきプレート", "スペーサー")

    fun create(index: Int, name: String): Project {
        val f = when (index) {
            0 -> emptyList() // nothing: start with a スケッチ
            1 -> listOf(Feature.create("box"))
            2 -> listOf(
                Feature.create("box", mapOf("w" to 40.0, "d" to 20.0, "h" to 3.0)),
                Feature.create("box", mapOf("w" to 40.0, "d" to 3.0, "h" to 30.0, "y" to -8.5)),
                Feature.create("hole", mapOf("dia" to 3.4, "a" to -12.0, "b" to 3.0, "na" to 2.0, "pa" to 24.0)),
                Feature.create("hole", mapOf("dia" to 3.4, "a" to -12.0, "b" to 20.0, "na" to 2.0, "pa" to 24.0),
                    mapOf("axis" to "y")),
                // wall is 3 mm thick: keep the radius below half of it
                Feature.create("fillet", mapOf("r" to 1.0)),
            )
            3 -> listOf(
                Feature.create("box", mapOf("w" to 60.0, "d" to 40.0, "h" to 25.0)),
                Feature.create("fillet", mapOf("r" to 4.0)),
                Feature.create("shell", mapOf("t" to 2.0)),
            )
            4 -> listOf(
                Feature.create("box", mapOf("w" to 60.0, "d" to 40.0, "h" to 4.0)),
                Feature.create("hole", mapOf("dia" to 3.4, "cbd" to 6.5, "cbh" to 2.0, "a" to -24.0,
                    "b" to -14.0, "na" to 2.0, "nb" to 2.0, "pa" to 48.0, "pb" to 28.0)),
                Feature.create("fillet", mapOf("r" to 3.0)),
            )
            5 -> listOf(
                Feature.create("tube", mapOf("od" to 10.0, "id" to 3.4, "h" to 8.0)),
                Feature.create("chamfer", mapOf("r" to 0.5), mapOf("sel" to "topbottom")),
            )
            else -> emptyList()
        }
        return Project(name = name, features = f)
    }
}

/** Writes exported STEP/STL files to the shared Downloads/HandySlicer folder on the device. */
object Exporter {
    fun copyToDownloads(context: Context, src: File, fileName: String, mime: String): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, storeMime(fileName, mime))
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/HandySlicer")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: error("保存先を作成できませんでした")
        resolver.openOutputStream(uri)?.use { out -> src.inputStream().use { it.copyTo(out) } }
            ?: error("ファイルを書き込めませんでした")
        values.clear()
        values.put(MediaStore.Downloads.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        return uri
    }

    /**
     * 1.68 the type the file is stored as: the one Android gives its extension. A type Android does not know for the
     * extension (model/stl, application/step) makes it take the whole name, extension too, as the name: a second
     * "part.stl" became "part.stl (2)". With the extension's own type it becomes "part (2).stl".
     */
    fun storeMime(fileName: String, mime: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        if (ext.isEmpty()) return mime
        return android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    fun safeName(name: String): String =
        name.replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_").trim('_').ifEmpty { "part" }
}
