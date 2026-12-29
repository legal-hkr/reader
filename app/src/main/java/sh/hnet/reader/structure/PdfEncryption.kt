package sh.hnet.reader.structure

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** What a protected file allows and how its texts are read: PDF's own ("Standard") protection in all its versions, from 40-bit RC4 to 256-bit AES. */
class PdfEncryption private constructor(private val key: ByteArray, private val strings: Method, private val streams: Method, private val owner: Boolean, private val permissions: Int) {
    enum class Method { NONE, RC4, AES, AES_256 }

    /** The owner may do everything; others what the file says. */
    val mayPrint: Boolean get() = owner || permissions and 4 != 0

    fun decryptString(bytes: ByteArray, number: Int, generation: Int): ByteArray = decrypt(strings, bytes, number, generation)

    fun decryptStream(bytes: ByteArray, number: Int, generation: Int): ByteArray = decrypt(streams, bytes, number, generation)

    fun encryptString(bytes: ByteArray, number: Int, generation: Int): ByteArray = encrypt(strings, bytes, number, generation)

    fun encryptStream(bytes: ByteArray, number: Int, generation: Int): ByteArray = encrypt(streams, bytes, number, generation)

    private fun encrypt(method: Method, bytes: ByteArray, number: Int, generation: Int): ByteArray = when (method) {
        Method.NONE -> bytes
        Method.RC4 -> rc4(objectKey(number, generation, aes = false), bytes)
        Method.AES -> sealed(objectKey(number, generation, aes = true), bytes)
        Method.AES_256 -> sealed(key, bytes)
    }

    private fun decrypt(method: Method, bytes: ByteArray, number: Int, generation: Int): ByteArray = when (method) {
        Method.NONE -> bytes
        Method.RC4 -> rc4(objectKey(number, generation, aes = false), bytes)
        Method.AES -> aes(objectKey(number, generation, aes = true), bytes)
        Method.AES_256 -> aes(key, bytes)
    }

    private fun objectKey(number: Int, generation: Int, aes: Boolean): ByteArray {
        val digest = MessageDigest.getInstance("MD5")
        digest.update(key)
        digest.update(byteArrayOf(number.toByte(), (number shr 8).toByte(), (number shr 16).toByte(), generation.toByte(), (generation shr 8).toByte()))
        if (aes) digest.update("sAlT".toByteArray())
        return digest.digest().copyOf(minOf(key.size + 5, 16))
    }

    companion object {
        /** Whether the app and the system know this kind of protection at all; the password is another matter. */
        fun isKnown(dictionary: PdfDictionary): Boolean {
            val version = dictionary.integer("V") ?: 0
            val revision = dictionary.integer("R") ?: 0
            return (dictionary["Filter"] as? PdfName)?.value == "Standard" && version in setOf(1, 2, 4, 5) && revision in 2..6 && methods(dictionary, version) != null
        }

        /** Opened with [password], the user's or the owner's; null when it is neither. */
        fun open(dictionary: PdfDictionary, id: ByteArray, password: String): PdfEncryption? {
            if (!isKnown(dictionary)) return null
            val version = dictionary.integer("V") ?: return null
            val revision = dictionary.integer("R") ?: return null
            val (strings, streams) = methods(dictionary, version) ?: return null
            val ownerEntry = (dictionary["O"] as? PdfString)?.bytes ?: return null
            val userEntry = (dictionary["U"] as? PdfString)?.bytes ?: return null
            // Written by some programs as an unsigned number
            val permissions = (dictionary["P"] as? PdfNumber)?.value?.toLong()?.toInt() ?: return null
            if (revision >= 5) return openNew(dictionary, password, revision, ownerEntry, userEntry, permissions, strings, streams)

            val length = when {
                revision == 2 -> 5
                version == 4 -> 16
                else -> ((dictionary.integer("Length") ?: 40) / 8).coerceIn(5, 16)
            }
            val withMetadata = (dictionary["EncryptMetadata"] as? PdfBoolean)?.value != false
            if (ownerEntry.size < 32 || userEntry.size < 16) return null
            fun userKey(padded: ByteArray): ByteArray? {
                val digest = MessageDigest.getInstance("MD5")
                digest.update(padded)
                digest.update(ownerEntry, 0, 32)
                digest.update(byteArrayOf(permissions.toByte(), (permissions shr 8).toByte(), (permissions shr 16).toByte(), (permissions shr 24).toByte()))
                digest.update(id)
                if (revision >= 4 && !withMetadata) digest.update(ByteArray(4) { -1 })
                var key = digest.digest().copyOf(length)
                if (revision >= 3) repeat(50) { key = md5(key).copyOf(length) }
                val expected = if (revision == 2) rc4(key, PADDING) else (0..19).fold(md5(PADDING + id)) { value, round -> rc4(key.mixedWith(round), value) }
                val compared = if (revision == 2) 32 else 16
                return key.takeIf { userEntry.size >= compared && expected.copyOf(compared).contentEquals(userEntry.copyOf(compared)) }
            }
            for (bytes in listOf(password.toByteArray(Charsets.ISO_8859_1), password.toByteArray(Charsets.UTF_8)).distinctBy { it.toList() }) {
                // The owner's password hides the user's
                var digest = md5(padded(bytes))
                // Unlike with the user's, all of it goes into every round
                if (revision >= 3) repeat(50) { digest = md5(digest) }
                val key = digest.copyOf(length)
                val hidden = ownerEntry.copyOf(32)
                val user = if (revision == 2) rc4(key, hidden) else (19 downTo 0).fold(hidden) { value, round -> rc4(key.mixedWith(round), value) }
                userKey(user)?.let { return PdfEncryption(it, strings, streams, owner = true, permissions) }
                userKey(padded(bytes))?.let { return PdfEncryption(it, strings, streams, owner = false, permissions) }
            }
            return null
        }

        private fun openNew(dictionary: PdfDictionary, password: String, revision: Int, owner: ByteArray, user: ByteArray, permissions: Int, strings: Method, streams: Method): PdfEncryption? {
            if (owner.size < 48 || user.size < 48) return null
            val bytes = password.toByteArray(Charsets.UTF_8).let { it.copyOf(minOf(it.size, 127)) }
            fun hash(salt: ByteArray, more: ByteArray) = if (revision == 5) sha256(bytes + salt + more) else hash(bytes, salt, more)
            fun key(entry: String, salt: ByteArray, more: ByteArray): ByteArray? =
                (dictionary[entry] as? PdfString)?.bytes?.takeIf { it.size >= 32 }?.let { aesBlocks(hash(salt, more), ByteArray(16), it.copyOf(32)) }
            val userBytes = user.copyOf(48)
            if (hash(owner.copyOfRange(32, 40), userBytes).contentEquals(owner.copyOf(32))) {
                return key("OE", owner.copyOfRange(40, 48), userBytes)?.let { PdfEncryption(it, strings, streams, owner = true, permissions) }
            }
            if (hash(user.copyOfRange(32, 40), ByteArray(0)).contentEquals(user.copyOf(32))) {
                return key("UE", user.copyOfRange(40, 48), ByteArray(0))?.let { PdfEncryption(it, strings, streams, owner = false, permissions) }
            }
            return null
        }

        /** The hash of revision 6 (ISO 32000-2, algorithm 2.B). */
        private fun hash(password: ByteArray, salt: ByteArray, more: ByteArray): ByteArray {
            var key = sha256(password + salt + more)
            var round = 0
            while (true) {
                val block = password + key + more
                val repeated = ByteArray(block.size * 64) { block[it % block.size] }
                val encrypted = Cipher.getInstance("AES/CBC/NoPadding").run {
                    init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, 0, 16, "AES"), IvParameterSpec(key, 16, 16))
                    doFinal(repeated)
                }
                val algorithm = when (encrypted.take(16).sumOf { it.toInt() and 0xFF } % 3) {
                    0 -> "SHA-256"
                    1 -> "SHA-384"
                    else -> "SHA-512"
                }
                key = MessageDigest.getInstance(algorithm).digest(encrypted)
                round++
                if (round >= 64 && (encrypted.last().toInt() and 0xFF) <= round - 32) return key.copyOf(32)
            }
        }

        /** How strings and streams are encrypted; null for a way nobody has described. */
        private fun methods(dictionary: PdfDictionary, version: Int): Pair<Method, Method>? {
            if (version < 4) return Method.RC4 to Method.RC4
            val filters = dictionary["CF"] as? PdfDictionary
            fun method(entry: String): Method? {
                val name = (dictionary[entry] as? PdfName)?.value ?: "Identity"
                if (name == "Identity") return Method.NONE
                return when (((filters?.get(name) as? PdfDictionary)?.get("CFM") as? PdfName)?.value) {
                    "None" -> Method.NONE
                    "V2" -> Method.RC4
                    "AESV2" -> Method.AES
                    "AESV3" -> Method.AES_256
                    else -> null
                }
            }
            return (method("StrF") ?: return null) to (method("StmF") ?: return null)
        }

        private fun PdfDictionary.integer(key: String): Int? = (this[key] as? PdfNumber)?.value?.toInt()

        private fun padded(password: ByteArray): ByteArray = (password + PADDING).copyOf(32)

        private fun ByteArray.mixedWith(round: Int) = ByteArray(size) { (this[it].toInt() xor round).toByte() }

        private fun md5(bytes: ByteArray): ByteArray = MessageDigest.getInstance("MD5").digest(bytes)

        private fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

        private fun rc4(key: ByteArray, bytes: ByteArray): ByteArray {
            val state = IntArray(256) { it }
            fun swap(a: Int, b: Int) {
                val kept = state[a]
                state[a] = state[b]
                state[b] = kept
            }
            var j = 0
            for (i in 0..255) {
                j = (j + state[i] + (key[i % key.size].toInt() and 0xFF)) and 0xFF
                swap(i, j)
            }
            var a = 0
            var b = 0
            return ByteArray(bytes.size) {
                a = (a + 1) and 0xFF
                b = (b + state[a]) and 0xFF
                swap(a, b)
                (bytes[it].toInt() xor state[(state[a] + state[b]) and 0xFF]).toByte()
            }
        }

        /** The first 16 bytes are the start value, the last byte says how much of the end is padding. */
        private fun aes(key: ByteArray, bytes: ByteArray): ByteArray {
            val length = (bytes.size - 16) / 16 * 16
            if (length <= 0) return ByteArray(0)
            val plain = aesBlocks(key, bytes.copyOf(16), bytes.copyOfRange(16, 16 + length))
            val padding = plain.last().toInt()
            return if (padding in 1..16) plain.copyOf(plain.size - padding) else plain
        }

        /** The start value, a new one each time, stands before what it begins. */
        private fun sealed(key: ByteArray, bytes: ByteArray): ByteArray {
            val start = ByteArray(16).also(SecureRandom()::nextBytes)
            return start + Cipher.getInstance("AES/CBC/PKCS5Padding").run {
                init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(start))
                doFinal(bytes)
            }
        }

        private fun aesBlocks(key: ByteArray, start: ByteArray, bytes: ByteArray): ByteArray = Cipher.getInstance("AES/CBC/NoPadding").run {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(start))
            doFinal(bytes)
        }

        private val PADDING = intArrayOf(
            0x28, 0xBF, 0x4E, 0x5E, 0x4E, 0x75, 0x8A, 0x41, 0x64, 0x00, 0x4E, 0x56, 0xFF, 0xFA, 0x01, 0x08,
            0x2E, 0x2E, 0x00, 0xB6, 0xD0, 0x68, 0x3E, 0x80, 0x2F, 0x0C, 0xA9, 0xFE, 0x64, 0x53, 0x69, 0x7A,
        ).map { it.toByte() }.toByteArray()
    }
}
