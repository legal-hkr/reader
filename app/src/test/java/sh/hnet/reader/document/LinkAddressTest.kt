package sh.hnet.reader.document

import java.net.IDN
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import sh.hnet.reader.document.LinkAddress.Kind

class LinkAddressTest {
    private fun shown(text: String) = LinkAddress.of(text)?.run { "$before[$strong]$after" }

    @Test
    fun namesTheHost() {
        assertEquals("https://[example.com]/a?b=c#d", shown("https://example.com/a?b=c#d"))
        assertEquals("https://[example.com]:8080/", shown("HTTPS://example.com:8080/"))
        assertEquals("http://[www.example.com]/a", shown("www.example.com/a"))
        assertEquals("https://[example.com]", shown("  https://example.com\n"))
        assertEquals("https://[[::1]]:80/a", shown("https://[::1]:80/a"))
    }

    /** All that comes before the last @ is a name the site is given, and a backslash is a slash. */
    @Test
    fun isNotFooledByWhatLooksLikeAHost() {
        assertEquals("https://www.bank.pl@[evil.example]/", shown("https://www.bank.pl@evil.example/"))
        assertEquals("https://a@b@[evil.example]", shown("https://a@b@evil.example"))
        assertEquals("https://[evil.example]\\@www.bank.pl/", shown("https://evil.example\\@www.bank.pl/"))
        assertEquals("https://[evil.example]?@www.bank.pl/", shown("https:/\\evil.example?@www.bank.pl/"))
        // The order of letters turned around, a space, a character with no width
        assertEquals("https://[example.com]/a%E2%80%AEb%20c%E2%80%8B", shown("https://example.com/a\u202Eb c\u200B"))
    }

    /** Full-width signs, which turn into plain ones when the host is encoded, and codes, which a browser reads. */
    @Test
    fun aHostThatABrowserWouldTakeApartAnewIsNotOpened() {
        for (text in listOf("https://bank.example＠evil.example/", "https://evil.example／.bank.example", "https://evil.example？.bank.example", "https://evil.example＃.bank.example", "https://bank.example：80＠evil.example", "https://evil.example%2F.bank.example", "https://evil.example％2F.bank.example", "https://[evil.example]/", "https://" + "a".repeat(80) + "＠evil.example/")) assertNull(text, LinkAddress.of(text))
        assertEquals("https://[example.com]/＠", shown("https://ｅxample.com/＠"))
        assertEquals("http://[my_host-1.example.]:8080", shown("http://my_host-1.example.:8080"))
    }

    @Test
    fun aHostInOtherLettersIsGivenBothWays() {
        val polish = LinkAddress.of("https://zażółć.pl/jaźń")!!
        assertEquals("zażółć.pl", polish.strong)
        assertEquals("zażółć.pl", IDN.toUnicode(polish.encoded))
        assertEquals("https://${polish.encoded}/jaźń", polish.uri)
        // Already encoded in the file: shown as it is read, with a Cyrillic letter in place of the "a"
        val hidden = LinkAddress.of("https://xn--pple-43d.com")!!
        assertEquals("\u0430pple.com", hidden.strong)
        assertEquals("xn--pple-43d.com", hidden.encoded)
        assertNull(LinkAddress.of("https://Example.com")!!.encoded)
    }

    /** Letters the older rules replace, which would lead to somebody else's host. The codes are those of Python's punycode. */
    @Test
    fun aHostKeepsTheLettersBrowsersKeep() {
        for ((host, encoded) in listOf("straße.de" to "xn--strae-oqa.de", "faß.de" to "xn--fa-hia.de", "βόλος.com" to "xn--nxasmm1c.com", "www.königsgäßchen.example" to "www.xn--knigsgchen-b4a3dun.example", "żółć.straße.pl" to "xn--kda4b0koi.xn--strae-oqa.pl")) {
            val address = LinkAddress.of("https://$host/a")!!
            assertEquals(host, address.strong)
            assertEquals(encoded, address.encoded)
            assertEquals("https://$encoded/a", address.uri)
        }
        assertEquals("straße.de", LinkAddress.of("https://STRAẞE.DE")!!.strong.lowercase())
        for (text in listOf("https://straße＠evil.example/", "https://straße／.example/", "https://xn--straße.de", "https://" + "ß".repeat(70) + ".de")) assertNull(text, LinkAddress.of(text))
    }

    @Test
    fun anAddressTooLongForAnyoneIsNotOpened() {
        assertEquals("example.com", LinkAddress.of("https://example.com/" + "a".repeat(2000))!!.strong)
        assertNull(LinkAddress.of("https://example.com/" + "a".repeat(900_000)))
    }

    @Test
    fun mailAndPhone() {
        val mail = LinkAddress.of("mailto:biuro@example.com?subject=Test one")!!
        assertEquals(Kind.MAIL, mail.kind)
        assertEquals("[biuro@example.com]?subject=Test%20one", shown("mailto:biuro@example.com?subject=Test one"))
        assertEquals("mailto:biuro@example.com?subject=Test%20one", mail.uri)
        assertEquals("mailto:biuro@example.com", LinkAddress.of("biuro@example.com")!!.uri)
        val phone = LinkAddress.of("tel:+48123456789")!!
        assertEquals(Kind.PHONE, phone.kind)
        assertEquals("+48123456789", phone.copied)
        assertEquals("tel:+48221234567", LinkAddress.of("tel:+48 22 123 45 67")!!.uri)
        assertEquals("+48221234567", LinkAddress.of("tel:+48%2022%C2%A01234567")!!.copied)
    }

    @Test
    fun opensNothingElse() {
        for (text in listOf("", "file:///etc/hosts", "javascript:alert(1)", "intent://a#Intent;end", "content://media/1", "example", "https://", "https:///?a", "mailto:", "a.pdf#page=2", "market://details")) assertNull(text, LinkAddress.of(text))
    }
}
