package io.github.sigmasd.llamachat

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream

/** An artifact shared as a .zip: its files in a folder of its own with what it is, and how the model is told to install it. */
class ShareArtifactTest {
    @Test
    fun zipHoldsTheChosenFilesAndWhatItIs() {
        val dir = kotlin.io.path.createTempDirectory("share").toFile()
        try {
            File(dir, "index.html").writeText("<h1>Water</h1>")
            File(dir, "js").mkdirs()
            File(dir, "js/app.js").writeText("1")
            val info = JSONObject().put("name", "Water").put("icon", "💧").put("color", "#2266aa").put("page", "index.html")
            val out = ByteArrayOutputStream()
            writeArtifactZip(out, "Water", listOf("index.html" to File(dir, "index.html"), "js/app.js" to File(dir, "js/app.js")), info)

            val entries = mutableMapOf<String, String>()
            ZipInputStream(out.toByteArray().inputStream()).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    entries[e.name] = z.readBytes().decodeToString()
                }
            }
            assertEquals(setOf("Water/index.html", "Water/js/app.js", "Water/${Artifacts.SHARED_INFO}"), entries.keys)
            assertEquals("<h1>Water</h1>", entries["Water/index.html"])
            assertEquals("💧", JSONObject(entries["Water/${Artifacts.SHARED_INFO}"]!!).getString("icon"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun modelIsToldHowToInstallIt() {
        val note = sharedArtifactNote(".chats/abc/Water", JSONObject().put("name", "Water").put("icon", "💧").put("color", "#2266aa").put("page", "index.html"))
        assertTrue(note, note.contains("save_artifact: page .chats/abc/Water/index.html, name “Water”, icon 💧, color #2266aa."))
    }

    @Test
    fun askedWhetherItUpdatesOneOfTheSameName() {
        val info = JSONObject().put("name", "Water").put("icon", "💧").put("page", "index.html")
        assertFalse(sharedArtifactNote("f", info).contains("update"))
        assertTrue(sharedArtifactNote("f", info, listOf("a1")).contains("save_artifact with update a1"))
        assertTrue(sharedArtifactNote("f", info, listOf("a1", "b2")).contains("ids a1, b2"))
    }

    @Test
    fun badColorAndMissingPageAreLeftOut() {
        val note = sharedArtifactNote(".chats/abc/x/", JSONObject().put("name", "X").put("icon", "⭐").put("color", "red; drop"))
        assertTrue(note, note.contains("page .chats/abc/x/index.html"))
        assertFalse(note, note.contains("color"))
    }
}
