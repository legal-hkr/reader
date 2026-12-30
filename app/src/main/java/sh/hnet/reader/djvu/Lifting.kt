package sh.hnet.reader.djvu

/**
 * One step of putting waves together (specification, 10.6.4), over the pixels whose places are multiples of a scale: every even one is lowered by what its neighbors say, then every odd one raised by them.
 *
 * The specification prints the first formula twice; the odd ones take (9 (a + b) - (c + d) + 8) / 16.
 */
internal object Lifting {
    /** Along the columns, a whole row at a time: that is the order the memory likes. */
    fun columns(plane: ShortArray, width: Int, height: Int, scale: Int) {
        val last = (height - 1) / scale
        val stride = width * scale
        for (k in 0..last + 3) {
            // The odd rows follow three behind: they need the even ones on both sides
            if (k <= last && k and 1 == 0) lower(plane, k, last, stride, width, scale)
            val odd = k - 3
            if (odd > 0 && odd and 1 == 1 && odd <= last) raise(plane, odd, last, stride, width, scale)
        }
    }

    private fun lower(plane: ShortArray, k: Int, last: Int, stride: Int, width: Int, scale: Int) {
        val at = k * stride
        if (k >= 3 && k + 3 <= last) {
            var x = 0
            while (x < width) {
                val i = at + x
                plane[i] = (plane[i] - (9 * (plane[i - stride] + plane[i + stride]) - (plane[i - 3 * stride] + plane[i + 3 * stride]) + 16 shr 5)).toShort()
                x += scale
            }
            return
        }
        var x = 0
        while (x < width) {
            val i = at + x
            val near = (if (k >= 1) plane[i - stride].toInt() else 0) + if (k + 1 <= last) plane[i + stride].toInt() else 0
            val far = (if (k >= 3) plane[i - 3 * stride].toInt() else 0) + if (k + 3 <= last) plane[i + 3 * stride].toInt() else 0
            plane[i] = (plane[i] - (9 * near - far + 16 shr 5)).toShort()
            x += scale
        }
    }

    private fun raise(plane: ShortArray, k: Int, last: Int, stride: Int, width: Int, scale: Int) {
        val at = k * stride
        var x = 0
        if (k >= 3 && k + 3 <= last) {
            while (x < width) {
                val i = at + x
                plane[i] = (plane[i] + (9 * (plane[i - stride] + plane[i + stride]) - (plane[i - 3 * stride] + plane[i + 3 * stride]) + 8 shr 4)).toShort()
                x += scale
            }
        } else if (k + 1 <= last) {
            while (x < width) {
                val i = at + x
                plane[i] = (plane[i] + (plane[i - stride] + plane[i + stride] + 1 shr 1)).toShort()
                x += scale
            }
        } else {
            while (x < width) {
                val i = at + x
                plane[i] = (plane[i] + plane[i - stride]).toShort()
                x += scale
            }
        }
    }

    /** Along the rows. The last numbers are carried from one to the next instead of being read again. */
    fun rows(plane: ShortArray, width: Int, height: Int, scale: Int) {
        val last = (width - 1) / scale
        if (last == 0) return
        var y = 0
        while (y < height) {
            row(plane, y * width, last, scale)
            y += scale
        }
    }

    private fun row(plane: ShortArray, at: Int, last: Int, scale: Int) {
        // The odd numbers around the even one, as they were: three before, one before, one after, three after
        var a = 0
        var b = 0
        var c = plane[at + scale].toInt()
        var d = if (last >= 3) plane[at + 3 * scale].toInt() else 0
        // The even ones around the odd one that comes three behind, already lowered
        var p = 0
        var q = 0
        var r = 0
        var k = 0
        while (k <= last) {
            val i = at + k * scale
            val s = (plane[i] - (9 * (b + c) - (a + d) + 16 shr 5)).toShort().toInt()
            plane[i] = s.toShort()
            if (k >= 4) {
                val odd = i - 3 * scale
                plane[odd] = (plane[odd] + if (k >= 6) 9 * (q + r) - (p + s) + 8 shr 4 else q + r + 1 shr 1).toShort()
            }
            p = q
            q = r
            r = s
            a = b
            b = c
            c = d
            d = if (k + 5 <= last) plane[i + 5 * scale].toInt() else 0
            k += 2
        }
        // What is left at the end: r is the last even one, q the one before it
        val even = last and 1.inv()
        if (even >= 2) {
            val i = at + (even - 1) * scale
            plane[i] = (plane[i] + (q + r + 1 shr 1)).toShort()
        }
        if (last and 1 == 1) {
            val i = at + last * scale
            plane[i] = (plane[i] + r).toShort()
        }
    }
}
