package com.example.bedrockobj

import org.iq80.leveldb.DB
import org.iq80.leveldb.Options
import org.iq80.leveldb.impl.Iq80DBFactory
import java.io.File
import java.util.zip.ZipInputStream

data class ChunkPos(val x: Int, val z: Int)

class WorldReader(private val dbDir: File) {

    private val db: DB = Iq80DBFactory.factory.open(dbDir, Options().createIfMissing(false))

    /** Jumlah subchunk yang dilewati karena data tidak valid atau format belum didukung. */
    val skippedSubchunks = java.util.concurrent.atomic.AtomicInteger(0)

    /** Semua chunk overworld yang punya data subchunk (tag 0x2F). */
    fun listChunks(): List<ChunkPos> {
        val result = HashSet<ChunkPos>()
        db.iterator().use { it.seekToFirst()
            while (it.hasNext()) {
                val key = it.next().key
                if (key.size == 10 && key[8].toInt() == 0x2F) {
                    val x = readIntLE(key, 0)
                    val z = readIntLE(key, 4)
                    result.add(ChunkPos(x, z))
                }
            }
        }
        return result.toList().sortedWith(compareBy({ it.x }, { it.z }))
    }

    /** Ambil semua subchunk satu chunk. Mengembalikan map subY -> ChunkDecoder.Subchunk */
    fun readSubchunks(cx: Int, cz: Int, minSubY: Int, maxSubY: Int): Map<Int, ChunkDecoder.Subchunk> {
        val out = HashMap<Int, ChunkDecoder.Subchunk>()
        for (sy in minSubY..maxSubY) {
            val key = ByteArray(10)
            writeIntLE(key, 0, cx)
            writeIntLE(key, 4, cz)
            key[8] = 0x2F
            key[9] = sy.toByte()
            val raw = db.get(key) ?: continue
            // Subchunk rusak dilewati dan dihitung, supaya konversi tetap jalan dan pengguna tahu ada data hilang
            try {
                out[sy] = ChunkDecoder.decodeSubchunk(raw)
            } catch (e: SubchunkFormatException) {
                skippedSubchunks.incrementAndGet()
            }
        }
        return out
    }

    fun close() = db.close()

    companion object {
        /** Ekstrak .mcworld (zip) ke folder cache dan kembalikan folder db. */
        fun extract(zipStream: java.io.InputStream, outDir: File): File {
            outDir.deleteRecursively()
            outDir.mkdirs()
            ZipInputStream(zipStream).use { zin ->
                var entry = zin.nextEntry
                while (entry != null) {
                    val target = File(outDir, entry.name)
                    if (entry.isDirectory) target.mkdirs()
                    else {
                        target.parentFile?.mkdirs()
                        target.outputStream().use { zin.copyTo(it) }
                    }
                    entry = zin.nextEntry
                }
            }
            return File(outDir, "db").takeIf { it.exists() } ?: outDir
        }

        fun readIntLE(b: ByteArray, o: Int) =
            (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or
            ((b[o + 2].toInt() and 0xFF) shl 16) or ((b[o + 3].toInt() and 0xFF) shl 24)

        fun writeIntLE(b: ByteArray, o: Int, v: Int) {
            b[o] = v.toByte(); b[o + 1] = (v shr 8).toByte()
            b[o + 2] = (v shr 16).toByte(); b[o + 3] = (v shr 24).toByte()
        }
    }
}
