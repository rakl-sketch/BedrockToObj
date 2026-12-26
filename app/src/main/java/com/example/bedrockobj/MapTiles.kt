package com.example.bedrockobj

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap

fun tileKey(tx: Int, tz: Int): Long = (tx.toLong() shl 32) or (tz.toLong() and 0xFFFFFFFFL)

/** Membuat gambar peta top-down. Satu piksel = satu blok. Satu tile = 16x16 chunk = 256x256 piksel. */
class MapTiles(private val reader: WorldReader) {

    private val chunkCache = object : LinkedHashMap<Long, IntArray>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, IntArray>?): Boolean = size > 512
    }

    @Synchronized
    fun build(tx: Int, tz: Int): ImageBitmap {
        val px = IntArray(256 * 256)
        for (lx in 0 until 16) for (lz in 0 until 16) {
            val cols = chunkColors(tx * 16 + lx, tz * 16 + lz)
            for (z in 0 until 16) for (x in 0 until 16) {
                px[(lz * 16 + z) * 256 + lx * 16 + x] = cols[z * 16 + x]
            }
        }
        return Bitmap.createBitmap(px, 256, 256, Bitmap.Config.ARGB_8888).asImageBitmap()
    }

    private fun chunkColors(cx: Int, cz: Int): IntArray {
        val k = tileKey(cx, cz)
        chunkCache[k]?.let { return it }

        val out = IntArray(256)
        val subs = reader.readSubchunks(cx, cz, -4, 19)
        for (lz in 0 until 16) for (lx in 0 until 16) {
            var color = 0
            var sy = 19
            loop@ while (sy >= -4) {
                val sub = subs[sy]
                if (sub != null) {
                    for (ly in 15 downTo 0) {
                        val name = sub.blocks[lx * 256 + lz * 16 + ly]
                        if (name != "minecraft:air") {
                            color = toArgb(name)
                            break@loop
                        }
                    }
                }
                sy--
            }
            out[lz * 16 + lx] = color
        }
        chunkCache[k] = out
        return out
    }

    private fun toArgb(name: String): Int {
        val (r, g, b) = ObjExporter.colorOf(name)
        return android.graphics.Color.rgb((r * 255).toInt(), (g * 255).toInt(), (b * 255).toInt())
    }
}
