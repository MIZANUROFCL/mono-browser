package app.mono.browser

/** Makes QR codes (byte mode, error correction level M), following ISO/IEC 18004. No Android classes, so it is unit tested. */
object Qr {
    private val ECC = intArrayOf(10, 16, 26, 18, 24, 16, 18, 22, 22, 26, 30, 22, 22, 24, 24, 28, 28, 26, 26, 26, 26, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28)
    private val BLOCKS = intArrayOf(1, 1, 1, 2, 2, 4, 4, 4, 5, 5, 5, 8, 9, 9, 10, 10, 11, 13, 14, 16, 17, 17, 18, 20, 21, 23, 25, 26, 28, 29, 31, 33, 35, 37, 38, 40, 43, 45, 47, 49)

    /** Rows of dark (true) and light modules, or null when [text] does not fit in any QR code. */
    fun encode(text: String): Array<BooleanArray>? {
        val data = text.toByteArray()
        val version = (1..40).firstOrNull { 4 + (if (it < 10) 8 else 16) + data.size * 8 <= dataWords(it) * 8 } ?: return null
        val best = (0..7).map { draw(version, codewords(data, version), it) }.minByOrNull(::penalty)!!
        return best
    }

    /** Modules left for data and error correction once every fixed pattern is placed. */
    private fun rawModules(v: Int): Int {
        var n = (16 * v + 128) * v + 64
        if (v >= 2) { val a = v / 7 + 2; n -= (25 * a - 10) * a - 55; if (v >= 7) n -= 36 }
        return n
    }

    private fun dataWords(v: Int) = rawModules(v) / 8 - ECC[v - 1] * BLOCKS[v - 1]

    private fun mul(x: Int, y: Int): Int {
        var z = 0
        for (i in 7 downTo 0) { z = (z shl 1) xor ((z ushr 7) * 0x11D); z = z xor (((y ushr i) and 1) * x) }
        return z
    }

    private fun codewords(data: ByteArray, v: Int): IntArray {
        val capacity = dataWords(v)
        val bits = ArrayList<Boolean>(capacity * 8)
        fun put(value: Int, n: Int) { for (i in n - 1 downTo 0) bits.add((value ushr i) and 1 == 1) }
        put(4, 4)
        put(data.size, if (v < 10) 8 else 16)
        for (b in data) put(b.toInt() and 255, 8)
        put(0, minOf(4, capacity * 8 - bits.size))
        put(0, (8 - bits.size % 8) % 8)
        var pad = 0xEC
        while (bits.size < capacity * 8) { put(pad, 8); pad = pad xor 0xEC xor 0x11 }
        val words = IntArray(capacity) { i -> (0..7).fold(0) { a, j -> (a shl 1) or (if (bits[i * 8 + j]) 1 else 0) } }

        val degree = ECC[v - 1]
        val divisor = IntArray(degree).also { it[degree - 1] = 1 }
        var root = 1
        repeat(degree) {
            for (j in 0 until degree) { divisor[j] = mul(divisor[j], root); if (j + 1 < degree) divisor[j] = divisor[j] xor divisor[j + 1] }
            root = mul(root, 2)
        }

        val count = BLOCKS[v - 1]
        val total = rawModules(v) / 8
        val short = total / count - degree
        val shortBlocks = count - total % count
        var at = 0
        val blocks = List(count) { i -> words.copyOfRange(at, at + short + if (i < shortBlocks) 0 else 1).also { at += it.size } }
        val checks = blocks.map { b ->
            val r = IntArray(degree)
            for (x in b) {
                val f = x xor r[0]
                System.arraycopy(r, 1, r, 0, degree - 1)
                r[degree - 1] = 0
                for (j in 0 until degree) r[j] = r[j] xor mul(divisor[j], f)
            }
            r
        }
        val out = ArrayList<Int>(total)
        for (i in 0..short) for (b in blocks) if (i < b.size) out.add(b[i])
        for (i in 0 until degree) for (c in checks) out.add(c[i])
        return out.toIntArray()
    }

    private fun draw(v: Int, words: IntArray, mask: Int): Array<BooleanArray> {
        val n = v * 4 + 17
        val m = Array(n) { BooleanArray(n) }
        val fixed = Array(n) { BooleanArray(n) }
        fun set(x: Int, y: Int, dark: Boolean) { if (x in 0 until n && y in 0 until n) { m[y][x] = dark; fixed[y][x] = true } }

        for (i in 0 until n) { set(6, i, i % 2 == 0); set(i, 6, i % 2 == 0) }
        for ((cx, cy) in listOf(3 to 3, n - 4 to 3, 3 to n - 4)) for (dy in -4..4) for (dx in -4..4) {
            val d = maxOf(Math.abs(dx), Math.abs(dy))
            set(cx + dx, cy + dy, d != 2 && d != 4)
        }
        if (v > 1) {
            val a = v / 7 + 2
            val step = if (v == 32) 26 else (v * 4 + a * 2 + 1) / (a * 2 - 2) * 2
            val at = IntArray(a) { if (it == 0) 6 else n - 7 - (a - 1 - it) * step }
            for (i in 0 until a) for (j in 0 until a) if (!(i == 0 && j == 0 || i == 0 && j == a - 1 || i == a - 1 && j == 0))
                for (dy in -2..2) for (dx in -2..2) set(at[i] + dx, at[j] + dy, maxOf(Math.abs(dx), Math.abs(dy)) != 1)
        }

        var r = mask // Level M is 00, so the format data is the mask alone.
        repeat(10) { r = (r shl 1) xor ((r ushr 9) * 0x537) }
        val f = ((mask shl 10) or r) xor 0x5412
        fun bit(i: Int) = (f ushr i) and 1 == 1
        for (i in 0..5) set(8, i, bit(i))
        set(8, 7, bit(6)); set(8, 8, bit(7)); set(7, 8, bit(8))
        for (i in 9..14) set(14 - i, 8, bit(i))
        for (i in 0..7) set(n - 1 - i, 8, bit(i))
        for (i in 8..14) set(8, n - 15 + i, bit(i))
        set(8, n - 8, true)
        if (v >= 7) {
            var q = v
            repeat(12) { q = (q shl 1) xor ((q ushr 11) * 0x1F25) }
            val b = (v shl 12) or q
            for (i in 0..17) { val dark = (b ushr i) and 1 == 1; set(n - 11 + i % 3, i / 3, dark); set(i / 3, n - 11 + i % 3, dark) }
        }

        var i = 0
        var right = n - 1
        while (right >= 1) {
            if (right == 6) right = 5
            for (k in 0 until n) for (j in 0..1) {
                val x = right - j
                val y = if ((right + 1) and 2 == 0) n - 1 - k else k
                if (fixed[y][x]) continue
                val dark = i < words.size * 8 && (words[i ushr 3] ushr (7 - (i and 7))) and 1 == 1
                i++
                m[y][x] = dark xor when (mask) {
                    0 -> (x + y) % 2 == 0
                    1 -> y % 2 == 0
                    2 -> x % 3 == 0
                    3 -> (x + y) % 3 == 0
                    4 -> (x / 3 + y / 2) % 2 == 0
                    5 -> x * y % 2 + x * y % 3 == 0
                    6 -> (x * y % 2 + x * y % 3) % 2 == 0
                    else -> ((x + y) % 2 + x * y % 3) % 2 == 0
                }
            }
            right -= 2
        }
        return m
    }

    /** How hard a code is to scan: long runs, solid squares and an uneven share of dark modules all add to it. */
    private fun penalty(m: Array<BooleanArray>): Int {
        val n = m.size
        var p = 0
        for (flip in 0..1) for (a in 0 until n) {
            var run = 0
            for (b in 0 until n) {
                val c = if (flip == 0) m[a][b] else m[b][a]
                run = if (b > 0 && c == (if (flip == 0) m[a][b - 1] else m[b - 1][a])) run + 1 else 1
                if (run == 5) p += 3 else if (run > 5) p++
            }
        }
        for (y in 0 until n - 1) for (x in 0 until n - 1) if (m[y][x] == m[y][x + 1] && m[y][x] == m[y + 1][x] && m[y][x] == m[y + 1][x + 1]) p += 3
        val dark = m.sumOf { r -> r.count { it } }
        return p + Math.abs(dark * 20 - n * n * 10) / (n * n) * 10
    }
}
