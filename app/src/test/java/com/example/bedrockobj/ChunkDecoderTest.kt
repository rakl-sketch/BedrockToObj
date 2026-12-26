package com.example.bedrockobj

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * Tes dengan data yang dibangun sesuai spesifikasi format disk.
 * Data sampel asli dari dunia Bedrock ada di test resources, lihat [ChunkDecoderSampleTest].
 */
class ChunkDecoderTest {

    // ---------- helper penulis format disk ----------

    private fun le16(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte())
    private fun le32(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
    private fun str(s: String): ByteArray {
        val b = s.toByteArray(Charsets.UTF_8)
        return le16(b.size) + b
    }

    private fun paletteEntry(name: String, states: Map<String, Any> = emptyMap()): ByteArray {
        val o = ByteArrayOutputStream()
        o.write(10); o.write(le16(0))
        o.write(8); o.write(str("name")); o.write(str(name))
        o.write(10); o.write(str("states"))
        for ((k, v) in states) {
            when (v) {
                is String -> { o.write(8); o.write(str(k)); o.write(str(v)) }
                is Int -> { o.write(3); o.write(str(k)); o.write(le32(v)) }
                else -> error("tipe tidak didukung di helper")
            }
        }
        o.write(0)
        o.write(3); o.write(str("version")); o.write(le32(18100000))
        o.write(0)
        return o.toByteArray()
    }

    private fun storage(palette: List<ByteArray>, indices: IntArray, bpb: Int): ByteArray {
        val o = ByteArrayOutputStream()
        o.write(bpb shl 1)
        if (bpb > 0) {
            val perWord = 32 / bpb
            val words = (4096 + perWord - 1) / perWord
            for (w in 0 until words) {
                var word = 0L
                for (k in 0 until perWord) {
                    val i = w * perWord + k
                    if (i < 4096) word = word or (indices[i].toLong() shl (k * bpb))
                }
                o.write(le32(word.toInt()))
            }
        }
        o.write(le32(palette.size))
        palette.forEach { o.write(it) }
        return o.toByteArray()
    }

    private fun v8(vararg storages: ByteArray): ByteArray {
        val o = ByteArrayOutputStream()
        o.write(8); o.write(storages.size)
        storages.forEach { o.write(it) }
        return o.toByteArray()
    }

    private fun v9(yIndex: Int, vararg storages: ByteArray): ByteArray {
        val o = ByteArrayOutputStream()
        o.write(9); o.write(storages.size); o.write(yIndex)
        storages.forEach { o.write(it) }
        return o.toByteArray()
    }

    private fun uniform(name: String) = storage(listOf(paletteEntry(name)), IntArray(4096), 0)

    // ---------- varint ----------

    @Test fun uvarint_satuByte() {
        assertEquals(0L, LeReader(byteArrayOf(0x00)).uVarInt())
        assertEquals(127L, LeReader(byteArrayOf(0x7F)).uVarInt())
    }

    @Test fun uvarint_duaByte() {
        assertEquals(128L, LeReader(byteArrayOf(0x80.toByte(), 0x01)).uVarInt())
        assertEquals(300L, LeReader(byteArrayOf(0xAC.toByte(), 0x02)).uVarInt())
    }

    @Test fun uvarint32_maksimum() {
        val r = LeReader(byteArrayOf(-1, -1, -1, -1, 0x0F))
        assertEquals(0xFFFF_FFFFL, r.uVarInt32())
    }

    @Test fun uvarint_terpotongDanOverflow() {
        assertThrows(SubchunkFormatException::class.java) { LeReader(byteArrayOf(0x80.toByte())).uVarInt() }
        assertThrows(SubchunkFormatException::class.java) {
            LeReader(byteArrayOf(-1, -1, -1, -1, 0x1F)).uVarInt32()
        }
    }

    // ---------- subchunk ----------

    @Test fun bpbNol_semuaBlokSama() {
        val sub = ChunkDecoder.decodeSubchunk(v8(uniform("minecraft:stone")))
        assertEquals("minecraft:stone", sub.blocks[0])
        assertEquals("minecraft:stone", sub.blocks[4095])
    }

    @Test fun urutanIndeks_xzy() {
        val palette = listOf(paletteEntry("minecraft:air"), paletteEntry("minecraft:stone"))
        val idx = IntArray(4096)
        idx[1 * 256 + 2 * 16 + 3] = 1 // x=1, z=2, y=3
        val sub = ChunkDecoder.decodeSubchunk(v8(storage(palette, idx, 1)))
        assertEquals("minecraft:stone", sub.blocks[291])
        assertEquals("minecraft:air", sub.blocks[290])
        assertEquals("minecraft:air", sub.blocks[292])
    }

    @Test fun bpb3_batasWord() {
        // 3 bit, 10 blok per word: indeks harus tepat di setiap batas word
        val palette = (0 until 8).map { paletteEntry("minecraft:b$it") }
        val idx = IntArray(4096) { it % 8 }
        val sub = ChunkDecoder.decodeSubchunk(v8(storage(palette, idx, 3)))
        for (i in 0 until 4096) assertEquals("minecraft:b${i % 8}", sub.blocks[i])
    }

    @Test fun bpb5_batasWord() {
        // 5 bit, 6 blok per word, 2 bit tidak terpakai di tiap word
        val palette = (0 until 32).map { paletteEntry("minecraft:b$it") }
        val idx = IntArray(4096) { (it * 7) % 32 }
        val sub = ChunkDecoder.decodeSubchunk(v8(storage(palette, idx, 5)))
        for (i in 0 until 4096) assertEquals("minecraft:b${(i * 7) % 32}", sub.blocks[i])
    }

    @Test fun bpb16_duaBlokPerWord() {
        val palette = (0 until 300).map { paletteEntry("minecraft:b$it") }
        val idx = IntArray(4096) { it % 300 }
        val sub = ChunkDecoder.decodeSubchunk(v8(storage(palette, idx, 16)))
        for (i in 0 until 4096) assertEquals("minecraft:b${i % 300}", sub.blocks[i])
    }

    @Test fun versi9_melewatiYIndex() {
        val sub = ChunkDecoder.decodeSubchunk(v9(-1, uniform("minecraft:dirt")))
        assertEquals(9, sub.formatVersion)
        assertEquals(-1, sub.yIndex)
        assertEquals("minecraft:dirt", sub.blocks[100])
    }

    @Test fun duaStorage_lapisanCairanTerpisah() {
        val terrain = uniform("minecraft:stone")
        val liquid = storage(listOf(paletteEntry("minecraft:air"), paletteEntry("minecraft:water")), IntArray(4096) { 1 }, 1)
        val sub = ChunkDecoder.decodeSubchunk(v8(terrain, liquid))
        assertEquals("minecraft:stone", sub.blocks[0])
        assertEquals("minecraft:water", sub.liquid!![0].name)
    }

    @Test fun satuStorage_tanpaCairan() {
        assertNull(ChunkDecoder.decodeSubchunk(v8(uniform("minecraft:stone"))).liquid)
    }

    @Test fun nolStorage_kosongBukanError() {
        val sub = ChunkDecoder.decodeSubchunk(byteArrayOf(8, 0))
        assertEquals("minecraft:air", sub.blocks[0])
    }

    @Test fun blockStates_terbaca() {
        val p = paletteEntry("minecraft:oak_stairs", mapOf("facing_direction" to 2, "upside_down_bit" to "top"))
        val sub = ChunkDecoder.decodeSubchunk(v8(storage(listOf(p), IntArray(4096), 0)))
        assertEquals("minecraft:oak_stairs", sub.blocks[0])
        assertEquals(mapOf("facing_direction" to "2", "upside_down_bit" to "top"), sub.entries[0].states)
        assertEquals("minecraft:oak_stairs[facing_direction=2,upside_down_bit=top]", sub.entries[0].toString())
    }

    // ---------- kesalahan dan batas ----------

    @Test fun dataKosong() {
        assertThrows(SubchunkFormatException::class.java) { ChunkDecoder.decodeSubchunk(ByteArray(0)) }
    }

    @Test fun versiTidakDidukung() {
        assertThrows(UnsupportedSubchunkException::class.java) { ChunkDecoder.decodeSubchunk(byteArrayOf(1, 1)) }
        assertThrows(UnsupportedSubchunkException::class.java) { ChunkDecoder.decodeSubchunk(byteArrayOf(7, 1)) }
    }

    @Test fun bitsPerBlockTidakValid() {
        val bad = byteArrayOf(8, 1, (7 shl 1).toByte())
        assertThrows(SubchunkFormatException::class.java) { ChunkDecoder.decodeSubchunk(bad) }
    }

    @Test fun storageRuntimeDitolak() {
        val bad = byteArrayOf(8, 1, 1)
        assertThrows(UnsupportedSubchunkException::class.java) { ChunkDecoder.decodeSubchunk(bad) }
    }

    @Test fun indeksDiLuarPalet_bukanUdaraDiam() {
        val s = storage(listOf(paletteEntry("minecraft:stone")), IntArray(4096) { if (it == 5) 1 else 0 }, 1)
        assertThrows(SubchunkFormatException::class.java) { ChunkDecoder.decodeSubchunk(v8(s)) }
    }

    @Test fun paletteKosong() {
        val bad = byteArrayOf(8, 1, 0, 0, 0, 0, 0)
        assertThrows(SubchunkFormatException::class.java) { ChunkDecoder.decodeSubchunk(bad) }
    }

    @Test fun terpotong() {
        val full = v8(uniform("minecraft:stone"))
        assertThrows(SubchunkFormatException::class.java) {
            ChunkDecoder.decodeSubchunk(full.copyOf(full.size - 10))
        }
    }

    @Test fun namaNbtTerpotong() {
        val full = v8(storage(listOf(paletteEntry("minecraft:stone")), IntArray(4096), 0))
        // potong di tengah string nama
        val cut = full.copyOf(full.size - 20)
        assertThrows(SubchunkFormatException::class.java) { ChunkDecoder.decodeSubchunk(cut) }
    }

    @Test fun nbtRootBukanCompound() {
        val palette = byteArrayOf(8, 0, 0)
        val bad = byteArrayOf(8, 1, 0) + le32(1) + palette
        assertThrows(SubchunkFormatException::class.java) { ChunkDecoder.decodeSubchunk(bad) }
    }

    @Test fun nbtTanpaFieldName() {
        val o = ByteArrayOutputStream()
        o.write(10); o.write(le16(0)); o.write(0)
        val bad = byteArrayOf(8, 1, 0) + le32(1) + o.toByteArray()
        assertThrows(SubchunkFormatException::class.java) { ChunkDecoder.decodeSubchunk(bad) }
    }

    @Test fun readU32LE_kompatibel() {
        assertEquals(0x04030201, ChunkDecoder.readU32LE(byteArrayOf(1, 2, 3, 4), 0))
    }

    @Test fun trailingByteDiabaikan() {
        val sub = ChunkDecoder.decodeSubchunk(v8(uniform("minecraft:stone")) + byteArrayOf(0x55))
        assertEquals("minecraft:stone", sub.blocks[0])
        assertTrue(sub.entries.size == 4096)
    }
}
