package de.alpdesk.services.document;

import de.alpdesk.mail.MailText;
import de.alpdesk.mail.MimeMail;
import de.alpdesk.services.common.ServiceException;
import io.micronaut.core.annotation.Nullable;
import jakarta.mail.MessagingException;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.util.SharedByteArrayInputStream;
import org.apache.poi.hsmf.MAPIMessage;
import org.apache.poi.hsmf.datatypes.AttachmentChunks;
import org.apache.poi.hsmf.datatypes.MAPIProperty;
import org.apache.poi.hsmf.datatypes.PropertyValue;
import org.apache.poi.hsmf.datatypes.RecipientChunks;
import org.apache.poi.hsmf.datatypes.StringChunk;
import org.apache.poi.hsmf.exceptions.ChunkNotFoundException;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

/**
 * A mail as a document (decided 21 December 2026): an .eml (MIME) or an Outlook .msg, laid out by {@link MailText} like
 * a mailbox store's mail.txt - the header block, the text, and one line naming the attachments, which are not read. A
 * forwarded message is such an attachment: named, its text not part of the document. Parts embedded in an HTML text (a
 * signature's logo) are no attachments. Read directly, not through Tika's mail parsers: they give every text part and
 * parse each attachment as a document of its own, the layout of mail.txt would be lost. Only the text parts are decoded,
 * and nothing an HTML text points to is fetched - no HTTP client is involved.
 */
final class MailDocument {

    static final String EML = "message/rfc822";
    static final String MSG = "application/vnd.ms-outlook";
    static final Set<String> TYPES = Set.of(EML, MSG);

    /** An S/MIME signature beside the text of a signed mail - no attachment a reader looks up. */
    private static final Set<String> SIGNATURES = Set.of("application/pkcs7-signature", "application/x-pkcs7-signature");
    /** An encrypted (or opaquely signed) MIME mail: its text is inside the one part nobody can read here. */
    private static final Set<String> ENCRYPTED = Set.of("application/pkcs7-mime", "application/x-pkcs7-mime");
    /** Outlook's message class of an S/MIME mail - an encrypted one, or a signed one whose text is in its attachment. */
    private static final String SMIME_CLASS = "ipm.note.smime";
    static final int MAX_BOUNDARY_LINES = 100_000;
    private static final int TO = 1;
    private static final int CC = 2;

    private MailDocument() {
    }

    /** The mail's text - empty for one whose text cannot be read (S/MIME encrypted): no text, as for an empty file. */
    static String text(String type, byte[] content) throws MessagingException, IOException, ChunkNotFoundException {
        return type.equals(MSG) ? msg(content) : eml(content);
    }

    /**
     * Over the bytes as they are: the parts of the message refer into them, so an attachment of 40 MB is neither
     * copied nor decoded to be named.
     */
    private static String eml(byte[] content) throws MessagingException, IOException {
        requireFewParts(content);
        MimeMessage message = new MimeMessage(Session.getInstance(new Properties()), new SharedByteArrayInputStream(content));
        if (isAnyOf(message, ENCRYPTED)) {
            return "";
        }
        List<String> attachments = new ArrayList<>();
        MailText text = MimeMail.read(message, false, (part, name) -> {
            if (!isAnyOf(part, SIGNATURES)) {
                attachments.add(name.isEmpty() ? "attachment" : name);
            }
        });
        text.attachmentsNotRead(attachments);
        return text.text().strip();
    }

    /**
     * The mail library reads every part of a multipart at once and keeps about 300 bytes for each, however empty: a
     * mail of 50 MB made of nothing but boundary lines would take gigabytes. The lines that may be one - they start
     * with "--" - are counted before anything is parsed; a real mail has a few hundred at most. A line ends as the
     * mail library reads it: with a line feed or with a carriage return alone.
     */
    private static void requireFewParts(byte[] content) {
        int lines = 0;
        for (int i = 0; i < content.length - 1; i++) {
            boolean lineStart = i == 0 || content[i - 1] == '\n' || content[i - 1] == '\r';
            if (lineStart && content[i] == '-' && content[i + 1] == '-' && ++lines > MAX_BOUNDARY_LINES) {
                throw ServiceException.badRequest("document.tooManyParts", "The document has more than "
                        + MAX_BOUNDARY_LINES + " parts", Map.of("max", String.valueOf(MAX_BOUNDARY_LINES)));
            }
        }
    }

    private static boolean isAnyOf(Part part, Set<String> types) throws MessagingException {
        for (String type : types) {
            if (part.isMimeType(type)) {
                return true;
            }
        }
        return false;
    }

    /**
     * An Outlook message (an OLE2 container) through POI's HSMF. An appointment or a contact gives whatever text it has.
     * POI holds the whole container and every attachment's bytes in memory while it is read - not decoded, a .msg is
     * not compressed - so a mail of 50 MB takes about three times that for a moment.
     */
    private static String msg(byte[] content) throws IOException, ChunkNotFoundException {
        OleCompressedData.requireOwnStreams(content);
        MAPIMessage message = new MAPIMessage(new ByteArrayInputStream(content));
        message.setReturnNullOnMissingChunk(true);
        String body = message.getTextBody();
        String html = message.getHtmlBody();
        boolean noBody = blank(body) && blank(html);
        if (noBody && string(message, message.getMainChunks().getMessageClass()).toLowerCase(Locale.ROOT).startsWith(SMIME_CLASS)) {
            return "";
        }
        MailText text = new MailText();
        List<String> to = new ArrayList<>();
        List<String> cc = new ArrayList<>();
        for (RecipientChunks recipient : message.getRecipientDetailsChunks()) {
            int type = recipientType(recipient);
            if (type == TO || type == CC) {
                (type == TO ? to : cc).add(MailText.address(recipient.getRecipientName(), smtpAddress(recipient.getRecipientEmailAddress())));
            }
        }
        text.header(sender(message), to, cc, date(message), string(message, message.getMainChunks().getSubjectChunk()));
        if (!blank(body)) {
            text.body(body, false);
        } else if (!blank(html)) {
            text.body(html, true);
        } else if (!blank(message.getRtfBody())) {
            // A text kept as RTF alone (some archive exports) is not read: said, so the document is not taken for whole.
            text.unreadableBody();
            text.noteUnreadable();
        }
        text.attachmentsNotRead(attachmentNames(message, html));
        return text.text().strip();
    }

    private static String sender(MAPIMessage message) {
        String email = string(message, message.getMainChunks().getEmailFromChunk());
        return MailText.address(string(message, message.getMainChunks().getDisplayFromChunk()), smtpAddress(email));
    }

    /**
     * An Exchange sender's or recipient's address is an X.500 name ("/O=.../CN=RECIPIENTS/CN=..."), of which POI gives
     * a recipient's tail - no address anyone writes to: left out, the name stands alone.
     */
    private static @Nullable String smtpAddress(@Nullable String email) {
        return email != null && email.contains("@") ? email : null;
    }

    /** To, Cc or Bcc (1, 2, 3); a recipient that says nothing is one of To. */
    private static int recipientType(RecipientChunks recipient) {
        List<PropertyValue> values = recipient.getProperties().get(MAPIProperty.RECIPIENT_TYPE);
        if (values == null || values.isEmpty() || !(values.get(0).getValue() instanceof Number type)) {
            return TO;
        }
        return type.intValue();
    }

    private static @Nullable Instant date(MAPIMessage message) {
        try {
            Calendar date = message.getMessageDate();
            return date == null ? null : date.toInstant().truncatedTo(ChronoUnit.SECONDS);
        } catch (ChunkNotFoundException e) {
            return null;
        }
    }

    /**
     * The attachments by name: an embedded message by its subject; a picture the HTML text shows by its Content-ID
     * ("cid:") is no attachment, nor the signed content of an S/MIME mail.
     */
    private static List<String> attachmentNames(MAPIMessage message, @Nullable String html) throws IOException {
        List<String> names = new ArrayList<>();
        for (AttachmentChunks attachment : message.getAttachmentFiles()) {
            String contentId = string(message, attachment.getAttachContentId());
            if (html != null && !contentId.isEmpty() && html.contains("cid:" + contentId)) {
                continue;
            }
            String mimeTag = string(message, attachment.getAttachMimeTag()).toLowerCase(Locale.ROOT);
            if (mimeTag.equals("multipart/signed") || mimeTag.startsWith("application/pkcs7")
                    || mimeTag.startsWith("application/x-pkcs7")) {
                continue;
            }
            names.add(attachmentName(message, attachment));
        }
        return names;
    }

    private static String attachmentName(MAPIMessage message, AttachmentChunks attachment) throws IOException {
        // a list that may hold nulls: a chunk the attachment lacks is null
        for (StringChunk chunk : Arrays.asList(attachment.getAttachLongFileName(), attachment.getAttachFileName(),
                attachment.getAttachDisplayName())) {
            String name = MailText.withoutFolders(string(message, chunk));
            if (!name.isEmpty()) {
                return name;
            }
        }
        if (attachment.isEmbeddedMessage()) {
            MAPIMessage embedded = attachment.getEmbeddedMessage();
            embedded.setReturnNullOnMissingChunk(true);
            String subject = MailText.withoutFolders(string(embedded, embedded.getMainChunks().getSubjectChunk()));
            return (subject.isEmpty() ? "message" : subject) + ".msg";
        }
        return "attachment";
    }

    private static String string(MAPIMessage message, @Nullable StringChunk chunk) {
        if (chunk == null) {
            return "";
        }
        try {
            String value = message.getStringFromChunk(chunk);
            return value == null ? "" : value.strip();
        } catch (ChunkNotFoundException e) {
            return "";
        }
    }

    private static boolean blank(@Nullable String text) {
        return text == null || text.isBlank();
    }
}
