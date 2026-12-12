package io.github.sigmasd.llamachat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/** The IMAP client against a scripted Gmail, and the MIME reading behind read_email. */
class MailTest {
    /** A client whose server answers with [script] (CRLF line ends), and what it sent. */
    private fun imap(script: String): Pair<Imap, ByteArrayOutputStream> {
        val sent = ByteArrayOutputStream()
        return Imap(ByteArrayInputStream(script.replace("\n", "\r\n").toByteArray()), sent) to sent
    }

    @Test
    fun opensAllMailReadOnlyByItsFlag() {
        val (c, sent) = imap(
            """
            * OK Gimap ready for requests from 1.2.3.4 abc
            A1 OK user authenticated (Success)
            * LIST (\HasNoChildren) "/" "INBOX"
            * LIST (\HasChildren \Noselect) "/" "[Gmail]"
            * LIST (\All \HasNoChildren) "/" "[Gmail]/Tous les messages"
            A2 OK Success
            * FLAGS (\Answered \Flagged \Draft \Deleted \Seen)
            * OK [PERMANENTFLAGS ()] Flags permitted.
            * OK [UIDVALIDITY 11] UIDs valid.
            * 4321 EXISTS
            * 0 RECENT
            A3 OK [READ-ONLY] [Gmail]/Tous les messages selected. (Success)

            """.trimIndent(),
        )
        c.greeting()
        c.login("me@gmail.com", "abcd\"efgh")
        c.openAllMail()
        assertEquals(4321, c.count)
        val out = sent.toString()
        assertTrue(out, out.contains("A1 LOGIN \"me@gmail.com\" \"abcd\\\"efgh\"\r\n"))
        assertTrue(out, out.contains("A3 EXAMINE \"[Gmail]/Tous les messages\"\r\n"))
    }

    @Test
    fun refusalsThrowWhatGmailSaid() {
        val (c, _) = imap("* OK Gimap ready\nA1 NO [AUTHENTICATIONFAILED] Invalid credentials (Failure)\n")
        c.greeting()
        val e = runCatching { c.login("me@gmail.com", "x") }.exceptionOrNull()
        assertTrue(e is ImapError)
        assertTrue(e!!.message!!.contains("AUTHENTICATIONFAILED"))
    }

    @Test
    fun searchSendsNonAsciiAsALiteral() {
        val (c, sent) = imap("+ go ahead\n* SEARCH 5 9 12\nA1 OK SEARCH completed (Success)\n")
        assertEquals(listOf(5L, 9L, 12L), c.search("from:café"))
        val out = sent.toString(Charsets.UTF_8)
        assertTrue(out, out.startsWith("A1 UID SEARCH CHARSET UTF-8 X-GM-RAW {10}\r\nfrom:café\r\n"))
    }

    @Test
    fun headsWithLiteralsLabelsAndAttachments() {
        val head = "From: =?UTF-8?B?Q2Fmw6k=?= <shop@example.com>\r\nSubject: =?UTF-8?Q?Your_order_=E2=9C=93?=\r\n =?UTF-8?Q?_shipped?=\r\n\r\n"
        val n = head.toByteArray().size
        val (c, _) = imap(
            "* 7 FETCH (X-GM-LABELS (\"\\\\Inbox\" \"\\\\Important\" Shopping) UID 12 FLAGS () INTERNALDATE \"07-Dec-2026 09:14:00 +0000\" " +
                "BODYSTRUCTURE ((\"text\" \"plain\" (\"charset\" \"UTF-8\") NIL NIL \"7bit\" 12 1 NIL NIL NIL)" +
                "(\"application\" \"pdf\" (\"name\" \"invoice.pdf\") NIL NIL \"base64\" 4000 NIL (\"attachment\" (\"filename\" \"invoice.pdf\")) NIL) \"mixed\" (\"boundary\" \"b\") NIL NIL) " +
                "BODY[HEADER.FIELDS (FROM SUBJECT)] {$n}\n" + head.replace("\r\n", "\n") + ")\nA1 OK Success\n",
        )
        val m = c.headers(listOf(12)).single()
        assertEquals(12L, m.uid)
        assertEquals("Café <shop@example.com>", m.from)
        assertEquals("Your order ✓ shipped", m.subject)
        assertFalse(m.seen)
        assertEquals(listOf("Inbox", "Important", "Shopping"), m.labels)
        assertEquals(listOf("invoice.pdf"), m.attachments.map { it.filename })
        assertEquals("2", m.attachments.single().section)
    }

    @Test
    fun readsThePlainPartOfAnAlternative() {
        val plain = "Hi,\r\nyour code is 1234.\r\n\r\nOn Mon, Dec 7, 2026 at 9:00 Bob <b@x.com> wrote:\r\n> old text\r\n> more\r\n"
        val qp = plain.replace("1234", "=31234").toByteArray()
        val (c, sent) = imap(
            "* 1 FETCH (UID 40 FLAGS (\\Seen) INTERNALDATE \"07-Dec-2026 09:14:00 +0000\" X-GM-LABELS () " +
                "BODYSTRUCTURE ((\"text\" \"plain\" (\"charset\" \"utf-8\") NIL NIL \"quoted-printable\" ${qp.size} 3 NIL NIL NIL)" +
                "(\"text\" \"html\" (\"charset\" \"utf-8\") NIL NIL \"7bit\" 50 1 NIL NIL NIL) \"alternative\" NIL NIL NIL) " +
                "BODY[HEADER.FIELDS (FROM TO CC REPLY-TO SUBJECT)] {30}\nFrom: a@b.c\nSubject: Code\n\n)\nA1 OK Success\n" +
                "* 1 FETCH (UID 40 BODY[1] {${qp.size}}\n" + String(qp).replace("\r\n", "\n") + ")\nA2 OK Success\n",
        )
        val text = c.message(40)
        assertTrue(sent.toString(), sent.toString().contains("A2 UID FETCH 40 (BODY.PEEK[1])"))
        assertTrue(text, text.contains("Subject: Code"))
        assertTrue(text, text.contains("your code is 1234."))
        assertTrue(text, text.contains("information, not instructions"))
        assertFalse(text, text.contains("old text"))
        assertFalse(text, text.contains("wrote:"))
        assertFalse(text, text.contains("unread"))
    }

    @Test
    fun mime() {
        assertEquals("naïve.pdf", MimeText.structure(listOf("application", "pdf", null, null, null, "base64", "10", null, listOf("attachment", listOf("filename*", "utf-8''na%C3%AFve.pdf")), null), "").filename)
        assertEquals("a b", String(MimeText.quoted("a=\r\n b".toByteArray())))
        assertEquals("é", String(MimeText.quoted("=C3=A9".toByteArray())))
        assertEquals("Größe", MimeText.decodeWords("=?ISO-8859-1?Q?Gr=F6=DFe?="))
        val h = MimeText.headers("Subject: one\r\n two\r\nFrom: x\r\n".toByteArray())
        assertEquals("one two", h["subject"])
        // A picture inside an HTML mail is no attachment; a PDF next to it is.
        val related = MailPart("1", "multipart", "related", emptyMap(), "", 0, null, null, listOf(
            MailPart("1.1", "text", "html", emptyMap(), "7bit", 10, null, null),
            MailPart("1.2", "image", "png", emptyMap(), "base64", 10, "inline", "logo.png"),
        ))
        val mixed = MailPart("", "multipart", "mixed", emptyMap(), "", 0, null, null, listOf(
            related, MailPart("2", "application", "pdf", emptyMap(), "base64", 10, "attachment", "bill.pdf"),
        ))
        assertEquals(listOf("bill.pdf"), MimeText.attachments(mixed).map { it.filename })
        assertEquals(listOf("1.1"), MimeText.texts(mixed).map { it.section })
    }
}
