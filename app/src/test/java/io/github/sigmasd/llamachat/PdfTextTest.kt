package io.github.sigmasd.llamachat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** PDFs from Chromium, LaTeX and LibreOffice (and one repacked with object streams), read as text. */
class PdfTextTest {
    private fun read(name: String): List<String> {
        val bytes = javaClass.getResourceAsStream("/pdf/$name")!!.readBytes()
        val pages = PdfText.pages(bytes)
        assertNotNull(name, pages)
        println("== $name\n" + pages!!.joinToString("\n--- page break ---\n"))
        return pages
    }

    private fun check(name: String, accents: Boolean = true) {
        val pages = read(name)
        assertEquals(name, 2, pages.size)
        val one = pages[0].replace(Regex("\\s+"), " ")
        assertTrue(name, one.contains("The quick brown fox jumps over the lazy dog."))
        if (accents) assertTrue(name, one.contains("café") || one.contains("Café"))
        assertTrue(name, pages[1].contains("Page two says hello."))
        if (name != "latex.pdf") assertTrue("$name: Arabic in reading order", one.contains("العربية نص"))
    }

    @Test fun chromium() = check("chrome.pdf")

    @Test fun latex() = check("latex.pdf")

    @Test fun libreOffice() = check("office.pdf")

    @Test fun objectStreams() = check("objstm.pdf")
}
