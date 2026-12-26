package com.example.bedrockobj

import java.io.BufferedWriter
import java.io.OutputStream
import kotlin.math.abs

data class Area(
    val minCX: Int, val maxCX: Int,
    val minCZ: Int, val maxCZ: Int,
    val minY: Int, val maxY: Int
)

object ObjExporter {

    private val nonSolid = setOf(
        "minecraft:air", "minecraft:water", "minecraft:flowing_water",
        "minecraft:lava", "minecraft:flowing_lava", "minecraft:glass", "minecraft:tallgrass"
    )

    fun isSolid(name: String) = name !in nonSolid && !name.contains("leaves") && !name.contains("glass")

    /** Warna deterministik dari nama blok. Nilai 0..1 per kanal. */
    fun colorOf(name: String): Triple<Float, Float, Float> {
        val h = name.hashCode()
        return Triple(
            0.3f + (abs(h) % 70) / 100f,
            0.3f + (abs(h shr 8) % 70) / 100f,
            0.3f + (abs(h shr 16) % 70) / 100f
        )
    }

    /**
     * Menulis OBJ langsung ke [out]. Sisi di tepi area dianggap terlihat.
     */
    fun export(
        area: Area,
        getBlock: (Int, Int, Int) -> String,
        out: OutputStream,
        onProgress: (Float) -> Unit
    ) {
        val w = BufferedWriter(out.writer(Charsets.UTF_8), 1 shl 16)
        w.write("# Dibuat dengan Bedrock to OBJ\n")

        val minX = area.minCX * 16
        val maxX = area.maxCX * 16 + 15
        val minZ = area.minCZ * 16
        val maxZ = area.maxCZ * 16 + 15
        val minY = area.minY
        val maxY = area.maxY

        fun inside(x: Int, y: Int, z: Int) = x in minX..maxX && y in minY..maxY && z in minZ..maxZ
        fun solidAt(x: Int, y: Int, z: Int) = inside(x, y, z) && isSolid(getBlock(x, y, z))

        val dirs = arrayOf(
            intArrayOf(1, 0, 0), intArrayOf(-1, 0, 0),
            intArrayOf(0, 1, 0), intArrayOf(0, -1, 0),
            intArrayOf(0, 0, 1), intArrayOf(0, 0, -1)
        )

        var vIndex = 1
        val totalX = maxX - minX + 1

        for (x in minX..maxX) {
            for (z in minZ..maxZ) {
                for (y in minY..maxY) {
                    val name = getBlock(x, y, z)
                    if (!isSolid(name)) continue
                    val (r, g, b) = colorOf(name)
                    for (d in dirs) {
                        if (solidAt(x + d[0], y + d[1], z + d[2])) continue
                        for (v in quadFor(x, y, z, d)) {
                            w.write("v ${v[0]} ${v[1]} ${v[2]} $r $g $b\n")
                        }
                        w.write("f $vIndex ${vIndex + 1} ${vIndex + 2} ${vIndex + 3}\n")
                        vIndex += 4
                    }
                }
            }
            onProgress((x - minX + 1).toFloat() / totalX)
        }
        w.flush()
    }

    private fun quadFor(x: Int, y: Int, z: Int, f: IntArray): Array<FloatArray> {
        val x0 = x.toFloat(); val y0 = y.toFloat(); val z0 = z.toFloat()
        val x1 = x0 + 1; val y1 = y0 + 1; val z1 = z0 + 1
        return when {
            f[0] == 1 -> arrayOf(floatArrayOf(x1, y0, z0), floatArrayOf(x1, y1, z0), floatArrayOf(x1, y1, z1), floatArrayOf(x1, y0, z1))
            f[0] == -1 -> arrayOf(floatArrayOf(x0, y0, z1), floatArrayOf(x0, y1, z1), floatArrayOf(x0, y1, z0), floatArrayOf(x0, y0, z0))
            f[1] == 1 -> arrayOf(floatArrayOf(x0, y1, z0), floatArrayOf(x0, y1, z1), floatArrayOf(x1, y1, z1), floatArrayOf(x1, y1, z0))
            f[1] == -1 -> arrayOf(floatArrayOf(x0, y0, z1), floatArrayOf(x0, y0, z0), floatArrayOf(x1, y0, z0), floatArrayOf(x1, y0, z1))
            f[2] == 1 -> arrayOf(floatArrayOf(x0, y0, z1), floatArrayOf(x1, y0, z1), floatArrayOf(x1, y1, z1), floatArrayOf(x0, y1, z1))
            else -> arrayOf(floatArrayOf(x1, y0, z0), floatArrayOf(x0, y0, z0), floatArrayOf(x0, y1, z0), floatArrayOf(x1, y1, z0))
        }
    }
}
