package io.github.sigmasd.llamachat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a page says it takes from other apps' share buttons, and which shares go to it. */
class SharesTest {
    private fun of(content: String) = Accepts.of("<!doctype html><head><meta charset=utf-8><meta name=\"llamachat-share\" content=\"$content\"></head>")

    @Test
    fun aPageSaysWhatItTakes() {
        assertEquals("text, links and pictures", of("text, link, image/*").words)
        assertEquals("pictures and PDFs", of("images pdf").words)
        assertEquals("text/csv files", of("TEXT/CSV").words)
        assertEquals("links", Accepts.of("<META content='link' name=llamachat-share />").words)
        assertTrue(of("nonsense, <b>, image/*/x").nothing)
        assertTrue(Accepts.of("<meta name=viewport content='text'>").nothing)
        assertTrue(Accepts.of("<!-- <meta name=\"llamachat-share\" content=\"text\"> -->").nothing)
        assertTrue(Accepts.of("<meta name=\"llamachat-share\">").nothing)
    }

    @Test
    fun aShareGoesOnlyToWhatTakesAllOfIt() {
        val pictures = of("image/*")
        assertTrue(pictures.takes(listOf("image/jpeg", "image/PNG"), text = false, link = false))
        assertTrue(pictures.takes(listOf("image/jpeg"), text = true, link = true)) // (with a caption)
        assertFalse(pictures.takes(listOf("image/jpeg", "application/pdf"), text = false, link = false))
        assertFalse(pictures.takes(emptyList(), text = true, link = true))
        assertTrue(of("link").takes(emptyList(), text = true, link = true))
        assertFalse(of("link").takes(emptyList(), text = true, link = false))
        assertTrue(of("text").takes(emptyList(), text = true, link = true))
        assertFalse(of("text").takes(listOf("text/plain"), text = false, link = false))
        assertTrue(of("text/csv").takes(listOf("text/csv; charset=utf-8"), text = false, link = false))
        assertTrue(of("*/*").takes(listOf("application/zip"), text = false, link = false))
        assertFalse(of("*/*").takes(emptyList(), text = true, link = false))
        assertFalse(of("text, */*").takes(emptyList(), text = false, link = false))
    }

    @Test
    fun aPageThatForgotToSayIsOfferedEverything() {
        val a = Accepts.of("<head></head><script>window.llamachat?.onShare?.(shared)</script>")
        assertTrue(a.guessed && a.takes(listOf("image/png"), text = false, link = false) && a.takes(emptyList(), text = true, link = false))
        assertTrue(Accepts.of("<script src=app.js></script>") { listOf("LC.onShare(add)") }.guessed)
        val said = Accepts.of("<meta name=\"llamachat-share\" content=\"image/*\"><script>llamachat.onShare(x)</script>")
        assertFalse(said.guessed || said.takes(emptyList(), text = true, link = false))
        assertTrue(Accepts.of("<script>llamachat.onWake(x)</script>").nothing)
    }

    @Test
    fun theShareMenusCategories() {
        assertEquals(listOf("text", "image", "any").map { "${Accepts.CATEGORY}.$it" }, of("text, link, image/png, text/csv, */*").categories.toList())
    }

    @Test
    fun theLinkInAShare() {
        assertEquals("https://a.b/c", firstLink("Look: (https://a.b/c)."))
        assertEquals(null, firstLink("hello www.a.b"))
    }
}
