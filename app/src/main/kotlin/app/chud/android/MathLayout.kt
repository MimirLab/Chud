package app.chud.android

import io.ratex.*
import kotlinx.serialization.json.Json
import kotlin.math.abs

/** Validate primitive geometry before it reaches Canvas, including data produced by the worker. */
internal fun decodeMathLayout(source: String): DisplayList {
    require(source.length <= MAX_MATH_WIRE)
    var depth = 0; var string = false; var escaped = false
    for (c in source) {
        if (escaped) { escaped = false; continue }
        if (string && c == '\\') { escaped = true; continue }
        if (c == '"') string = !string
        if (!string) {
            if (c == '[' || c == '{') require(++depth <= 32)
            if (c == ']' || c == '}') require(--depth >= 0)
        }
    }
    require(depth == 0 && !string)
    return Json.decodeFromString(DisplayList.serializer(), source).also(::validateMathLayout)
}

internal fun validateMathLayout(layout: DisplayList) {
    fun coordinate(vararg values: Double) = require(values.all { it.isFinite() && abs(it) <= 100_000 })
    fun color(value: RaTeXColor) = require(listOf(value.r, value.g, value.b, value.a).all { it.isFinite() && it in 0f..1f })
    coordinate(layout.width, layout.height, layout.depth)
    require(layout.width in 0.0..16_384.0 && layout.height >= 0 && layout.depth >= 0 && layout.height + layout.depth <= 4096)
    require(layout.items.size <= 20_000)
    var commands = 0
    fun path(items: List<PathCommand>) {
        commands += items.size; require(commands <= 80_000)
        items.forEach { item -> when (item) {
            is PathCommand.MoveTo -> coordinate(item.x, item.y)
            is PathCommand.LineTo -> coordinate(item.x, item.y)
            is PathCommand.QuadTo -> coordinate(item.x1, item.y1, item.x, item.y)
            is PathCommand.CubicTo -> coordinate(item.x1, item.y1, item.x2, item.y2, item.x, item.y)
            PathCommand.Close -> Unit
        } }
    }
    layout.items.forEach { item -> when (item) {
        is DisplayItem.GlyphPath -> {
            coordinate(item.x, item.y, item.scale); require(item.scale in 0.0..64.0)
            require(item.font.length in 1..80 && item.font.all { it.isLetterOrDigit() || it == '-' || it == '_' })
            require(Character.isValidCodePoint(item.charCode) && item.charCode !in 0xD800..0xDFFF && item.charCode != 0)
            color(item.color); path(item.commands)
        }
        is DisplayItem.Line -> { coordinate(item.x, item.y, item.width, item.thickness); color(item.color); require(item.width >= 0 && item.thickness >= 0) }
        is DisplayItem.Rect -> { coordinate(item.x, item.y, item.width, item.height); color(item.color); require(item.width >= 0 && item.height >= 0) }
        is DisplayItem.Path -> { coordinate(item.x, item.y); color(item.color); path(item.commands) }
    } }
}
