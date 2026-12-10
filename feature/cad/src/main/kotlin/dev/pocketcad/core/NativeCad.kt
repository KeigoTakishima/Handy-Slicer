package dev.pocketcad.core

/** JNI binding to the OpenCASCADE based geometry core (libpocketcad.so). */
object NativeCad {
    init {
        System.loadLibrary("pocketcad")
    }

    /** Builds the shape from a spec text; returns a handle (>0) or 0 on error. */
    @JvmStatic external fun build(spec: String): Long
    @JvmStatic external fun lastError(): String
    @JvmStatic external fun lastErrorFeature(): Int
    @JvmStatic external fun release(handle: Long)

    /** [xmin ymin zmin xmax ymax zmax volume area solids faces valid] */
    @JvmStatic external fun info(handle: Long): DoubleArray

    /** Object[]{ float[] tris (px py pz nx ny nz per vertex), float[] edges (segments) } */
    @JvmStatic external fun mesh(handle: Long, linDefl: Double, angDefl: Double): Array<FloatArray>

    /** Edges of the shape for picking: per edge [n, mid x y z, n points x y z]. */
    @JvmStatic external fun edges(handle: Long): FloatArray

    /** Flat faces of the shape: per face [nx ny nz, centre x y z, loops, per loop: n, n points x y z]. */
    @JvmStatic external fun faces(handle: Long): FloatArray

    /** Edges of feature [index]'s own shape (before the booleans), numbered as references use them; format of [edges]. */
    @JvmStatic external fun toolEdges(handle: Long, index: Int): FloatArray

    /** Flat faces of feature [index]'s own shape, numbered as references use them; format of [faces] (loops may be 0). */
    @JvmStatic external fun toolFaces(handle: Long, index: Int): FloatArray

    /** Returns "" on success, otherwise an error message. */
    @JvmStatic external fun exportStep(handle: Long, path: String): String
    @JvmStatic external fun exportStl(handle: Long, path: String): String
    /** 計測: picks (type 0 vertex / 1 edge / 2 face, x, y, z)... of the part; the result as JSON (see measure.h). */
    @JvmStatic external fun measure(handle: Long, picks: DoubleArray): String

    /**
     * アセンブリの拘束: the face nearest ([x], [y], [z]): [type (1 plane, 2 cylinder, 0 other), origin x y z, direction
     * x y z (a plane's outward normal / a cylinder's axis), radius].
     */
    @JvmStatic external fun faceInfo(handle: Long, x: Double, y: Double, z: Double): DoubleArray

    /**
     * 1.32 拘束: the face or edge picked near (x, y, z) (an edge within [tol] mm; [filter] 0 either, 1 faces, 2 edges):
     * [kind (1 plane, 2 axis / line), origin, direction, radius, what (0 face, 1 circle, 2 line), n, m], then the
     * face's n triangles (9 each) and m outline segments (6 each), in the part's own frame.
     */
    @JvmStatic external fun pickInfo(handle: Long, x: Double, y: Double, z: Double, tol: Double, filter: Int): DoubleArray

    /** An assembly as one shape: parts [handles] placed by [mats] (3×4 row-major, 12 per part). New handle, 0 on error. */
    @JvmStatic external fun assemble(handles: LongArray, mats: DoubleArray): Long

    /** STEP with the assembly structure: parts [handles] named [names], instances of [instPart] placed by [mats]. "" or an error. */
    @JvmStatic external fun exportStepAssembly(handles: LongArray, names: Array<String>, instPart: IntArray, mats: DoubleArray,
                                               asmName: String, path: String): String
}
