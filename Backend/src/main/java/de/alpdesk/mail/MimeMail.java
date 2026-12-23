package de.alpdesk.mail;

import io.micronaut.core.annotation.Nullable;
import jakarta.mail.Address;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeUtility;
import jakarta.mail.internet.ParseException;
import org.eclipse.angus.mail.util.DecodingException;

import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A MIME message (a message of a mailbox, an .eml) read into a {@link MailText}: a part with a file name is an
 * attachment - unless it is embedded in an HTML text (a part of multipart/related after its first, a signature's logo);
 * the first text part is the message's text. A message forwarded as an attachment is either read one level deep - its
 * own header block and text follow, its attachments are the mail's - or named like any attachment.
 */
public final class MimeMail {

    /** What a reader does with an attachment: the part and its name as the mail carries it, without folders. */
    @FunctionalInterface
    public interface Attachments {
        void add(Part part, String name) throws MessagingException, IOException;
    }

    /**
     * How deep a message's parts are followed. Anyone can send a mail: each level of nested multiparts makes the mail
     * library search the rest of the mail, and thousands of levels cost minutes and then the stack - a real mail has
     * three or four (mixed, alternative, related; the same again in a forwarded message).
     */
    static final int MAX_NESTING = 20;
    public static final int MAX_BOUNDARY_LINES = 100_000;
    /** A file name in a Content-Disposition header the mail library refuses - written without quotes, with a space. */
    private static final Pattern FILE_NAME = Pattern.compile("filename\\s*=\\s*(\"([^\"]*)\"|[^;]*)", Pattern.CASE_INSENSITIVE);

    private final Attachments attachments;
    private final boolean forwardedRead;
    private final MailText text = new MailText();

    private MimeMail(Attachments attachments, boolean forwardedRead) {
        this.attachments = attachments;
        this.forwardedRead = forwardedRead;
    }

    /**
     * The message as text; its attachments go to the reader one by one, in the order of the mail. Nothing but the
     * text parts is decoded - an attachment is only named here.
     *
     * @param forwardedRead a forwarded message read (its text and attachments the mail's) or named as an attachment
     */
    public static MailText read(Message message, boolean forwardedRead, Attachments attachments)
            throws MessagingException, IOException {
        MimeMail mail = new MimeMail(attachments, forwardedRead);
        mail.header(message);
        mail.collect(message, false, 0, 0);
        mail.text.noteUnreadable();
        return mail.text;
    }

    /** The message's header block alone - of one too large to be parsed. */
    public static MailText headerOnly(Message message) throws MessagingException {
        MimeMail mail = new MimeMail((part, name) -> { }, false);
        mail.header(message);
        return mail.text;
    }

    /**
     * The mail library reads every part of a multipart at once and keeps about 300 bytes for each, however empty: a
     * mail of 50 MB made of nothing but boundary lines would take gigabytes. The lines that may be one - they start
     * with "--" - are counted before anything is parsed; a real mail has a few hundred at most. A line ends as the
     * mail library reads it: with a line feed or with a carriage return alone.
     */
    public static boolean hasTooManyParts(byte[] content) {
        int lines = 0;
        for (int i = 0; i < content.length - 1; i++) {
            boolean lineStart = i == 0 || content[i - 1] == '\n' || content[i - 1] == '\r';
            if (lineStart && content[i] == '-' && content[i + 1] == '-' && ++lines > MAX_BOUNDARY_LINES) {
                return true;
            }
        }
        return false;
    }

    /** When the message was received - or sent, for one no server has received (an .eml); 1970 without either. */
    public static Instant received(Message message) throws MessagingException {
        Instant date = date(message);
        return date == null ? Instant.EPOCH : date;
    }

    private static @Nullable Instant date(Message message) throws MessagingException {
        Date date = message.getReceivedDate() != null ? message.getReceivedDate() : message.getSentDate();
        return date == null ? null : date.toInstant().truncatedTo(ChronoUnit.SECONDS);
    }

    private void header(Message message) throws MessagingException {
        text.header(String.join(", ", from(message)), recipients(message, Message.RecipientType.TO, "To"),
                recipients(message, Message.RecipientType.CC, "Cc"), date(message), message.getSubject());
    }

    private static List<String> from(Message message) throws MessagingException {
        try {
            return addresses(message.getFrom());
        } catch (AddressException e) {
            return asWritten(message, "From");
        }
    }

    private static List<String> recipients(Message message, Message.RecipientType type, String header)
            throws MessagingException {
        try {
            return addresses(message.getRecipients(type));
        } catch (AddressException e) {
            return asWritten(message, header);
        }
    }

    /**
     * A header of addresses that is not well-formed ("a@example.com; b@example.com", a bracket not closed), as the
     * sender wrote it: mail programs write such, and the mail's text is read all the same.
     */
    private static List<String> asWritten(Message message, String header) throws MessagingException {
        String[] values = message.getHeader(header);
        return values == null ? List.of() : List.of(decoded(String.join(", ", values)).replaceAll("\\s+", " ").strip());
    }

    /**
     * depth: forwarded messages entered (one is read); nesting: parts inside parts. What lies deeper than
     * {@link #MAX_NESTING} is left out - noted where the text would be, if the mail gave none above it.
     */
    private void collect(Part part, boolean embedded, int depth, int nesting) throws MessagingException, IOException {
        if (nesting > MAX_NESTING) {
            text.unreadableBody();
            return;
        }
        if (part.isMimeType("multipart/*") && part.getContent() instanceof Multipart multipart) {
            boolean related = part.isMimeType("multipart/related");
            for (int i = 0; i < multipart.getCount(); i++) {
                collect(multipart.getBodyPart(i), embedded || related && i > 0, depth, nesting + 1);
            }
            return;
        }
        if (part.isMimeType("message/rfc822") && depth == 0 && part.getContent() instanceof Message forwarded) {
            if (!forwardedRead) {
                attachments.add(part, forwardedName(part, forwarded));
                return;
            }
            text.forwarded();
            header(forwarded);
            collect(forwarded, false, depth + 1, nesting + 1);
            text.noteUnreadable();
            return;
        }
        String name = fileName(part);
        if (name != null) {
            if (!embedded) {
                attachments.add(part, name);
            }
            return;
        }
        boolean html = part.isMimeType("text/html");
        if (text.bodyFound() || !html && !part.isMimeType("text/plain")) {
            return;
        }
        String body = textOf(part);
        if (body == null) {
            // the mail's other text part, if it has one, may still be readable
            text.unreadableBody();
            return;
        }
        text.body(body, html);
    }

    /** A forwarded message not read: its file name, or its subject as the name of an .eml. */
    private static String forwardedName(Part part, Message forwarded) throws MessagingException {
        String name = fileName(part);
        if (name != null) {
            return name;
        }
        String subject = forwarded.getSubject() == null ? "" : MailText.withoutFolders(forwarded.getSubject());
        return (subject.isEmpty() ? "message" : subject) + ".eml";
    }

    /**
     * A text part's text - null when it cannot be decoded. Anyone can send a mail naming a character set or a transfer
     * encoding nobody knows, or one whose encoded text is broken: its text is left out, the rest of the mail is read
     * all the same. Only what the mail itself causes: a server that refuses the part or a connection lost still fails.
     */
    private static @Nullable String textOf(Part part) throws MessagingException, IOException {
        try {
            return String.valueOf(part.getContent());
        } catch (MessagingException | IOException e) {
            if (!undecodable(e)) {
                throw e;
            }
            return null;
        }
    }

    /** The library names an unknown transfer encoding in the message alone - it has no type of its own. */
    private static boolean undecodable(Exception e) {
        return e instanceof UnsupportedEncodingException || e instanceof DecodingException
                || e.getMessage() != null && e.getMessage().startsWith("Unknown encoding");
    }

    /** Addresses as people read them: a name with umlauts as it is, not in the encoded form of the header. */
    private static List<String> addresses(@Nullable Address[] addresses) {
        List<String> names = new ArrayList<>();
        if (addresses != null) {
            for (Address address : addresses) {
                names.add(address instanceof InternetAddress internet ? MailText.address(internet.getPersonal(), internet.getAddress())
                        : address.toString());
            }
        }
        return names;
    }

    /** The part's file name, decoded, without folders - null for a part without one. */
    private static @Nullable String fileName(Part part) throws MessagingException {
        String name;
        try {
            name = part.getFileName();
        } catch (ParseException e) {
            name = fileNameAsWritten(part);
        }
        if (name == null || name.isBlank()) {
            return null;
        }
        return MailText.withoutFolders(decoded(name));
    }

    /**
     * The file name of a Content-Disposition header that is not well-formed ("filename=Angebot 2026.pdf", without
     * quotes): mail programs write such, and the mail is read all the same.
     */
    private static @Nullable String fileNameAsWritten(Part part) throws MessagingException {
        String[] values = part.getHeader("Content-Disposition");
        Matcher written = FILE_NAME.matcher(values == null ? "" : values[0]);
        if (!written.find()) {
            return null;
        }
        return (written.group(2) != null ? written.group(2) : written.group(1)).strip();
    }

    /** A header's value with its encoded words ("=?utf-8?Q?...?=") decoded - as it came when they cannot be. */
    private static String decoded(String value) {
        try {
            return MimeUtility.decodeText(value);
        } catch (UnsupportedEncodingException e) {
            return value;
        }
    }
}
