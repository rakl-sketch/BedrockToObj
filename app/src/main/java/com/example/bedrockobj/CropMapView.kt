package com.example.bedrockobj

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.*

/** Area dalam satuan chunk, batas inklusif. */
data class Sel(val minX: Int, val maxX: Int, val minZ: Int, val maxZ: Int)

private const val CELL = 16f

@Composable
fun CropMapView(
    tileSource: MapTiles,
    bounds: Sel,
    sel: Sel?,
    onSelChange: (Sel?) -> Unit,
    modifier: Modifier = Modifier
) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var centered by remember { mutableStateOf(false) }
    val tiles = remember(tileSource) { mutableStateMapOf<Long, ImageBitmap>() }

    val selNow by rememberUpdatedState(sel)
    val onSelNow by rememberUpdatedState(onSelChange)
    val boundsNow by rememberUpdatedState(bounds)
    val density = LocalDensity.current
    val handlePx = with(density) { 24.dp.toPx() }
    val dotPx = with(density) { 7.dp.toPx() }
    val slop = LocalViewConfiguration.current.touchSlop

    LaunchedEffect(canvasSize) {
        if (!centered && canvasSize != IntSize.Zero) {
            val cs = CELL * scale
            offset = Offset(
                canvasSize.width / 2f - (bounds.minX + bounds.maxX + 1) / 2f * cs,
                canvasSize.height / 2f - (bounds.minZ + bounds.maxZ + 1) / 2f * cs
            )
            centered = true
        }
    }

    LaunchedEffect(scale, offset, canvasSize, tileSource) {
        if (canvasSize == IntSize.Zero) return@LaunchedEffect
        val tileW = 16 * CELL * scale
        val tx0 = max(floor(-offset.x / tileW).toInt() - 1, Math.floorDiv(bounds.minX, 16))
        val tx1 = min(floor((canvasSize.width - offset.x) / tileW).toInt() + 1, Math.floorDiv(bounds.maxX, 16))
        val tz0 = max(floor(-offset.y / tileW).toInt() - 1, Math.floorDiv(bounds.minZ, 16))
        val tz1 = min(floor((canvasSize.height - offset.y) / tileW).toInt() + 1, Math.floorDiv(bounds.maxZ, 16))

        val visible = HashSet<Long>()
        for (tx in tx0..tx1) for (tz in tz0..tz1) {
            val k = tileKey(tx, tz)
            visible.add(k)
            if (!tiles.containsKey(k)) {
                val img = withContext(Dispatchers.Default) { tileSource.build(tx, tz) }
                tiles[k] = img
            }
        }
        tiles.keys.filter { it !in visible }.forEach { tiles.remove(it) }
    }

    Box(
        modifier
            .fillMaxWidth()
            .height(420.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF1B1B1B))
    ) {
        Canvas(
            Modifier
                .fillMaxSize()
                .onSizeChanged { canvasSize = it }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val startPos = down.position
                        val startSel = selNow
                        val cs = CELL * scale
                        val ox = offset.x
                        val oy = offset.y
                        val hit: Pair<Int, Int>? = startSel?.let {
                            hitTest(
                                startPos,
                                it.minX * cs + ox, it.minZ * cs + oy,
                                (it.maxX + 1) * cs + ox, (it.maxZ + 1) * cs + oy,
                                handlePx
                            )
                        }
                        var anchor: Pair<Int, Int>? = null
                        var moved = false
                        var multi = false

                        while (true) {
                            val ev = awaitPointerEvent()
                            val pressed = ev.changes.filter { it.pressed }
                            if (pressed.isEmpty()) break

                            if (pressed.size >= 2 || multi) {
                                if (!multi) {
                                    multi = true
                                    onSelNow(startSel)
                                }
                                val zoom = ev.calculateZoom()
                                val pan = ev.calculatePan()
                                val c = ev.calculateCentroid()
                                val ns = (scale * zoom).coerceIn(0.5f, 8f)
                                offset = c - (c - offset) * (ns / scale) + pan
                                scale = ns
                                ev.changes.forEach { it.consume() }
                                continue
                            }

                            val p = pressed[0].position
                            if (!moved && (p - startPos).getDistance() > slop) moved = true
                            if (!moved) continue
                            pressed[0].consume()

                            if (hit == null) {
                                val a = anchor ?: cellOf(startPos, ox, oy, cs).also { anchor = it }
                                val b = cellOf(p, ox, oy, cs)
                                onSelNow(clampSel(rectOf(a, b), boundsNow))
                            } else if (hit.first == 0 && hit.second == 0) {
                                val s = startSel
                                if (s != null) {
                                    val dx = ((p.x - startPos.x) / cs).roundToInt()
                                        .coerceIn(boundsNow.minX - s.minX, boundsNow.maxX - s.maxX)
                                    val dz = ((p.y - startPos.y) / cs).roundToInt()
                                        .coerceIn(boundsNow.minZ - s.minZ, boundsNow.maxZ - s.maxZ)
                                    onSelNow(Sel(s.minX + dx, s.maxX + dx, s.minZ + dz, s.maxZ + dz))
                                }
                            } else {
                                val s = startSel
                                if (s != null) {
                                    onSelNow(clampSel(resize(s, hit, p, ox, oy, cs), boundsNow))
                                }
                            }
                        }

                        if (!multi && !moved && hit == null) onSelNow(null)
                    }
                }
        ) {
            val cs = CELL * scale
            val ox = offset.x
            val oy = offset.y
            val tileW = 16 * cs

            val tx0 = floor(-ox / tileW).toInt() - 1
            val tx1 = floor((size.width - ox) / tileW).toInt() + 1
            val tz0 = floor(-oy / tileW).toInt() - 1
            val tz1 = floor((size.height - oy) / tileW).toInt() + 1
            val bx0 = Math.floorDiv(bounds.minX, 16); val bx1 = Math.floorDiv(bounds.maxX, 16)
            val bz0 = Math.floorDiv(bounds.minZ, 16); val bz1 = Math.floorDiv(bounds.maxZ, 16)
            for (tx in tx0..tx1) for (tz in tz0..tz1) {
                if (tx < bx0 || tx > bx1 || tz < bz0 || tz > bz1) continue
                val x = tx * tileW + ox
                val y = tz * tileW + oy
                val img = tiles[tileKey(tx, tz)]
                if (img != null) {
                    drawImage(
                        img,
                        dstOffset = IntOffset(x.roundToInt(), y.roundToInt()),
                        dstSize = IntSize(tileW.roundToInt(), tileW.roundToInt()),
                        filterQuality = FilterQuality.None
                    )
                } else {
                    drawRect(Color(0xFF2A2A2A), Offset(x, y), Size(tileW, tileW))
                }
            }

            if (cs >= 4f) {
                val gridColor = Color.White.copy(alpha = 0.12f)
                val cx0 = floor(-ox / cs).toInt()
                val cx1 = ceil((size.width - ox) / cs).toInt()
                for (cx in cx0..cx1) {
                    val x = cx * cs + ox
                    drawLine(gridColor, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1f)
                }
                val cz0 = floor(-oy / cs).toInt()
                val cz1 = ceil((size.height - oy) / cs).toInt()
                for (cz in cz0..cz1) {
                    val y = cz * cs + oy
                    drawLine(gridColor, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
                }
            }

            sel?.let { s ->
                val l = s.minX * cs + ox
                val t = s.minZ * cs + oy
                val r = (s.maxX + 1) * cs + ox
                val b = (s.maxZ + 1) * cs + oy
                drawRect(Color(0x330A84FF), Offset(l, t), Size(r - l, b - t))
                drawRect(Color(0xFF0A84FF), Offset(l, t), Size(r - l, b - t), style = Stroke(width = 3f))
                val mx = (l + r) / 2
                val my = (t + b) / 2
                for (p in listOf(
                    Offset(l, t), Offset(mx, t), Offset(r, t),
                    Offset(l, my), Offset(r, my),
                    Offset(l, b), Offset(mx, b), Offset(r, b)
                )) {
                    drawCircle(Color.White, dotPx, p)
                }
            }
        }
    }
}

private fun hitTest(p: Offset, l: Float, t: Float, r: Float, b: Float, R: Float): Pair<Int, Int>? {
    if (p.x < l - R || p.x > r + R || p.y < t - R || p.y > b + R) return null
    val c = when {
        abs(p.x - l) <= R -> -1
        abs(p.x - r) <= R -> 1
        else -> 0
    }
    val k = when {
        abs(p.y - t) <= R -> -1
        abs(p.y - b) <= R -> 1
        else -> 0
    }
    return Pair(c, k)
}

private fun cellOf(p: Offset, ox: Float, oy: Float, cs: Float): Pair<Int, Int> =
    Pair(floor((p.x - ox) / cs).toInt(), floor((p.y - oy) / cs).toInt())

private fun boundary(v: Float, o: Float, cs: Float): Int = ((v - o) / cs).roundToInt()

private fun rectOf(a: Pair<Int, Int>, b: Pair<Int, Int>) = Sel(
    min(a.first, b.first), max(a.first, b.first),
    min(a.second, b.second), max(a.second, b.second)
)

private fun resize(s: Sel, h: Pair<Int, Int>, p: Offset, ox: Float, oy: Float, cs: Float): Sel {
    var minX = s.minX
    var maxX = s.maxX
    var minZ = s.minZ
    var maxZ = s.maxZ
    if (h.first == -1) minX = min(boundary(p.x, ox, cs), s.maxX)
    if (h.first == 1) maxX = max(boundary(p.x, ox, cs) - 1, s.minX)
    if (h.second == -1) minZ = min(boundary(p.y, oy, cs), s.maxZ)
    if (h.second == 1) maxZ = max(boundary(p.y, oy, cs) - 1, s.minZ)
    return Sel(minX, maxX, minZ, maxZ)
}

private fun clampSel(s: Sel, b: Sel) = Sel(
    s.minX.coerceIn(b.minX, b.maxX), s.maxX.coerceIn(b.minX, b.maxX),
    s.minZ.coerceIn(b.minZ, b.maxZ), s.maxZ.coerceIn(b.minZ, b.maxZ)
)
