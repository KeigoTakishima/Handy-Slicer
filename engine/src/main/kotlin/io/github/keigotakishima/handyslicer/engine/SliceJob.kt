package io.github.keigotakishima.handyslicer.engine

import io.github.keigotakishima.handyslicer.core.math.Vec3
import io.github.keigotakishima.handyslicer.core.model.ModelObject
import io.github.keigotakishima.handyslicer.core.model.Scene
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

/** One object to slice: its triangles already placed on the bed (9 floats per triangle, mm). */
class SliceObject(val name: String, val triangles: FloatArray)

/**
 * Everything the slicer needs, independent of the editor's data model, so it can be written to a
 * file and handed to the slicer process.
 */
class SliceJob(
    val objects: List<SliceObject>,
    val bedX: Float,
    val bedY: Float,
    val maxZ: Float,
    val settings: Map<String, String>,
    /** Flattened profile JSON texts (machine, process, filament); empty = libslic3r defaults. */
    val profiles: List<String> = emptyList(),
) {
    fun writeTo(file: File) {
        DataOutputStream(BufferedOutputStream(file.outputStream())).use { out ->
            out.writeInt(MAGIC)
            out.writeFloat(bedX); out.writeFloat(bedY); out.writeFloat(maxZ)
            out.writeInt(settings.size)
            for ((k, v) in settings) { out.writeUTF(k); out.writeUTF(v) }
            out.writeInt(profiles.size)
            for (p in profiles) {
                val bytes = p.encodeToByteArray() // writeUTF is limited to 64 KB
                out.writeInt(bytes.size)
                out.write(bytes)
            }
            out.writeInt(objects.size)
            for (o in objects) {
                out.writeUTF(o.name)
                out.writeInt(o.triangles.size)
                for (f in o.triangles) out.writeFloat(f)
            }
        }
    }

    companion object {
        private const val MAGIC = 0x48534A32 // "HSJ2"

        fun from(scene: Scene, settings: Map<String, String>, profiles: List<String> = emptyList()) = SliceJob(
            objects = scene.objects.map { SliceObject(it.name, it.worldTriangles()) },
            bedX = scene.printer.bedX,
            bedY = scene.printer.bedY,
            maxZ = scene.printer.maxZ,
            settings = settings,
            profiles = profiles,
        )

        fun readFrom(file: File): SliceJob =
            DataInputStream(BufferedInputStream(file.inputStream())).use { inp ->
                require(inp.readInt() == MAGIC) { "Not a slice job file" }
                val bedX = inp.readFloat(); val bedY = inp.readFloat(); val maxZ = inp.readFloat()
                val settings = LinkedHashMap<String, String>()
                repeat(inp.readInt()) { settings[inp.readUTF()] = inp.readUTF() }
                val profiles = List(inp.readInt()) {
                    val bytes = ByteArray(inp.readInt())
                    inp.readFully(bytes)
                    bytes.decodeToString()
                }
                val objects = List(inp.readInt()) {
                    val name = inp.readUTF()
                    val tris = FloatArray(inp.readInt())
                    for (i in tris.indices) tris[i] = inp.readFloat()
                    SliceObject(name, tris)
                }
                SliceJob(objects, bedX, bedY, maxZ, settings, profiles)
            }
    }
}

/** The object's triangles transformed into bed coordinates. */
fun ModelObject.worldTriangles(): FloatArray {
    val m = transform.matrix()
    val src = mesh.positions
    val out = FloatArray(src.size)
    var i = 0
    while (i < src.size) {
        val p = m.transformPoint(Vec3(src[i], src[i + 1], src[i + 2]))
        out[i] = p.x; out[i + 1] = p.y; out[i + 2] = p.z
        i += 3
    }
    return out
}
