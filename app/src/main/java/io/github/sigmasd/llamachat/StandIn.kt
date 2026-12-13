package io.github.sigmasd.llamachat

/** What stands for a written file's content in the calls sent back to the model: plainly not something to write again. */
fun leftOut(n: Int) = "[left out here: $n characters, already in the file. Not content: to change the file, use edit_file, or read_file and write it whole]"

/** A model copying its earlier call writes the stand-in itself (this one or the older wording), wiping the file. */
fun isLeftOut(text: String) = text.trim().let {
    it.length < 300 && it.startsWith("[") && it.endsWith("]") && Regex("""\d+ characters""").containsMatchIn(it) && "the file" in it
}
