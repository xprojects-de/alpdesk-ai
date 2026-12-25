package de.alpdesk.mail;

import io.micronaut.core.annotation.Nullable;
import org.jsoup.parser.Parser;

import java.time.Instant;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A received mail as text - one layout wherever the mail comes from (decided 21 December 2026): a message of a mailbox
 * store (its mail.txt), an .eml and an Outlook .msg read as documents. The header block (From, To, Cc when there is
 * one, Date, Subject), a blank line, the text - the first text part, its HTML as text when it has no plain one -, then
 * whatever the reader adds: a forwarded message's own block, or the line naming the attachments not read.
 */
public final class MailText {

    /** Where a mail's text would be, when it could not be decoded. */
    static final String UNREADABLE_TEXT = "(the text could not be read)";
    private static final Pattern CONTROL = Pattern.compile("\\p{Cntrl}");
    private static final Pattern BLOCK_START = Pattern.compile("(?i)<(script|style)\\b");
    private static final Pattern SCRIPT_END = Pattern.compile("(?i)</script\\s*>");
    private static final Pattern STYLE_END = Pattern.compile("(?i)</style\\s*>");
    /** Where a line ends in HTML: a line break, the end of a paragraph, a block, an item, a row or a heading. */
    private static final Pattern LINE_END = Pattern.compile("(?i)<(?:br|/p|/div|/li|/tr|/h[1-6])\\b[^<>]*+>");

    private final StringBuilder text = new StringBuilder();
    private boolean bodyFound;
    /** A text part of the message at hand could not be decoded - noted if none of its parts gave a text. */
    private boolean unreadable;

    /** The header block of a message; addresses as people read them, a name with umlauts not encoded. */
    public void header(String from, List<String> to, List<String> cc, @Nullable Instant date,
                       @Nullable String subject) {
        text.append("From: ").append(from).append('\n')
                .append("To: ").append(String.join(", ", to)).append('\n');
        if (!cc.isEmpty()) {
            text.append("Cc: ").append(String.join(", ", cc)).append('\n');
        }
        // no line for a mail without a date (a draft, a generated .eml): a made-up one would be read as a fact
        if (date != null) {
            text.append("Date: ").append(date).append('\n');
        }
        text.append("Subject: ").append(subject == null ? "" : subject).append('\n');
    }

    /** A message forwarded as an attachment and read: its header block follows, and its own text after it. */
    public void forwarded() {
        noteUnreadable();
        text.append("\n\n--- Forwarded message ---\n");
        bodyFound = false;
    }

    /** Whether the message at hand has its text - every later text part is left out. */
    public boolean bodyFound() {
        return bodyFound;
    }

    /**
     * The message's text - an HTML text without its tags. Only the first one counts; a blank one is none, so the
     * HTML part beside an empty plain one is read.
     */
    public void body(String body, boolean html) {
        if (bodyFound || body.isBlank()) {
            return;
        }
        text.append('\n').append(html ? withoutTags(body) : body.strip()).append('\n');
        bodyFound = true;
    }

    /** A text part that could not be decoded: noted where the text would be, if no other part gives one. */
    public void unreadableBody() {
        unreadable = true;
    }

    /** Ends the message at hand: the note, if it had a text and none could be read. */
    public void noteUnreadable() {
        if (unreadable && !bodyFound) {
            text.append('\n').append(UNREADABLE_TEXT).append('\n');
        }
        unreadable = false;
    }

    /**
     * The attachments a document of the mail does not read, by name - so a reader sees that something was attached
     * and looks it up at the source (decided 21 December 2026). No line when there are none.
     */
    public void attachmentsNotRead(List<String> names) {
        if (!names.isEmpty()) {
            text.append("\nAttachments: ").append(String.join(", ", names)).append(" - not read\n");
        }
    }

    /**
     * The whole text, ending with one line break. A mail may carry the character U+0000 (quoted-printable "=00"),
     * which the database stores in no text: replaced, as Tika does for every other document.
     */
    public String text() {
        return text.toString().replace('\u0000', '\uFFFD').strip().concat("\n");
    }

    /** An address as people read it: "Jürgen Müller <j.mueller@example.com>", the name alone or the address alone. */
    public static String address(@Nullable String name, @Nullable String email) {
        boolean named = name != null && !name.isBlank() && !name.strip().equals(email == null ? null : email.strip());
        if (email == null || email.isBlank()) {
            return named ? name.strip() : "";
        }
        return named ? name.strip() + " <" + email.strip() + ">" : email.strip();
    }

    /**
     * A file name as a mail carries it, without folders and control characters (an encoded name may hold a line break
     * or U+0000, which no database text takes) - empty when nothing is left of it.
     */
    public static String withoutFolders(String name) {
        return CONTROL.matcher(name.replace('/', '_').replace('\\', '_')).replaceAll("_").strip();
    }

    /**
     * A mail's HTML as text: a line where a paragraph, a block, an item, a row or a heading ends, other tags and script
     * and style left out, entities decoded (a German mail writes "Gr&uuml;&szlig;e").
     * Nothing is rendered and nothing the HTML points to is fetched. Anyone can send a mail, so every step is linear in
     * its length: a tag has no "<" inside (a run of "<" is no tag), and whitespace other than line breaks is one blank
     * before lines are trimmed.
     */
    static String withoutTags(String html) {
        String text = LINE_END.matcher(withoutBlocks(html)).replaceAll("\n").replaceAll("<[^<>]++>", " ")
                .replace("&nbsp;", " ");
        return Parser.unescapeEntities(text, false).replace('\u00A0', ' ')
                .replaceAll("[ \\t\\x0B\\f\\r]+", " ").replaceAll("\\s*\\n\\s*", "\n").strip();
    }

    /** Without script and style and what they hold - one never closed takes the rest of the mail with it. */
    private static String withoutBlocks(String html) {
        StringBuilder kept = new StringBuilder();
        Matcher start = BLOCK_START.matcher(html);
        int from = 0;
        while (start.find(from)) {
            kept.append(html, from, start.start()).append(' ');
            Matcher end = (start.group(1).equalsIgnoreCase("script") ? SCRIPT_END : STYLE_END).matcher(html);
            if (!end.find(start.end())) {
                return kept.toString();
            }
            from = end.end();
        }
        return kept.append(html, from, html.length()).toString();
    }
}
