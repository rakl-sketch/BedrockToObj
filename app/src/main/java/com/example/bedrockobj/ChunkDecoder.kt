package com.example.bedrockobj

/**
 * Dekoder subchunk Minecraft Bedrock (LevelDB key tag 0x2F, format disk little-endian).
 *
 * Yang didukung:
 * - Subchunk versi 8 dan 9.
 * - Hingga 2 storage: storage 0 = terrain (dipakai sebagai [Subchunk.entries]),
 *   storage 1 = lapisan cairan/waterlogged (dipakai sebagai [Subchunk.liquid]).
 *   Storage ke-3 dan seterusnya dilewati tanpa dibaca.
 * - Bits per block: 0, 1, 2, 3, 4, 5, 6, 8, 16. Blok tidak melintasi batas word 32-bit.
 * - Palette berupa compound NBT little-endian dengan field "name" dan "states".
 *
 * Yang TIDAK didukung (melempar [UnsupportedSubchunkException]):
 * - Versi 1 dan versi lain yang tidak dikenal (format lama berbasis block ID).
 * - Storage bertanda runtime (bit 0 pada flags). Data disk tidak memakainya.
 *
 * Kesalahan data (terpotong, indeks palette di luar batas, NBT rusak) melempar
 * [SubchunkFormatException]. Blok tidak pernah diganti udara secara diam-diam.
 *
 * Urutan indeks blok: index = x * 256 + z * 16 + y, sama dengan layout Bedrock.
 */
object ChunkDecoder {

    const val BLOCKS_PER_SUBCHUNK = 4096
    private const val MAX_PALETTE_SIZE = 65_536
    private val VALID_BITS_PER_BLOCK = setOf(0, 1, 2, 3, 4, 5, 6, 8, 16)

    /** Satu entri palette: nama blok dan block states (diurutkan berdasarkan kunci). */
    class BlockEntry(val name: String, val states: Map<String, String>) {
        override fun toString(): String =
            if (states.isEmpty()) name
            else name + states.entries.joinToString(",", "[", "]") { "${it.key}=${it.value}" }
    }

    private val AIR = BlockEntry("minecraft:air", emptyMap())

    /**
     * Hasil decode satu subchunk.
     * [entries] berisi tepat 4096 blok (index x*256 + z*16 + y).
     * [liquid] null jika subchunk tidak punya lapisan cairan.
     */
    class Subchunk(
        val entries: Array<BlockEntry>,
        val liquid: Array<BlockEntry>? = null,
        val formatVersion: Int = 0,
        val yIndex: Int = 0
    ) {
        init {
            require(entries.size == BLOCKS_PER_SUBCHUNK) { "entries harus berisi $BLOCKS_PER_SUBCHUNK blok" }
            require(liquid == null || liquid.size == BLOCKS_PER_SUBCHUNK) { "liquid harus berisi $BLOCKS_PER_SUBCHUNK blok" }
        }

        /** Nama blok per posisi. Dipertahankan agar kode lain tetap berjalan. */
        val blocks: Array<String> by lazy { Array(entries.size) { entries[it].name } }
    }

    /**
     * Mendekode satu subchunk. Melempar [SubchunkFormatException] jika data tidak valid
     * dan [UnsupportedSubchunkException] jika format belum didukung.
     */
    @Throws(SubchunkFormatException::class)
    fun decodeSubchunk(data: ByteArray): Subchunk {
        if (data.isEmpty()) throw SubchunkFormatException("data subchunk kosong")
        val r = LeReader(data)
        val version = r.u8()
        val numStorages: Int
        var yIndex = 0
        when (version) {
            8 -> numStorages = r.u8()
            9 -> {
                numStorages = r.u8()
                yIndex = r.i8()
            }
            1 -> throw UnsupportedSubchunkException(
                "subchunk versi 1 (format lama berbasis block ID) belum didukung"
            )
            else -> throw UnsupportedSubchunkException("versi subchunk $version tidak dikenal")
        }

        // Subchunk tanpa storage berarti kosong (udara), ini bukan kerusakan data
        if (numStorages == 0) {
            return Subchunk(Array(BLOCKS_PER_SUBCHUNK) { AIR }, null, version, yIndex)
        }

        val terrain = readStorage(r)
        val liquid = if (numStorages >= 2) readStorage(r) else null
        return Subchunk(terrain, liquid, version, yIndex)
    }

    /** Pembacaan little-endian uint32 dari array, dipertahankan untuk kompatibilitas. */
    fun readU32LE(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or
            ((b[o + 2].toInt() and 0xFF) shl 16) or ((b[o + 3].toInt() and 0xFF) shl 24)

    private fun readStorage(r: LeReader): Array<BlockEntry> {
        val flags = r.u8()
        if ((flags and 1) != 0) {
            throw UnsupportedSubchunkException("storage bertanda runtime tidak didukung pada data disk")
        }
        val bpb = flags shr 1
        if (bpb !in VALID_BITS_PER_BLOCK) {
            throw SubchunkFormatException("bits per block $bpb tidak valid")
        }

        val indices = IntArray(BLOCKS_PER_SUBCHUNK)
        if (bpb > 0) {
            // Blok tidak melintasi batas word: floor(32 / bpb) blok per word
            val perWord = 32 / bpb
            val words = (BLOCKS_PER_SUBCHUNK + perWord - 1) / perWord
            r.need(words.toLong() * 4, "index word storage")
            val mask = (1L shl bpb) - 1
            var i = 0
            for (w in 0 until words) {
                val word = r.u32()
                var k = 0
                while (k < perWord && i < BLOCKS_PER_SUBCHUNK) {
                    indices[i++] = ((word ushr (k * bpb)) and mask).toInt()
                    k++
                }
            }
        }

        // Jumlah palette adalah int32 little-endian pada format disk (bukan varint)
        val paletteSize = r.i32()
        if (paletteSize <= 0 || paletteSize > MAX_PALETTE_SIZE) {
            throw SubchunkFormatException("jumlah palette $paletteSize tidak valid")
        }
        val palette = Array(paletteSize) { readPaletteEntry(r) }

        return Array(BLOCKS_PER_SUBCHUNK) { i ->
            val idx = indices[i]
            if (idx < 0 || idx >= palette.size) {
                throw SubchunkFormatException("indeks palette $idx di luar jumlah palette ${palette.size}")
            }
            palette[idx]
        }
    }

    private fun readPaletteEntry(r: LeReader): BlockEntry {
        val root = Nbt.readRoot(r)
        val name = root["name"] as? String
            ?: throw SubchunkFormatException("entri palette tanpa field name")
        if (name.isEmpty()) throw SubchunkFormatException("entri palette dengan nama kosong")

        val states = LinkedHashMap<String, String>()
        val rawStates = root["states"] as? Map<*, *>
        if (rawStates != null) {
            for (e in rawStates.entries.sortedBy { it.key.toString() }) {
                states[e.key.toString()] = e.value.toString()
            }
        }
        return BlockEntry(name, states)
    }
}

/** Data subchunk tidak valid (terpotong, rusak, atau nilai di luar batas). */
open class SubchunkFormatException(message: String) : RuntimeException(message)

/** Format valid tetapi belum didukung oleh dekoder ini. */
class UnsupportedSubchunkException(message: String) : SubchunkFormatException(message)

/**
 * Pembaca byte little-endian dengan pemeriksaan batas di setiap pembacaan.
 * Tidak pernah membaca melewati akhir data.
 */
internal class LeReader(private val d: ByteArray) {
    var pos = 0
        private set

    val remaining: Int get() = d.size - pos

    fun need(n: Long, what: String = "data") {
        if (n < 0 || n > remaining) {
            throw SubchunkFormatException("data terpotong saat membaca $what: butuh $n byte, tersisa $remaining")
        }
    }

    private fun readLe(n: Int): Long {
        need(n.toLong(), "$n byte")
        var v = 0L
        for (i in 0 until n) v = v or ((d[pos + i].toLong() and 0xFFL) shl (8 * i))
        pos += n
        return v
    }

    fun u8(): Int = readLe(1).toInt()

    fun i8(): Int {
        need(1, "i8")
        return d[pos++].toInt()
    }

    fun u16(): Int = readLe(2).toInt()
    fun i16(): Int = readLe(2).toInt().toShort().toInt()
    fun i32(): Int = readLe(4).toInt()
    fun u32(): Long = readLe(4)
    fun i64(): Long = readLe(8)

    fun bytes(n: Int): ByteArray {
        need(n.toLong(), "$n byte")
        val b = d.copyOfRange(pos, pos + n)
        pos += n
        return b
    }

    fun skip(n: Long) {
        need(n, "lewati")
        pos += n.toInt()
    }

    /**
     * Unsigned varint (LEB128), paling banyak [maxBytes] byte.
     * Dipakai untuk varint jaringan; palette disk tidak memakainya.
     */
    fun uVarInt(maxBytes: Int = 5): Long {
        var result = 0L
        for (i in 0 until maxBytes) {
            val b = u8()
            result = result or ((b and 0x7F).toLong() shl (7 * i))
            if ((b and 0x80) == 0) return result
        }
        throw SubchunkFormatException("varint melebihi $maxBytes byte")
    }

    /** Unsigned varint 32-bit: menolak nilai yang tidak muat dalam uint32. */
    fun uVarInt32(): Long {
        val v = uVarInt(5)
        if (v > 0xFFFF_FFFFL) throw SubchunkFormatException("varint melebihi uint32")
        return v
    }
}

/** Pembaca NBT little-endian (format disk Bedrock) dengan batas kedalaman dan ukuran. */
internal object Nbt {
    private const val TAG_END = 0
    private const val TAG_COMPOUND = 10
    private const val MAX_DEPTH = 64

    /** Membaca root compound: tipe, nama root (biasanya kosong), lalu isinya. */
    fun readRoot(r: LeReader): Map<String, Any?> {
        val type = r.u8()
        if (type != TAG_COMPOUND) throw SubchunkFormatException("NBT: root bukan compound (tipe $type)")
        readString(r)
        @Suppress("UNCHECKED_CAST")
        return readPayload(r, TAG_COMPOUND, 0) as Map<String, Any?>
    }

    private fun readString(r: LeReader): String {
        val len = r.u16()
        return String(r.bytes(len), Charsets.UTF_8)
    }

    private fun readPayload(r: LeReader, type: Int, depth: Int): Any? {
        if (depth > MAX_DEPTH) throw SubchunkFormatException("NBT: kedalaman melebihi $MAX_DEPTH")
        return when (type) {
            1 -> r.i8()
            2 -> r.i16()
            3 -> r.i32()
            4 -> r.i64()
            5 -> Float.fromBits(r.i32())
            6 -> Double.fromBits(r.i64())
            7 -> {
                val n = r.i32()
                r.need(n.toLong(), "byte array")
                r.bytes(n)
            }
            8 -> readString(r)
            9 -> {
                val elemType = r.u8()
                val n = r.i32()
                if (n < 0) throw SubchunkFormatException("NBT: panjang list negatif")
                if (elemType == TAG_END) {
                    if (n != 0) throw SubchunkFormatException("NBT: list berisi END dengan panjang $n")
                    emptyList<Any?>()
                } else {
                    // Setiap elemen minimal 1 byte, jadi n tidak boleh melebihi sisa data
                    r.need(n.toLong(), "list")
                    List(n) { readPayload(r, elemType, depth + 1) }
                }
            }
            10 -> {
                val map = LinkedHashMap<String, Any?>()
                while (true) {
                    val t = r.u8()
                    if (t == TAG_END) break
                    val name = readString(r)
                    map[name] = readPayload(r, t, depth + 1)
                }
                map
            }
            11 -> {
                val n = r.i32()
                r.skip(n.toLong() * 4)
                null
            }
            12 -> {
                val n = r.i32()
                r.skip(n.toLong() * 8)
                null
            }
            else -> throw SubchunkFormatException("NBT: tipe tag $type tidak dikenal")
        }
    }
}
