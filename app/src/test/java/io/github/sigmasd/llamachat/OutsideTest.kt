package io.github.sigmasd.llamachat

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What artifacts from someone else are held to: which pages are theirs, which websites they reach, which tools they may ask for. */
class OutsideTest {
    @Test
    fun pagesSharedMailedOrKeptAsSomeoneElsesAreFromOutside() {
        assertEquals(".chats/c1/Water", Outside.root(".chats/c1/Water/js/app.html"))
        assertEquals("", Outside.root(".chats/c1/page.html")) // alone: the chat's other files aren't its own
        assertEquals("from-others/ab12", Outside.root("from-others/ab12/water/index.html"))
        assertEquals("", Outside.root("mail/18f/invoice.html"))
        assertNull(Outside.root("water/index.html"))
        assertNull(Outside.root("mail/notes.html"))
    }

    @Test
    fun onlyItsWebsites() {
        val l = Limits("from-others/x", sites = setOf("api.example.com", "live.example.com:8443"))
        assertTrue(l.lets("https://api.example.com/v1?q=1"))
        assertTrue(l.lets("https://API.example.com:443/v1#a b"))
        assertTrue(l.lets("wss://live.example.com:8443/x"))
        listOf(
            "https://live.example.com/", "https://evil.example/", "https://api.example.com.evil.example/", "https://api.example.com@evil.example/",
            "https://evil.example/https://api.example.com/", "http://api.example.com/", "file:///data/x", "content://x/y", "https://api.example.com:444/", "nonsense",
        ).forEach { assertFalse(it, l.lets(it)) }
        assertTrue(l.copy(trusted = true).lets("https://evil.example/"))
    }

    @Test
    fun theHeadersNameItsWebsitesAndNoOther() {
        val none = Limits("r").headers
        assertFalse(none.toString(), none.getValue("Content-Security-Policy").contains("https:") && none.toString().contains("*;"))
        assertEquals("(response-origin \"https://${Files.HOST}/*\")", none["Connection-Allowlist"])
        val one = Limits("r", sites = setOf("api.example.com")).headers
        assertTrue(one.getValue("Content-Security-Policy").contains("https://api.example.com wss://api.example.com"))
        assertTrue(one.getValue("Connection-Allowlist").contains("\"https://api.example.com/*\""))
        assertTrue(Limits("r", trusted = true).headers.isEmpty())
        // Hugging Face sends big files from servers of another name
        val hub = Limits("r", sites = setOf("huggingface.co"))
        assertTrue(hub.headers.values.count { "https://*.hf.co" in it } == 2 && hub.lets("https://us.aws.cdn.hf.co/x?y"))
        assertFalse(hub.lets("https://evilhf.co/") || hub.lets("https://hf.co.example.com/") || Limits("r").lets("https://us.aws.cdn.hf.co/"))
    }

    @Test
    fun websitesAreFoundInTheCodeButNotLinks() {
        val code = """
            <a href="https://github.com/someone">me</a> <svg xmlns="http://www.w3.org/2000/svg">
            <script src="https://cdn.example.com/x.js"></script>
            <script>fetch(`https://api.example.com/v1?${'$'}{q}`); new WebSocket('wss://live.example.com:8443'); fetch("https://" + host)</script>
            See https://Fonts.example.com, or https://${Files.HOST}/files/x
        """
        assertEquals(setOf("cdn.example.com", "api.example.com", "live.example.com:8443", "fonts.example.com"), Outside.sites(code))
        assertEquals("evil.example", Outside.site("https://evil.example/?data=1"))
        listOf("inline", "eval", "data", "", "http://192.168.1.5/", "https://*.example/ x").forEach { assertNull(it, Outside.site(it)) }
    }

    @Test
    fun aCopiedPageIsStillTheirs() {
        fun page(vararg lines: String) = listOf(lines.joinToString("\n"))
        val a = "function total(){ return days.reduce((a, b) => a + b, 0) }"
        val b = "document.querySelector('#add').onclick = () => add(250)"
        val c = "const history = JSON.parse(llamachat.read('water/log.json'))"
        val mine = "const other = 'a line that the user has of their own here'"
        assertTrue(Outside.copied(page(a, b, "const title = 'Eau : une ligne traduite par le modèle'"), page(a, b, c)))
        assertFalse("one line taken from it", Outside.copied(page(a, mine, "$mine;", "$mine;;"), page(a, b, c)))
        assertFalse("the user's own, sent out and back", Outside.copied(page(a, b, c), page(a, b, c), page(a, b, c)))
        assertFalse(Outside.copied(page(a, b), emptyList()))
        assertFalse("short lines everyone writes", Outside.copied(page("</div>", "});"), page("</div>", "});")))
    }

    @Test
    fun theFolderAZipNamesCantLeadOut() {
        fun folder(f: String) = Outside.folder(JSONObject().put("folder", f))
        assertEquals("water", folder("water"))
        assertEquals("health/water", folder("health/water"))
        listOf("", "../notes", ".chats/c1", "from-others/ab", "a/.hidden", "x".repeat(200)).forEach { assertEquals(it, "", folder(it)) }
    }

    @Test
    fun itsPathsStayInItsFolder() {
        val l = Limits("from-others/ab")
        assertEquals("from-others/ab/water/log.json", l.inside("water/log.json"))
        assertEquals("from-others/ab/notes/private.md", l.inside("https://${Files.HOST}/files/notes/private.md"))
        assertEquals("from-others/ab/from-others/cd/x", l.inside("from-others/cd/x"))
        assertEquals("water/log.json", l.outside("from-others/ab/water/log.json"))
        assertTrue(runCatching { l.inside("../cd/x") }.isFailure)
        assertTrue(l.serves("from-others/ab/x.png"))
        listOf("from-others/abc/x", "notes/x", "from-others/ab/../cd/x", "from-others/ab").forEach { assertFalse(it, l.serves(it)) }
        // Looked at in the chat, before it's installed: its files are in the unpacked folder itself.
        val chat = Limits(".chats/c/Water", alias = "water")
        assertEquals(".chats/c/Water/log.json", chat.inside("water/log.json"))
        assertEquals("water/log.json", chat.outside(".chats/c/Water/log.json"))
        val alone = Limits(null, page = ".chats/c/page.html")
        assertTrue(alone.serves(".chats/c/page.html"))
        assertFalse(alone.serves(".chats/c/passport.pdf"))
        assertTrue(runCatching { alone.inside("x") }.isFailure)
    }

    @Test
    fun filesSkillsTasksAndTheBrowserAreNoToolsForIt() {
        listOf(
            "read_file", "write_file", "edit_file", "delete_file", "install_skill", "schedule_task", "delete_scheduled_task", "list_scheduled_tasks",
            "delete_reminders", "browse", "browser_click", "browser_type", "agent", "search_email", "read_email", "save_artifact",
        ).forEach { assertFalse(it, it in Outside.TOOLS) }
        assertTrue(Outside.TOOLS.containsAll(Outside.EACH_TIME + Outside.PRIVATE.keys + Outside.FREE))
    }

    @Test
    fun theCleanCopyHasNoneOfTheUsersData() {
        val l = Outside.limits(".publish/ab/water/index.html")!!
        assertTrue(l.demo)
        assertEquals(".publish/ab/water/log.json", l.inside("water/log.json"))
        assertTrue(l.serves(".publish/ab/water/index.html"))
        listOf("water/log.json", "notes/private.md", ".publish/abc/x").forEach { assertFalse(it, l.serves(it)) }
        // Made in a chat: the chat's folder isn't carried along.
        assertEquals("", Outside.plain(".chats/7e6aecd0"))
        assertEquals("water", Outside.plain("water"))
        // At an address of its own, which is read back as the same path.
        assertEquals("water/x.html", cleanPath("https://${Files.PUBLISH_HOST}/files/water/x.html"))
        assertNull(Publish.of("water/index.html"))
    }

    @Test
    fun theUserReadsWhatTheySayYesTo() {
        val i = Install("Water", update = false, fresh = true, sites = setOf("b.example", "a.example"))
        assertTrue(i.text, i.text.startsWith("Install “Water”, from someone else") && i.text.endsWith("It can contact: a.example, b.example"))
        assertTrue(Install("Water", update = true, fresh = true, sites = emptySet()).text.endsWith("It can't contact any website."))
        assertTrue(Install("Water", update = true, fresh = false, sites = setOf("a.example")).text.contains("now also wants to contact: a.example"))
    }
}
