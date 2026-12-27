package app.vela.core.inspect

/**
 * The cell texts of an old Excel file (.xls: BIFF8 inside an OLE2 compound file), for an authority that publishes its list that
 * way. Only what a list needs: shared, inline and formula texts and numbers, sheet by sheet. No styles, so a date kept as a
 * number reads as its number. Anything that is not such a file, or is cut short, gives no sheets.
 */
internal object XlsSheets {
    /** Rows of a sheet in order; a row is its cells by column, "" where there is none. */
    class Sheet(val rows: List<List<String>>)

    private const val MAGIC = 0xE11AB1A1E011CFD0uL
    private const val END_OF_CHAIN = 0xFFFFFFFAu
    private const val MAX_CELLS = 600_000

    fun read(bytes: ByteArray): List<Sheet> = try {
        sheets(workbook(bytes))
    } catch (e: IndexOutOfBoundsException) {
        emptyList()
    } catch (e: IllegalArgumentException) {
        emptyList()
    }

    private fun u16(b: ByteArray, at: Int) = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)
    private fun i32(b: ByteArray, at: Int) = u16(b, at) or (u16(b, at + 2) shl 16)
    private fun i64(b: ByteArray, at: Int) = (i32(b, at).toLong() and 0xFFFFFFFFL) or (i32(b, at + 4).toLong() shl 32)

    /** The "Workbook" stream of the compound file. */
    private fun workbook(b: ByteArray): ByteArray {
        require(b.size > 512 && i64(b, 0).toULong() == MAGIC)
        val sector = 1 shl u16(b, 30)
        require(sector == 512 || sector == 4096)
        fun offset(n: Int) = (n + 1) * sector

        // The sectors of the allocation table: 109 in the header, the rest in a chain of their own.
        val tableSectors = ArrayList<Int>()
        for (i in 0 until 109) i32(b, 76 + i * 4).takeIf { it.toUInt() < END_OF_CHAIN }?.let { tableSectors.add(it) }
        var more = i32(b, 68)
        var left = i32(b, 72)
        while (more.toUInt() < END_OF_CHAIN && left-- > 0) {
            for (i in 0 until sector / 4 - 1) i32(b, offset(more) + i * 4).takeIf { it.toUInt() < END_OF_CHAIN }?.let { tableSectors.add(it) }
            more = i32(b, offset(more) + sector - 4)
        }
        val table = IntArray(tableSectors.size * (sector / 4))
        tableSectors.forEachIndexed { s, n -> for (i in 0 until sector / 4) table[s * (sector / 4) + i] = i32(b, offset(n) + i * 4) }

        fun chain(first: Int, size: Int): ByteArray {
            val out = java.io.ByteArrayOutputStream(maxOf(size, sector))
            var n = first
            var steps = 0
            while (n.toUInt() < END_OF_CHAIN) {
                require(steps++ <= table.size)
                out.write(b, offset(n), minOf(sector, b.size - offset(n)))
                n = table[n]
            }
            return out.toByteArray()
        }

        val directory = chain(i32(b, 48), sector)
        for (at in 0 until directory.size - 127 step 128) {
            val length = u16(directory, at + 64)
            if (length < 2 || length > 64) continue
            val name = String(directory, at, length - 2, Charsets.UTF_16LE)
            if (name != "Workbook") continue
            val size = i32(directory, at + 120)
            // A stream under 4096 bytes lives in the small-sector store, which no list is small enough to need.
            require(size >= 4096 && size <= b.size)
            return chain(i32(directory, at + 116), size).copyOf(size)
        }
        return ByteArray(0)
    }

    private class Record(val id: Int, val at: Int, val length: Int)

    private fun records(w: ByteArray, from: Int): Sequence<Record> = sequence {
        var at = from
        while (at + 4 <= w.size) {
            val length = u16(w, at + 2)
            if (at + 4 + length > w.size) break
            yield(Record(u16(w, at), at + 4, length))
            at += 4 + length
        }
    }

    /**
     * The shared texts. The table runs on into CONTINUE records, and a text cut by one starts again there with a byte saying
     * whether its letters are now one or two bytes wide.
     */
    private fun shared(w: ByteArray, parts: List<Record>): List<String> {
        var part = 0
        var at = parts[0].at + 8
        var end = parts[0].at + parts[0].length
        fun next() {
            part++
            at = parts[part].at
            end = at + parts[part].length
        }
        fun byte(): Int {
            if (at >= end) next()
            return w[at++].toInt() and 0xFF
        }
        fun short() = byte() or (byte() shl 8)
        fun skip(n: Int) {
            var left = n
            while (left > 0) {
                if (at >= end) next()
                val step = minOf(left, end - at)
                at += step
                left -= step
            }
        }
        val count = i32(w, parts[0].at + 4)
        require(count in 0..MAX_CELLS)
        val out = ArrayList<String>(count)
        repeat(count) {
            val letters = short()
            val flags = byte()
            var wide = flags and 1 != 0
            val runs = if (flags and 8 != 0) short() else 0
            val extra = if (flags and 4 != 0) short() or (short() shl 16) else 0
            val s = StringBuilder(letters)
            while (s.length < letters) {
                if (at >= end) {
                    next()
                    wide = byte() and 1 != 0
                }
                s.append(if (wide) short().toChar() else byte().toChar())
            }
            skip(runs * 4 + extra)
            out.add(s.toString())
        }
        return out
    }

    /** A text inside one record: two bytes of length, the width flag, the letters. */
    private fun inline(w: ByteArray, at: Int): String {
        val letters = u16(w, at)
        return if (w[at + 2].toInt() and 1 != 0) String(w, at + 3, letters * 2, Charsets.UTF_16LE)
        else String(w, at + 3, letters, Charsets.ISO_8859_1)
    }

    private fun number(d: Double): String = if (d == Math.rint(d) && kotlin.math.abs(d) < 1e15) d.toLong().toString() else d.toString()

    /** The packed number of RK and MULRK: 30 bits of an integer or of a double's top, optionally hundredths. */
    private fun packed(v: Int): String {
        val d = if (v and 2 != 0) (v shr 2).toDouble() else java.lang.Double.longBitsToDouble((v.toLong() and 0xFFFFFFFCL) shl 32)
        return number(if (v and 1 != 0) d / 100 else d)
    }

    private fun sheets(w: ByteArray): List<Sheet> {
        val starts = ArrayList<Int>()
        val strings = ArrayList<Record>()
        var inStrings = false
        for (r in records(w, 0)) {
            if (r.id == 0x003C && inStrings) {
                strings.add(r)
                continue
            }
            inStrings = false
            when (r.id) {
                0x0085 -> if (w[r.at + 5].toInt() == 0) starts.add(i32(w, r.at)) // a worksheet, not a chart
                0x00FC -> {
                    strings.add(r)
                    inStrings = true
                }
                0x000A -> break
            }
        }
        val texts = if (strings.isEmpty()) emptyList() else shared(w, strings)
        var cells = 0
        return starts.map { start ->
            val rows = java.util.TreeMap<Int, java.util.TreeMap<Int, String>>()
            fun put(row: Int, column: Int, value: String) {
                require(cells++ < MAX_CELLS)
                rows.getOrPut(row) { java.util.TreeMap() }[column] = value
            }
            var formula: Pair<Int, Int>? = null
            for (r in records(w, start)) {
                if (r.id == 0x000A) break
                if (r.id == 0x0207) formula?.let { put(it.first, it.second, inline(w, r.at)) }
                if (r.length < 6) continue
                val row = u16(w, r.at)
                val column = u16(w, r.at + 2)
                when (r.id) {
                    0x00FD -> texts.getOrNull(i32(w, r.at + 6))?.let { put(row, column, it) }
                    0x0204 -> put(row, column, inline(w, r.at + 6))
                    0x0203 -> put(row, column, number(java.lang.Double.longBitsToDouble(i64(w, r.at + 6))))
                    0x027E -> put(row, column, packed(i32(w, r.at + 6)))
                    0x00BD -> for (i in 0 until (r.length - 6) / 6) put(row, column + i, packed(i32(w, r.at + 6 + i * 6)))
                    0x0006 -> formula = if (u16(w, r.at + 12) == 0xFFFF) row to column else {
                        put(row, column, number(java.lang.Double.longBitsToDouble(i64(w, r.at + 6))))
                        null
                    }
                }
            }
            Sheet(rows.values.map { line -> List(line.lastKey() + 1) { line[it].orEmpty() } })
        }
    }
}
