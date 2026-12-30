package sh.hnet.reader.djvu

/**
 * The arithmetic coder under everything that is packed in a DjVu file (specification, appendix 3): one yes or no at a time, each with a context that learns how likely it is.
 *
 * A context is a byte in an array of the caller's, 0 at first. Past the end of the data the coder reads ones, as the format has it, but not without end: a cut file throws a [DjvuFormatException].
 */
internal class ZpDecoder(private val data: ByteArray, private var at: Int = 0) {
    private var a = 0
    private var code = 0

    /** The next bits of the data, [held] of them. */
    private var buffer = 0
    private var held = 0
    private var beyond = 0

    init {
        code = next() shl 8 or next()
        fill()
    }

    private fun next(): Int {
        if (at < data.size) return data[at++].toInt() and 0xFF
        if (++beyond > MOST_BEYOND) throw DjvuFormatException("The data ended too early")
        return 0xFF
    }

    private fun fill() {
        while (held <= 24) {
            buffer = buffer shl 8 or next()
            held += 8
        }
    }

    fun decode(contexts: ByteArray, context: Int): Int {
        val state = contexts[context].toInt() and 0xFF
        val z = a + RANGES[state]
        // Nothing to move and nothing to learn: by far the most often
        if (z < 0x8000 && z <= code) {
            a = z
            return state and 1
        }
        val split = minOf(z, 0x6000 + (z + a shr 2))
        if (split > code) {
            contexts[context] = AFTER_UNLIKELY[state]
            unlikely(split)
            return state and 1 xor 1
        }
        if (a >= THRESHOLDS[state]) contexts[context] = AFTER_LIKELY[state]
        likely(split)
        return state and 1
    }

    /** A bit without a context, as BZZ has it. */
    fun decode(): Int = plain(0x8000 + (a shr 1))

    /** A bit without a context, as the wavelets have it. */
    fun decodeSign(): Int = plain(0x8000 + (3 * a shr 3))

    private fun plain(split: Int): Int {
        if (split > code) {
            unlikely(split)
            return 1
        }
        likely(split)
        return 0
    }

    private fun likely(split: Int) {
        held--
        a = split shl 1 and 0xFFFF
        code = code shl 1 and 0xFFFF or (buffer ushr held and 1)
        if (held < 16) fill()
    }

    private fun unlikely(split: Int) {
        val rest = 0x10000 - split
        a += rest
        code += rest
        val shift = (a shl 16).inv().countLeadingZeroBits()
        held -= shift
        a = a shl shift and 0xFFFF
        code = code shl shift and 0xFFFF or (buffer ushr held and (1 shl shift) - 1)
        if (held < 16) fill()
    }

    private companion object {
        const val MOST_BEYOND = 32

        // Every state there can be: those past the table are never reached
        val RANGES = IntArray(256) { 0x8000 }
        val THRESHOLDS = IntArray(256)
        val AFTER_LIKELY = ByteArray(256)
        val AFTER_UNLIKELY = ByteArray(256)

        /** Table 9 of the specification: for each state how much an expected answer takes off the interval, from where on it changes the state, and the states after an expected and after an unexpected answer. */
        const val TABLE = """
    8000:0000:84:145 8000:0000:3:4 8000:0000:4:3 6bbd:10a5:5:1 6bbd:10a5:6:2 5d45:1f28:7:3 5d45:1f28:8:4 51b9:2bd3:9:5 51b9:2bd3:10:6 4813:36e3:11:7
    4813:36e3:12:8 3fd5:408c:13:9 3fd5:408c:14:10 38b1:48fd:15:11 38b1:48fd:16:12 3275:505d:17:13 3275:505d:18:14 2cfd:56d0:19:15 2cfd:56d0:20:16 2825:5c71:21:17
    2825:5c71:22:18 23ab:615b:23:19 23ab:615b:24:20 1f87:65a5:25:21 1f87:65a5:26:22 1bbb:6962:27:23 1bbb:6962:28:24 1845:6ca2:29:25 1845:6ca2:30:26 1523:6f74:31:27
    1523:6f74:32:28 1253:71e6:33:29 1253:71e6:34:30 0fcf:7404:35:31 0fcf:7404:36:32 0d95:75d6:37:33 0d95:75d6:38:34 0b9d:7768:39:35 0b9d:7768:40:36 09e3:78c2:41:37
    09e3:78c2:42:38 0861:79ea:43:39 0861:79ea:44:40 0711:7ae7:45:41 0711:7ae7:46:42 05f1:7bbe:47:43 05f1:7bbe:48:44 04f9:7c75:49:45 04f9:7c75:50:46 0425:7d0f:51:47
    0425:7d0f:52:48 0371:7d91:53:49 0371:7d91:54:50 02d9:7dfe:55:51 02d9:7dfe:56:52 0259:7e5a:57:53 0259:7e5a:58:54 01ed:7ea6:59:55 01ed:7ea6:60:56 0193:7ee6:61:57
    0193:7ee6:62:58 0149:7f1a:63:59 0149:7f1a:64:60 010b:7f45:65:61 010b:7f45:66:62 00d5:7f6b:67:63 00d5:7f6b:68:64 00a5:7f8d:69:65 00a5:7f8d:70:66 007b:7faa:71:67
    007b:7faa:72:68 0057:7fc3:73:69 0057:7fc3:74:70 003b:7fd7:75:71 003b:7fd7:76:72 0023:7fe7:77:73 0023:7fe7:78:74 0013:7ff2:79:75 0013:7ff2:80:76 0007:7ffa:81:77
    0007:7ffa:82:78 0001:7fff:81:79 0001:7fff:82:80 5695:0000:9:85 24ee:0000:86:226 8000:0000:5:6 0d30:0000:88:176 481a:0000:89:143 0481:0000:90:138 3579:0000:91:141
    017a:0000:92:112 24ef:0000:93:135 007b:0000:94:104 1978:0000:95:133 0028:0000:96:100 10ca:0000:97:129 000d:0000:82:98 0b5d:0000:99:127 0034:0000:76:72 078a:0000:101:125
    00a0:0000:70:102 050f:0000:103:123 0117:0000:66:60 0358:0000:105:121 01ea:0000:106:110 0234:0000:107:119 0144:0000:66:108 0173:0000:109:117 0234:0000:60:54 00f5:0000:111:115
    0353:0000:56:48 00a1:0000:69:113 05c5:0000:114:134 011a:0000:65:59 03cf:0000:116:132 01aa:0000:61:55 0285:0000:118:130 0286:0000:57:51 01ab:0000:120:128 03d3:0000:53:47
    011a:0000:122:126 05c5:0000:49:41 00ba:0000:124:62 08ad:0000:43:37 007a:0000:72:66 0ccc:0000:39:31 01eb:0000:60:54 1302:0000:33:25 02e6:0000:56:50 1b81:0000:29:131
    045e:0000:52:46 24ef:0000:23:17 0690:0000:48:40 2865:0000:23:15 09de:0000:42:136 3987:0000:137:7 0dc8:0000:38:32 2c99:0000:21:139 10ca:0000:140:172 3b5f:0000:15:9
    0b5d:0000:142:170 5695:0000:9:85 078a:0000:144:168 8000:0000:141:248 050f:0000:146:166 24ee:0000:147:247 0358:0000:148:164 0d30:0000:149:197 0234:0000:150:162 0481:0000:151:95
    0173:0000:152:160 017a:0000:153:173 00f5:0000:154:158 007b:0000:155:165 00a1:0000:70:156 0028:0000:157:161 011a:0000:66:60 000d:0000:81:159 01aa:0000:62:56 0034:0000:75:71
    0286:0000:58:52 00a0:0000:69:163 03d3:0000:54:48 0117:0000:65:59 05c5:0000:50:42 01ea:0000:167:171 08ad:0000:44:38 0144:0000:65:169 0ccc:0000:40:32 0234:0000:59:53
    1302:0000:34:26 0353:0000:55:47 1b81:0000:30:174 05c5:0000:175:193 24ef:0000:24:18 03cf:0000:177:191 2b74:0000:178:222 0285:0000:179:189 201d:0000:180:218 01ab:0000:181:187
    1715:0000:182:216 011a:0000:183:185 0fb7:0000:184:214 00ba:0000:69:61 0a67:0000:186:212 01eb:0000:59:53 06e7:0000:188:210 02e6:0000:55:49 0496:0000:190:208 045e:0000:51:45
    030d:0000:192:206 0690:0000:47:39 0206:0000:194:204 09de:0000:41:195 0155:0000:196:202 0dc8:0000:37:31 00e1:0000:198:200 2b74:0000:199:243 0094:0000:72:64 201d:0000:201:239
    0188:0000:62:56 1715:0000:203:237 0252:0000:58:52 0fb7:0000:205:235 0383:0000:54:48 0a67:0000:207:233 0547:0000:50:44 06e7:0000:209:231 07e2:0000:46:38 0496:0000:211:229
    0bc0:0000:40:34 030d:0000:213:227 1178:0000:36:28 0206:0000:215:225 19da:0000:30:22 0155:0000:217:223 24ef:0000:26:16 00e1:0000:219:221 320e:0000:20:220 0094:0000:71:63
    432a:0000:14:8 0188:0000:61:55 447d:0000:14:224 0252:0000:57:51 5ece:0000:8:2 0383:0000:53:47 8000:0000:228:87 0547:0000:49:43 481a:0000:230:246 07e2:0000:45:37
    3579:0000:232:244 0bc0:0000:39:33 24ef:0000:234:238 1178:0000:35:27 1978:0000:138:236 19da:0000:29:21 2865:0000:24:16 24ef:0000:25:15 3987:0000:240:8 320e:0000:19:241
    2c99:0000:22:242 432a:0000:13:7 3b5f:0000:16:10 447d:0000:13:245 5695:0000:10:2 5ece:0000:7:1 8000:0000:244:83 8000:0000:249:250 5695:0000:10:2 481a:0000:89:143
    481a:0000:230:246
        """

        init {
            TABLE.split(' ', '\n').filter { it.isNotEmpty() }.forEachIndexed { state, entry ->
                val (range, threshold, likely, unlikely) = entry.split(':')
                RANGES[state] = range.toInt(16)
                THRESHOLDS[state] = threshold.toInt(16)
                AFTER_LIKELY[state] = likely.toInt().toByte()
                AFTER_UNLIKELY[state] = unlikely.toInt().toByte()
            }
        }
    }
}
