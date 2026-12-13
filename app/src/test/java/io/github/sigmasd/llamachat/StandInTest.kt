package io.github.sigmasd.llamachat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** write_file refuses the note that stands for earlier content, which a model may copy back. */
class StandInTest {
    @Test
    fun knowsItsOwnNoteAndTheOlderOne() {
        assertTrue(isLeftOut(leftOut(3786)))
        assertTrue(isLeftOut("[3786 characters, written to the file: read_file to see them]"))
        assertTrue(isLeftOut("  [3786 characters, written to the file: read_file to see them]\n"))
    }

    @Test
    fun letsRealFilesThrough() {
        assertFalse(isLeftOut("<!DOCTYPE html><html><body><svg></svg></body></html>"))
        assertFalse(isLeftOut("[1, 2, 3]"))
        assertFalse(isLeftOut("- [ ] buy 3 characters for the file\n- [x] done"))
        assertFalse(isLeftOut("[" + "a".repeat(400) + " 12 characters the file]"))
    }
}
