package app.chud.android

import android.database.sqlite.SQLiteDatabase

/** Large encrypted prompts must not become a single oversized Android CursorWindow row. */
internal fun SQLiteDatabase.readBlobChunks(table: String, column: String, where: String, arguments: Array<String>,
                                           maximum: Int = 64 * 1024 * 1024): ByteArray {
    require(table.matches(Regex("[a-z_]+")) && column.matches(Regex("[a-z_]+")))
    val size = rawQuery("SELECT length(CAST($column AS BLOB)) FROM $table WHERE $where", arguments).use {
        check(it.moveToFirst()) { "Encrypted payload is unavailable." }
        it.getLong(0).also { size -> check(size in 0..maximum.toLong()) { "Encrypted payload exceeds its limit." } }.toInt()
    }
    val bytes = ByteArray(size)
    var offset = 0
    while (offset < size) {
        val count = minOf(65536, size - offset)
        rawQuery("SELECT substr(CAST($column AS BLOB),?,?) FROM $table WHERE $where", arrayOf((offset + 1).toString(), count.toString()) + arguments).use {
            check(it.moveToFirst()) { "Encrypted payload changed while reading." }
            val part = it.getBlob(0)
            check(part.size == count)
            part.copyInto(bytes, offset)
        }
        offset += count
    }
    return bytes
}
