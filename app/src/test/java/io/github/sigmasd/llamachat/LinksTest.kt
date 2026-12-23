package io.github.sigmasd.llamachat

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import org.junit.Assert.assertEquals
import org.junit.Test

/** The links of an answer, and of what the user wrote: what's shown, and where each goes. */
class LinksTest {
    private val style = InlineStyle(SpanStyle(), TextLinkStyles(SpanStyle())) {}

    private fun links(s: AnnotatedString) = s.getLinkAnnotations(0, s.length).map { s.text.substring(it.start, it.end) to (it.item as LinkAnnotation.Url).url }

    private fun one(text: String, shown: String, url: String, whole: String = text) {
        val s = inline(text, style)
        assertEquals(whole, s.text)
        assertEquals(listOf(shown to url), links(s))
    }

    @Test
    fun anAddressOnItsOwnIsALink() {
        val u = "https://example.com/a_b_c?x=1&y=*2*#z"
        one(u, u, u)
        one("See $u.", u, u)
        one("($u), then", u, u)
        one("<$u>", u, u, whole = u)
        one("**$u**", u, u, whole = u)
        one("`https://example.com`", "https://example.com", "https://example.com", whole = "https://example.com")
        one("at www.example.com!", "www.example.com", "https://www.example.com")
        one("https://en.wikipedia.org/wiki/Fez_(hat)", "https://en.wikipedia.org/wiki/Fez_(hat)", "https://en.wikipedia.org/wiki/Fez_(hat)")
        one("http://192.168.1.5:8080/", "http://192.168.1.5:8080/", "http://192.168.1.5:8080/")
    }

    @Test
    fun whatIsntOneStaysText() {
        for (t in listOf("https://", "https://…", "www.", "www", "hello how", "xhttps://a.b", "`curl https://a.b`".trim('`') + "")) {
            val expected = if ("curl" in t) 1 else 0
            assertEquals(t, expected, links(inline(t, style)).size)
        }
        assertEquals(0, links(inline("`curl https://a.b`", style)).size)
    }

    @Test
    fun aNamedLinkIsOneLink() {
        one("[Fez](https://en.wikipedia.org/wiki/Fez_(hat)).", "Fez", "https://en.wikipedia.org/wiki/Fez_(hat)", whole = "Fez.")
        one("[Fez](https://a.b/c \"The hat\")", "Fez", "https://a.b/c", whole = "Fez")
        one("[https://a.b/c](https://a.b/c)", "https://a.b/c", "https://a.b/c", whole = "https://a.b/c")
        one("[**bold** one](https://a.b)", "bold one", "https://a.b", whole = "bold one")
    }

    @Test
    fun theUsersWordsStayAsTyped() {
        val t = "Look at https://a.b/c_d, *really* `x`"
        val s = plainWithLinks(t, style)
        assertEquals(t, s.text)
        assertEquals(listOf("https://a.b/c_d" to "https://a.b/c_d"), links(s))
    }
}
