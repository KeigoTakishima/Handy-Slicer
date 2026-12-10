package io.github.keigotakishima.handyslicer.engine

/** Raw JNI entry points into libhandyslicer.so. Use [SlicerEngine] instead of calling these directly. */
internal object NativeEngine {
    init {
        System.loadLibrary("handyslicer")
    }

    @JvmStatic external fun version(): String

    @JvmStatic external fun init(tempDir: String, resourcesDir: String)

    /**
     * Blocks until the slice is done.
     * @param profilePaths flattened Bambu profile JSON files, applied in order (machine, process, filament)
     * @param meshes per object, a triangle soup in bed coordinates (9 floats per triangle)
     * @return UTF-8 JSON: {"ok":true,"layers":..,"time":"..","filament_mm":..,"filament_g":..}
     *   or {"ok":false,"error":"..","canceled":bool}
     */
    @JvmStatic external fun slice(
        names: Array<String>,
        meshes: Array<FloatArray>,
        profilePaths: Array<String>,
        configKeys: Array<String>,
        configValues: Array<String>,
        outPath: String,
    ): ByteArray

    /** UTF-8 JSON of every config option definition (type, range, choices, default). */
    @JvmStatic external fun configSchema(): ByteArray

    /** Percent (0-100) of the running slice. */
    @JvmStatic external fun progress(): Int

    /** UTF-8 description of the current slicing step. */
    @JvmStatic external fun statusText(): ByteArray

    /** Asks the running slice to stop; [slice] then returns {"canceled":true}. */
    @JvmStatic external fun cancel()
}
