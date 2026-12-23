package de.alpdesk.services.filestore;

import de.alpdesk.mail.MailText;
import de.alpdesk.mail.MimeMail;
import de.alpdesk.services.common.ServiceException;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.http.HttpStatus;
import jakarta.inject.Singleton;
import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.FetchProfile;
import jakarta.mail.Folder;
import jakarta.mail.FolderNotFoundException;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.Store;
import jakarta.mail.UIDFolder;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.search.ComparisonTerm;
import jakarta.mail.search.ReceivedDateTerm;
import jakarta.mail.util.SharedByteArrayInputStream;

import javax.net.ssl.SSLException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A mailbox read as a store (docs/architecture/file-stores.md "Mailbox"): IMAP through Angus Mail, the folder opened read
 * only - no message is deleted, moved or flagged, not even as seen. Every message of the last days is a folder named by
 * its date and UID ("2026-03-14_4711" - a UID is stable within a mailbox folder, so the path is); its attachments are
 * the files in it, and mail.txt its sender, recipients, date, subject and text - laid out by {@link MailText}, as an
 * .eml or .msg document reads. A message forwarded as an attachment is
 * unpacked one level: its attachments are files too, its text goes into mail.txt. Parts embedded in an HTML text (a
 * signature's logo, inside multipart/related) are no files.
 */
@Singleton
public class MailboxStoreClient {

    static final String MAIL_TEXT = "mail.txt";
    private static final int CONNECT_TIMEOUT = 15_000;
    private static final int READ_TIMEOUT = 60_000;
    /**
     * The attachments of a mail listed as files - anyone can send one of a megabyte with 50,000, which held up every
     * tenant's runs. mail.txt says how many are left out.
     */
    static final int MAX_ATTACHMENTS = 1000;
    /** The names a check shows. */
    private static final int CHECK_NAMES = 50;

    private final FileStoreAddresses addresses;

    public MailboxStoreClient(FileStoreAddresses addresses) {
        this.addresses = addresses;
    }

    /** Logs in, opens the mailbox folder and names the newest messages of the last days. */
    public CheckResult check(MailboxSettings settings, String password) {
        try (MailboxSession session = open(settings, password)) {
            List<RemoteFile> messages = session.list("/");
            List<String> names = new ArrayList<>();
            for (int i = messages.size() - 1; i >= 0 && names.size() < CHECK_NAMES; i--) {
                names.add(messages.get(i).name());
            }
            return CheckResult.ok(null, names);
        }
    }

    public MailboxSession open(MailboxSettings settings, String password) {
        addresses.resolveAllowed(settings.host());
        if (settings.security() == MailboxSettings.Security.NONE && !addresses.plainAllowed(settings.host())) {
            throw new ServiceException(HttpStatus.BAD_GATEWAY, "fileStore.plainImap", "Unencrypted IMAP goes only to the "
                    + "hosts in APP_FILE_STORE_INTERNAL_HOSTS - use SSL or STARTTLS", Map.of("host", settings.host()));
        }
        String protocol = settings.security() == MailboxSettings.Security.SSL ? "imaps" : "imap";
        Properties properties = new Properties();
        properties.put("mail." + protocol + ".connectiontimeout", String.valueOf(CONNECT_TIMEOUT));
        properties.put("mail." + protocol + ".timeout", String.valueOf(READ_TIMEOUT));
        properties.put("mail." + protocol + ".writetimeout", String.valueOf(READ_TIMEOUT));
        if (settings.security() == MailboxSettings.Security.SSL) {
            properties.put("mail.imaps.ssl.checkserveridentity", "true");
        } else if (settings.security() == MailboxSettings.Security.STARTTLS) {
            properties.put("mail.imap.starttls.enable", "true");
            properties.put("mail.imap.starttls.required", "true");
            properties.put("mail.imap.ssl.checkserveridentity", "true");
        }
        Store store = null;
        try {
            store = Session.getInstance(properties).getStore(protocol);
            store.connect(settings.host(), settings.port(), settings.username(), password);
            Folder folder = store.getFolder(settings.mailbox());
            folder.open(Folder.READ_ONLY);
            return new MailboxSession(store, folder, settings.days());
        } catch (MessagingException e) {
            closeQuietly(store);
            throw failure(settings, e);
        }
    }

    private static ServiceException failure(MailboxSettings settings, MessagingException e) {
        if (e instanceof AuthenticationFailedException) {
            return new ServiceException(HttpStatus.BAD_GATEWAY, "fileStore.loginFailed", "The mail server refused the "
                    + "user name or password");
        }
        if (e instanceof FolderNotFoundException) {
            return new ServiceException(HttpStatus.BAD_GATEWAY, "fileStore.folderNotFound", "The mailbox has no folder "
                    + settings.mailbox(), Map.of("path", settings.mailbox()));
        }
        if (causedBy(e, SSLException.class)) {
            return new ServiceException(HttpStatus.BAD_GATEWAY, "fileStore.tlsFailed", "The TLS connection to "
                    + settings.host() + " failed: " + e.getMessage(), Map.of("host", settings.host()));
        }
        if (causedBy(e, ConnectException.class) || causedBy(e, UnknownHostException.class)
                || causedBy(e, SocketTimeoutException.class)) {
            return new ServiceException(HttpStatus.BAD_GATEWAY, "fileStore.unreachable", "The server " + settings.host()
                    + " could not be reached", Map.of("host", settings.host()));
        }
        return new ServiceException(HttpStatus.BAD_GATEWAY, "fileStore.readFailed", "Reading the mailbox failed: "
                + e.getMessage(), Map.of("path", settings.mailbox()));
    }

    private static boolean causedBy(Throwable e, Class<? extends Throwable> type) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (type.isInstance(cause)) {
                return true;
            }
        }
        return false;
    }

    private static void closeQuietly(@Nullable Store store) {
        if (store != null) {
            try {
                store.close();
            } catch (MessagingException ignored) {
                // nothing more to do with it
            }
        }
    }

    /** One open mailbox folder, read only. The message last listed or read is kept - its files are read in turns. */
    public static final class MailboxSession implements FileStoreSession {
        private final Store store;
        private final Folder folder;
        private final int days;
        private @Nullable Long currentUid;
        private Map<String, Attachment> currentFiles = Map.of();
        private @Nullable String currentFile;
        private byte[] currentBytes = new byte[0];

        MailboxSession(Store store, Folder folder, int days) {
            this.store = store;
            this.folder = folder;
            this.days = days;
        }

        /** "/" the messages of the last days, as folders; "/<message>" its files. */
        @Override
        public List<RemoteFile> list(String path) {
            String relative = path.replaceAll("^/+|/+$", "");
            try {
                if (relative.isEmpty()) {
                    return messages();
                }
                if (relative.contains("/")) {
                    throw notFound(path);
                }
                List<RemoteFile> files = new ArrayList<>();
                for (Map.Entry<String, Attachment> file : filesOf(relative).entrySet()) {
                    files.add(new RemoteFile(file.getKey(), file.getValue().size(), file.getValue().received(), false));
                }
                files.sort(Comparator.comparing(RemoteFile::name));
                return files;
            } catch (MessagingException | IOException e) {
                throw StoreFailures.readFailed(path, e instanceof IOException io ? io : new IOException(e.getMessage()));
            }
        }

        @Override
        public byte[] read(String path, long offset, int maxBytes) {
            String relative = path.replaceAll("^/+", "");
            int slash = relative.indexOf('/');
            if (slash < 0) {
                throw notFound(path);
            }
            try {
                Map<String, Attachment> files = filesOf(relative.substring(0, slash));
                String name = relative.substring(slash + 1);
                Attachment file = files.get(name);
                if (file == null) {
                    throw notFound(path);
                }
                if (!path.equals(currentFile)) {
                    currentBytes = file.bytes();
                    currentFile = path;
                }
                if (offset >= currentBytes.length || maxBytes <= 0) {
                    return new byte[0];
                }
                return Arrays.copyOfRange(currentBytes, (int) offset, (int) Math.min(currentBytes.length, offset + maxBytes));
            } catch (MessagingException | IOException e) {
                throw StoreFailures.readFailed(path, e instanceof IOException io ? io : new IOException(e.getMessage()));
            }
        }

        /** A mailbox is read only: tasks never write into it. */
        @Override
        public void write(String path, byte[] content) {
            throw ServiceException.conflict("fileStore.notWritable", "A mailbox is read only - a task writes into another "
                    + "file store", Map.of("path", path));
        }

        @Override
        public void close() {
            try {
                folder.close(false);
            } catch (MessagingException ignored) {
                // the store below is closed next
            }
            closeQuietly(store);
        }

        private List<RemoteFile> messages() throws MessagingException {
            Date since = Date.from(LocalDate.now(ZoneOffset.UTC).minusDays(days).atStartOfDay(ZoneOffset.UTC).toInstant());
            Message[] found = folder.search(new ReceivedDateTerm(ComparisonTerm.GE, since));
            if (found.length > MAX_ENTRIES) {
                throw StoreFailures.tooManyEntries("/");
            }
            FetchProfile profile = new FetchProfile();
            profile.add(UIDFolder.FetchProfileItem.UID);
            profile.add(FetchProfile.Item.ENVELOPE);
            // every message's structure in the same command: a task or a source walking the messages lists each
            // one's attachments next - without it, one round trip per message
            profile.add(FetchProfile.Item.CONTENT_INFO);
            folder.fetch(found, profile);
            List<RemoteFile> messages = new ArrayList<>();
            for (Message message : found) {
                Instant received = MimeMail.received(message);
                String name = received.atZone(ZoneOffset.UTC).toLocalDate() + "_" + ((UIDFolder) folder).getUID(message);
                messages.add(new RemoteFile(name, 0, received, true));
            }
            messages.sort(Comparator.comparing(RemoteFile::name));
            return messages;
        }

        /** The files of a message by name - kept while the next call is about the same message. */
        private Map<String, Attachment> filesOf(String messageName) throws MessagingException, IOException {
            int underscore = messageName.lastIndexOf('_');
            long uid;
            try {
                uid = Long.parseLong(messageName.substring(underscore + 1));
            } catch (NumberFormatException e) {
                throw notFound("/" + messageName);
            }
            if (currentUid != null && currentUid == uid) {
                return currentFiles;
            }
            Message message = ((UIDFolder) folder).getMessageByUID(uid);
            if (message == null) {
                throw notFound("/" + messageName);
            }
            boolean tooManyParts = false;
            if (forwardsMessage(message)) {
                // a forwarded message is read from one copy of the whole mail, parsed here: a server's answers for the
                // parts of a nested message, fetched one by one, were seen empty (GreenMail, 4 November 2026). Only
                // such mails are fetched whole - the others are listed from their structure, nothing downloaded.
                ByteArrayOutputStream fetched = new ByteArrayOutputStream();
                message.writeTo(fetched);
                byte[] whole = fetched.toByteArray();
                tooManyParts = MimeMail.hasTooManyParts(whole);
                if (!tooManyParts) {
                    message = new MimeMessage((Session) null, new SharedByteArrayInputStream(whole));
                }
            }
            Instant received = MimeMail.received(message);
            Map<String, Attachment> files = new LinkedHashMap<>();
            AtomicInteger leftOut = new AtomicInteger();
            MailText text = tooManyParts ? MimeMail.headerOnly(message) : MimeMail.read(message, true, (part, name) -> {
                if (files.size() == MAX_ATTACHMENTS) {
                    leftOut.incrementAndGet();
                    return;
                }
                files.put(unique(files, fileName(name)),
                        new Attachment(part, null, Math.max(0, part.getSize()), received));
            });
            if (tooManyParts) {
                text.attachmentsNotRead(List.of("more than " + MimeMail.MAX_BOUNDARY_LINES + " parts"));
            }
            if (leftOut.get() > 0) {
                text.attachmentsNotRead(List.of(leftOut + " more"));
            }
            byte[] mailText = text.text().getBytes(StandardCharsets.UTF_8);
            files.put(MAIL_TEXT, new Attachment(null, mailText, mailText.length, received));
            currentUid = uid;
            currentFiles = files;
            currentFile = null;
            return files;
        }

        /** Whether the mail carries a message forwarded as an attachment - told by its structure alone. */
        private static boolean forwardsMessage(Message message) throws MessagingException, IOException {
            if (!message.isMimeType("multipart/*") || !(message.getContent() instanceof Multipart parts)) {
                return false;
            }
            for (int i = 0; i < parts.getCount(); i++) {
                if (parts.getBodyPart(i).isMimeType("message/rfc822")) {
                    return true;
                }
            }
            return false;
        }

        /** An attachment's name as a file of the message - never one hiding as mail.txt or a dot entry. */
        private static String fileName(String name) {
            return name.isEmpty() || RemoteFile.isDotEntry(name) || name.equals(MAIL_TEXT) ? "attachment" : name;
        }

        /** Two attachments of one name: the second gets "(2)" before its extension. */
        private static String unique(Map<String, Attachment> files, String name) {
            if (!files.containsKey(name)) {
                return name;
            }
            int dot = name.lastIndexOf('.');
            String base = dot > 0 ? name.substring(0, dot) : name;
            String extension = dot > 0 ? name.substring(dot) : "";
            for (int i = 2; ; i++) {
                String candidate = base + " (" + i + ")" + extension;
                if (!files.containsKey(candidate)) {
                    return candidate;
                }
            }
        }

        private static ServiceException notFound(String path) {
            return new ServiceException(HttpStatus.BAD_GATEWAY, "fileStore.folderNotFound", "The mailbox has no "
                    + path.replaceAll("^/+", "") + " - the message was moved or deleted", Map.of("path", path));
        }
    }

    /**
     * A file of a message: an attachment's part (read when asked for) or mail.txt's text.
     *
     * @param size the attachment's size as the server tells it (encoded, a little larger) - only to see a change
     */
    record Attachment(@Nullable Part part, byte @Nullable [] text, long size, Instant received) {

        byte[] bytes() throws MessagingException, IOException {
            if (text != null) {
                return text;
            }
            try (var in = part.getInputStream()) {
                return in.readAllBytes();
            }
        }
    }

}
