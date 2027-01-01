package io.github.sigmasd.llamachat

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The gallery's list, as the model looks through it. */
class GalleryTest {
    private val json = """[
        {"slug":"card-vault","name":"Card Vault","description":"Keeps bank cards","category":"Tools","author":"a","version":1,"uses":["your model"],"sites":[]},
        {"slug":"pop-games","name":"Pop Games","description":"Nine simple\n  games for toddlers","category":"Learning","author":"b","version":3},
        {"slug":"../evil","name":"Evil"}, 5, {"name":"none"}
    ]"""

    @Test
    fun readsTheListWithoutWhatIsWrongInIt() {
        val all = shownIn(json)
        assertEquals(listOf("card-vault", "pop-games"), all.map { it.slug })
        assertEquals("Nine simple games for toddlers", all[1].description)
        assertEquals(listOf("your model"), all[0].uses)
    }

    @Test
    fun findsByWords() {
        val all = shownIn(json)
        assertEquals(listOf("pop-games"), matching(all, "a game for toddlers, please").map { it.slug })
        assertEquals(2, matching(all, "").size)
        assertEquals(0, matching(all, "weather").size)
        assertEquals(listOf("pop-games", "card-vault"), matching(all, "games learning card").map { it.slug })
    }

    @Test
    fun knowsWhichOneIsMeant() {
        val all = shownIn(json)
        for (said in listOf("pop-games", "Pop Games", "pop games", "${Gallery.SITE}a/pop-games/", "llamachat://gallery/pop-games")) assertEquals(said, "pop-games", meant(all, said)?.slug)
        assertNull(meant(all, "chess"))
        assertNull(meant(all, ""))
    }

    @Test
    fun aSkillIsToldFromAnArtifactOfItsName() {
        val all = shownIn(json) + shownIn("""[{"slug":"pop-games","description":"Plays"},{"slug":"tea-timer","description":"Times the tea"}]""", skill = true)
        for (said in listOf("skills/pop-games", "${Gallery.SITE}s/pop-games/", "llamachat://skill/pop-games")) assertEquals(said, true, meant(all, said)?.skill)
        assertEquals(false, meant(all, "pop-games")?.skill)
        assertEquals("skills/tea-timer", meant(all, "tea-timer")?.id)
        assertNull(meant(all, "skills/card-vault"))
    }

    @Test
    fun whatTheGalleryWouldntTakeOfASkill() {
        val good = "---\nname: tea-timer\ndescription: Sets a timer for the tea the user names\n---\nAsk which."
        assertEquals(emptyList<String>(), SkillPublish.problems(good, listOf("SKILL.md", "times/all.csv", "cup.png")))
        assertEquals(2, SkillPublish.problems("---\nname: Tea Timer\ndescription: short\n---", listOf("SKILL.md")).size)
        assertEquals(1, SkillPublish.problems(good, listOf("SKILL.md", "run.exe")).size)
    }

    @Test
    fun madeUpDataGoesAsTheGalleryReadsIt() {
        // what evaluateJavascript gives: a JSON list of pairs, inside a string
        val storage = Publish.entries(JSONObject.quote("""[["cards","[{\"bank\":\"Blue \u2019River\"}]"],["lang","en"]]"""))
        assertEquals(mapOf("cards" to """[{"bank":"Blue ’River"}]""", "lang" to "en"), storage)
        for (none in listOf(null, "null", "\"[]\"", "{")) assertEquals(emptyMap<String, String>(), Publish.entries(none))
        val sample = sampleData("2026-12-22", storage, mapOf("log.csv" to "mon,3"))!!
        assertEquals(setOf("day", "storage", "files"), sample.keys().asSequence().toSet())
        assertEquals("en", sample.getJSONObject("storage").getString("lang"))
        assertEquals("mon,3", sample.getJSONObject("files").getString("log.csv"))
        assertEquals("lang\nen", sampleText(sampleData("2026-12-22", mapOf("lang" to "en"), emptyMap())!!))
        assertNull(sampleData("2026-12-22", emptyMap(), emptyMap()))
    }

    @Test
    fun madeUpDataIsInTheZipBesideTheArtifact() {
        val out = java.io.ByteArrayOutputStream()
        writeArtifactZip(out, "Water", emptyList(), JSONObject().put("try", "sample"), mapOf(Publish.SAMPLE to "{}".toByteArray()))
        val zip = java.util.zip.ZipInputStream(out.toByteArray().inputStream())
        val names = generateSequence { zip.nextEntry }.map { it.name }.toList()
        assertEquals(listOf("Water/${Publish.SAMPLE}", "Water/${Artifacts.SHARED_INFO}"), names)
    }

    @Test
    fun knowsWhatIsOlderThanTheGallerys() {
        val have = mapOf("pop-games" to ("Pop Games" to 2), "card-vault" to ("Card Vault" to 1), "gone" to ("Gone" to 1), "skills/pop-games" to ("pop-games" to 1))
        val newest = mapOf("pop-games" to 3, "card-vault" to 1, "skills/pop-games" to 1)
        assertEquals(listOf(Outdated("pop-games", "Pop Games", 2, 3)), outdated(have, newest))
    }
}
