package com.example.bedrockobj

import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Menguji subchunk asli dari dunia Bedrock.
 *
 * Letakkan file .bin (nilai mentah value LevelDB tag 0x2F) di
 * app/src/test/resources/subchunk_samples/ dengan nama mis. v8_1.16.bin, v9_1.18.bin.
 * Jika folder kosong atau tidak ada, tes ini dilewati (bukan gagal).
 */
class ChunkDecoderSampleTest {

    @Test fun semuaSampelBisaDidekode() {
        val dir = File("src/test/resources/subchunk_samples")
        assumeTrue("folder sampel belum ada", dir.isDirectory)
        val files = dir.listFiles { f -> f.extension == "bin" }?.toList().orEmpty()
        assumeTrue("belum ada file .bin di sampel", files.isNotEmpty())

        for (f in files) {
            val sub = ChunkDecoder.decodeSubchunk(f.readBytes())
            assertEquals("${f.name}: jumlah blok", 4096, sub.entries.size)
        }
    }
}
