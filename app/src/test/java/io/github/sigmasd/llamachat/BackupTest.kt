package io.github.sigmasd.llamachat

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A backup leaves secrets out, and Add missing keeps what's here and adds what's only in the backup. */
class BackupTest {
    @Test
    fun secretsStayOut() {
        val s = Settings(
            servers = listOf(Server("pc", "http://pc:8080", "sk-secret")), mailAddress = "me@example.org", mailPassword = "app-password",
        ).toJson()
        val out = Backup.withoutSecrets(s).toString()
        assertFalse(out, out.contains("sk-secret"))
        assertFalse(out, out.contains("app-password"))
        assertTrue(out, out.contains("http://pc:8080"))
        assertTrue(out, out.contains("me@example.org"))
        // The settings themselves are left as they were.
        assertTrue(s.toString().contains("sk-secret"))
    }

    @Test
    fun backupSettingsReadBack() {
        val back = settingsFrom(Backup.withoutSecrets(Settings(servers = listOf(Server("pc", "http://pc:8080", "k")), voice = "x").toJson()))
        assertEquals("http://pc:8080", back.servers.single().baseUrl)
        assertEquals("", back.servers.single().apiKey)
        assertEquals("x", back.voice)
    }

    @Test
    fun addMissingKeepsWhatsHere() {
        val here = JSONArray().put(JSONObject().put("id", "a").put("title", "mine")).put(JSONObject().put("id", "b"))
        val there = JSONArray().put(JSONObject().put("id", "a").put("title", "theirs")).put(JSONObject().put("id", "c"))
        val out = mergeById(here, there)
        assertEquals(listOf("a", "b", "c"), (0 until out.length()).map { out.getJSONObject(it).getString("id") })
        assertEquals("mine", out.getJSONObject(0).getString("title"))
    }

    @Test
    fun describesWhatsIn() {
        assertEquals("2 artifacts, 1 chat, 3 reminders", BackupInfo(0, "0.4.9", 2, 1, 0, 3, 0).text())
        assertEquals("nothing yet", BackupInfo(0, "0.4.9", 0, 0, 0, 0, 0).text())
        val j = BackupInfo(5, "0.4.9", 2, 1, 0, 3, 4).toJson()
        assertEquals(BackupInfo(5, "0.4.9", 2, 1, 0, 3, 4), BackupInfo.from(j))
    }
}
