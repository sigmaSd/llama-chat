package io.github.sigmasd.llamachat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/** The termux tool: its scripts, run by this computer's bash in a home folder of their own, and what the model reads. */
class TermuxTest {
    @get:Rule
    val home = TemporaryFolder()

    private class Ran(val out: String, val folder: String, val code: Int)

    private fun start(vararg arguments: String): Process {
        assumeTrue(File("/usr/bin/bash").canExecute() && File("/usr/bin/timeout").canExecute())
        return ProcessBuilder(listOf("/usr/bin/bash", "-c") + arguments).directory(home.root).apply { environment()["HOME"] = home.root.path }.start()
    }

    private fun run(command: String, folder: String = "", seconds: Int = 10, most: Int = 1000, id: String = "a"): Ran {
        val p = start(Termux.RUN, "termux", command, folder, "$seconds", id, "$most")
        val out = p.inputStream.bufferedReader().readText()
        val err = p.errorStream.bufferedReader().readText().trim()
        assertTrue(p.waitFor(20, TimeUnit.SECONDS))
        return Ran(out, err, p.exitValue())
    }

    @Test
    fun runsTheCommandAsItIs() {
        val r = run("echo \"it's \$((1 + 2))\" 'a \"b\"'; echo oops >&2")
        assertEquals("it's 3 a \"b\"\noops\n", r.out)
        assertEquals(0, r.code)
        assertEquals("", run("read x; echo \"\$x\"").out.trim()) // nothing to read: it doesn't wait
        assertEquals(3, run("exit 3").code)
        assertEquals(2, run("if").code)
    }

    @Test
    fun remembersTheFolder() {
        val r = run("mkdir -p 'my dir' && cd 'my dir'")
        assertEquals(File(home.root, "my dir").path, r.folder)
        assertEquals(r.folder, run("pwd", r.folder).out.trim())
        assertEquals(home.root.path, run("pwd", "/not/there").out.trim())
        assertEquals("/", run("cd /; exit 1").folder)
    }

    @Test
    fun cutsALongOutputInTheMiddleAndKeepsItWhole() {
        val r = run("seq 1 5000", most = 200)
        assertTrue(r.out.startsWith("1\n2\n") && r.out.trimEnd().endsWith("5000") && r.out.length < 500)
        val whole = Regex("in (\\S+\\.out) until").find(r.out)!!.groupValues[1]
        assertEquals(5000, File(whole).readLines().size)
        run("true", id = "b")
        assertEquals(listOf("a.out"), File(home.root, ".llama-chat").list()!!.toList())
    }

    @Test
    fun stopsAtItsTimeLimitWithAllItStarted() {
        val t = System.nanoTime()
        val r = run("echo first; sleep 41 & sleep 41", seconds = 1)
        assertEquals("first\n", r.out)
        assertEquals(124, r.code)
        assertTrue((System.nanoTime() - t) / 1e9 < 8)
    }

    @Test
    fun theUserStopsIt() {
        val mark = File(home.root, "later")
        val p = start(Termux.RUN, "termux", "(sleep 2; touch '$mark') & sleep 30", "", "60", "s", "1000")
        Thread.sleep(300)
        assertTrue(start(Termux.STOP, "termux", "s").waitFor(6, TimeUnit.SECONDS))
        assertTrue(p.waitFor(6, TimeUnit.SECONDS))
        Thread.sleep(2200)
        assertFalse(mark.exists())
    }

    @Test
    fun whatTheModelReads() {
        assertEquals("ok\n\n[in /home]", Termux.said("\u001B[32mok\u001B[0m\r\n", 0, 10, "/home"))
        assertEquals("100%\n\n[done]", Termux.said("10%\r50%\r100%\n", 0, 10, ""))
        assertEquals("(no output)\n\n[exit code 1]", Termux.said("", 1, 10, ""))
        assertTrue(Termux.said("x", 124, 10, "").contains("stopped after 10 seconds"))
        assertTrue(Termux.explain("RunCommandService requires `allow-external-apps` property to be set to `true`").contains(Termux.ALLOW))
    }

    @Test
    fun offUntilTurnedOnAndNeverForAgents() {
        val p = Settings()
        assertFalse(p.has("termux"))
        assertTrue("termux" in Tools.withheld(p, local = true))
        val on = p.with("termux", true)
        assertTrue(on.has("termux") && "termux" !in Tools.withheld(on, local = false))
        assertTrue("termux" in Tools.withheld(on.copy(toolsLocal = setOf("termux")), local = false))
        assertEquals(on, settingsFrom(JSONObject(on.toJson().toString())))
        assertFalse(on.with("termux", false).has("termux"))
        assertFalse("termux" in Outside.TOOLS)
    }
}
