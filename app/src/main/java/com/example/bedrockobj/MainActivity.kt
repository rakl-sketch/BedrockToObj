package com.example.bedrockobj

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { App() } }
    }
}

@Composable
fun App() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var step by remember { mutableIntStateOf(0) } // 0 pilih world, 1 atur area, 2 konversi, 3 selesai
    var status by remember { mutableStateOf("Pilih file .mcworld") }
    var reader by remember { mutableStateOf<WorldReader?>(null) }
    var bounds by remember { mutableStateOf<Sel?>(null) }
    var sel by remember { mutableStateOf<Sel?>(null) }
    var minY by remember { mutableFloatStateOf(-64f) }
    var maxY by remember { mutableFloatStateOf(64f) }
    var progress by remember { mutableFloatStateOf(0f) }
    var outFile by remember { mutableStateOf<File?>(null) }

    val tiles = remember(reader) { reader?.let { MapTiles(it) } }

    val readerNow by rememberUpdatedState(reader)
    DisposableEffect(Unit) {
        onDispose {
            readerNow?.close()
            File(context.cacheDir, "world").deleteRecursively()
        }
    }

    val pickWorld = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            status = "Membaca world..."
            reader?.close()
            reader = null
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val cache = File(context.cacheDir, "world")
                    val dir = context.contentResolver.openInputStream(uri)!!.use { WorldReader.extract(it, cache) }
                    val r = WorldReader(dir)
                    r to r.listChunks()
                }
            }
            result.onSuccess { (r, list) ->
                if (list.isEmpty()) {
                    r.close()
                    status = "Tidak ada chunk overworld di world ini"
                    return@onSuccess
                }
                reader = r
                bounds = Sel(
                    list.minOf { it.x }, list.maxOf { it.x },
                    list.minOf { it.z }, list.maxOf { it.z }
                )
                sel = null
                step = 1
                status = "Ditemukan ${list.size} chunk. Gambar area di peta."
            }.onFailure { status = "Gagal membaca: ${it.message}" }
        }
    }

    val saveObj = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri: Uri? ->
        val f = outFile
        if (uri == null || f == null) return@rememberLauncherForActivityResult
        scope.launch {
            withContext(Dispatchers.IO) {
                context.contentResolver.openOutputStream(uri)?.use { o ->
                    f.inputStream().use { it.copyTo(o) }
                }
            }
            status = "File tersimpan"
        }
    }

    fun startConvert(s: Sel) {
        val r = reader ?: return
        r.skippedSubchunks.set(0)
        val y0 = minY.toInt()
        val y1 = maxY.toInt()
        scope.launch {
            step = 2
            progress = 0f
            status = "Mengonversi..."
            val file = File(context.cacheDir, "hasil.obj")
            val result = withContext(Dispatchers.Default) {
                runCatching {
                    val cache = object : LinkedHashMap<Long, Map<Int, ChunkDecoder.Subchunk>>(64, 0.75f, true) {
                        override fun removeEldestEntry(
                            eldest: MutableMap.MutableEntry<Long, Map<Int, ChunkDecoder.Subchunk>>?
                        ): Boolean = size > 32
                    }
                    val area = Area(s.minX, s.maxX, s.minZ, s.maxZ, y0, y1)
                    FileOutputStream(file).buffered(1 shl 16).use { out ->
                        ObjExporter.export(
                            area,
                            getBlock = { x, y, z ->
                                val cx = Math.floorDiv(x, 16)
                                val cz = Math.floorDiv(z, 16)
                                val subs = cache.getOrPut(tileKey(cx, cz)) {
                                    r.readSubchunks(cx, cz, Math.floorDiv(y0, 16), Math.floorDiv(y1, 16))
                                }
                                val sub = subs[Math.floorDiv(y, 16)]
                                if (sub == null) "minecraft:air"
                                else sub.blocks[Math.floorMod(x, 16) * 256 + Math.floorMod(z, 16) * 16 + Math.floorMod(y, 16)]
                            },
                            out = out,
                            onProgress = { progress = it }
                        )
                    }
                }
            }
            result.onSuccess {
                outFile = file
                progress = 1f
                step = 3
                val skipped = r.skippedSubchunks.get()
                status = "Selesai: ${"%.1f".format(file.length() / 1048576.0)} MB" +
                    if (skipped > 0) ". $skipped subchunk dilewati karena data tidak valid" else ""
            }.onFailure {
                step = 1
                status = "Gagal convert: ${it.message}"
            }
        }
    }

    Column(
        Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Bedrock to OBJ", style = MaterialTheme.typography.headlineSmall)
        Text(status)

        if (step == 0) {
            Button(onClick = { pickWorld.launch(arrayOf("*/*")) }) { Text("Pilih file .mcworld") }
        }

        val b = bounds
        if (step == 1 && b != null && tiles != null) {
            Text(
                "Cara pakai: geser satu jari di area kosong untuk membuat kotak. " +
                    "Geser di dalam kotak untuk memindahkan. Geser pegangan di tepi untuk mengubah ukuran. " +
                    "Dua jari untuk zoom dan geser peta. Tap di luar kotak untuk menghapus pilihan.",
                style = MaterialTheme.typography.bodySmall
            )

            CropMapView(
                tileSource = tiles,
                bounds = b,
                sel = sel,
                onSelChange = { sel = it }
            )

            val s = sel
            val selText = if (s == null) {
                "Belum ada area. Gambar kotak di peta."
            } else {
                "X ${s.minX} sampai ${s.maxX}, Z ${s.minZ} sampai ${s.maxZ} " +
                    "(${s.maxX - s.minX + 1} x ${s.maxZ - s.minZ + 1} chunk)"
            }
            Text(selText)
            if (s != null) {
                TextButton(onClick = { sel = null }) { Text("Hapus pilihan") }
            }

            Text("Ketinggian: Y ${minY.toInt()} sampai ${maxY.toInt()}")
            RangeSlider(
                value = minY..maxY,
                onValueChange = { minY = it.start; maxY = it.endInclusive },
                valueRange = -64f..320f
            )

            if (s != null) {
                val w = (s.maxX - s.minX + 1) * 16L
                val d = (s.maxZ - s.minZ + 1) * 16L
                val h = (maxY.toInt() - minY.toInt() + 1).toLong()
                val blocks = w * d * h
                val mb = (w * d + (w + d) * h) * 180.0 / 1048576.0
                Text("Perkiraan: ${"%,d".format(blocks)} blok. Ukuran .obj sekitar ${"%.1f".format(mb)} MB (kasar).")
                if (blocks > 50_000_000L) {
                    Text(
                        "Area ini sangat besar. Konversi bisa lama dan memakan memori. Coba perkecil area.",
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }

            Button(
                onClick = { s?.let { startConvert(it) } },
                enabled = s != null
            ) { Text("Mulai convert") }
        }

        if (step == 2) {
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
        }

        if (step == 3) {
            Button(onClick = { saveObj.launch("hasil.obj") }) { Text("Unduh file .obj") }
            TextButton(onClick = { step = 1; status = "Gambar area baru di peta." }) { Text("Pilih area lain") }
        }
    }
}
