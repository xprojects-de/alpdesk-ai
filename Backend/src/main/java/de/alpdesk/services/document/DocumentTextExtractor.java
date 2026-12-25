package de.alpdesk.services.document;

import de.alpdesk.services.common.ServiceException;
import io.micronaut.http.HttpStatus;
import jakarta.inject.Singleton;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipFile;
import org.apache.poi.openxml4j.exceptions.InvalidFormatException;
import org.apache.poi.openxml4j.opc.ContentTypes;
import org.apache.poi.openxml4j.opc.PackagingURIHelper;
import org.apache.poi.openxml4j.opc.internal.ContentTypeManager;
import org.apache.poi.openxml4j.opc.internal.ZipContentTypeManager;
import org.apache.poi.openxml4j.opc.internal.ZipHelper;
import org.apache.tika.detect.DefaultDetector;
import org.apache.tika.detect.Detector;
import org.apache.tika.exception.EncryptedDocumentException;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.extractor.ParsingEmbeddedDocumentExtractor;
import org.apache.tika.exception.WriteLimitReachedException;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.mime.MediaTypeRegistry;
import org.apache.tika.mime.MimeTypes;
import org.apache.tika.config.ServiceLoader;
import org.apache.tika.parser.AutoDetectParser;
import org.apache.tika.parser.DefaultParser;
import org.apache.tika.parser.EmptyParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.Parser;
import org.apache.tika.parser.markdown.MarkdownParser;
import org.apache.tika.parser.pdf.PDFParser;
import org.apache.tika.parser.pkg.RarParser;
import org.apache.tika.sax.BodyContentHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Extracts the plain text of an uploaded document with Apache Tika - internal only, the first step of embedding it.
 * Only the file types of {@link #ALLOWED} are read, recognised by their content (Tika's detection), not by the file
 * name's extension: images and scans have no text without OCR, archives could be zip bombs (decided 6 October 2026).
 * The old binary Office formats came on 21 December 2026, when a tenant's archive held them, and the mails (.eml, .msg)
 * the same day - read by {@link MailDocument}, not by Tika's parsers.
 */
@Singleton
public class DocumentTextExtractor {

    private static final Logger LOG = LoggerFactory.getLogger(DocumentTextExtractor.class);
    /**
     * The most text a document may have: a spreadsheet export of a few megabytes unpacks into hundreds of megabytes of
     * text, held several times in memory and embedded chunk by chunk. 20 million characters are some 8,000 pages.
     */
    public static final int MAX_TEXT_CHARACTERS = 20_000_000;

    /** The most one part of an Office file may unpack to - {@link #requireModestParts}. */
    static final long MAX_PART_BYTES = 200L * 1024 * 1024;

    /** The most all parts of an Office file may unpack to together - far above a real document of 50 MB. */
    static final long MAX_PARTS_BYTES = 500L * 1024 * 1024;

    /** The most parts an Office file may have - a presentation of hundreds of slides has a few thousand. */
    static final int MAX_PARTS = 10_000;

    /**
     * The most the parts describing an Office file may unpack to together - {@link #requireModestDescription}. A sheet
     * with the most links Excel allows has some 13 MB of them.
     */
    static final long MAX_DESCRIPTION_BYTES = 20L * 1024 * 1024;
    /** The most tags they may have together - POI keeps some 200 bytes for each, a sheet's links are 65,000 of them. */
    static final int MAX_DESCRIPTION_TAGS = 500_000;

    /**
     * The allowed types - the one place they are named: Tika's name, how the error message calls it, and the file name
     * extensions a knowledge source reads (it skips other files before reading them; upload and ZIP import decide by
     * content alone). A new type added here holds for all of them.
     */
    public static final List<AllowedType> TYPES = List.of(
            new AllowedType("application/pdf", "PDF", "pdf"),
            new AllowedType("application/vnd.openxmlformats-officedocument.wordprocessingml.document", "DOCX", "docx"),
            new AllowedType("application/vnd.oasis.opendocument.text", "ODT", "odt"),
            new AllowedType("application/rtf", "RTF", "rtf"),
            new AllowedType("text/plain", "TXT", "txt", "text"),
            // Tika names a .log file text/x-log - plain text all the same (decided 27 October 2026: logs are read).
            new AllowedType("text/x-log", "TXT", "log"),
            new AllowedType("text/markdown", "Markdown", "md", "markdown"),
            new AllowedType("text/html", "HTML", "html", "htm"),
            new AllowedType("application/xhtml+xml", "HTML", "xhtml"),
            new AllowedType("application/vnd.openxmlformats-officedocument.presentationml.presentation", "PPTX", "pptx"),
            new AllowedType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "XLSX", "xlsx"),
            new AllowedType("application/vnd.oasis.opendocument.spreadsheet", "ODS", "ods"),
            new AllowedType("text/csv", "CSV", "csv"),
            // The old binary Office formats (decided 21 December 2026: a tenant's archive holds them) - Tika tells them
            // apart inside their OLE2 container; one it cannot tell (application/x-tika-msoffice) stays refused.
            new AllowedType("application/msword", "DOC", "doc"),
            new AllowedType("application/vnd.ms-excel", "XLS", "xls"),
            new AllowedType("application/vnd.ms-powerpoint", "PPT", "ppt"),
            // Mails (decided 21 December 2026): read as the header block and the text, the attachments named, not read
            // ({@link MailDocument}).
            new AllowedType(MailDocument.EML, "EML", "eml"),
            new AllowedType(MailDocument.MSG, "MSG", "msg"));
    /** The allowed types by Tika's name. */
    public static final Map<String, AllowedType> ALLOWED = byMediaType();
    /**
     * A password-protected DOCX, XLSX or PPTX: an OLE2 container holding the encrypted package. Refused like a
     * protected DOC, XLS or PPT, whose parser says so - with that reason rather than as a type not allowed.
     */
    private static final String PROTECTED_OOXML = "application/x-tika-ooxml-protected";
    /**
     * The old binary Office formats and Outlook's mails: an OLE2 container is named by what it holds, never by the
     * file's name - Tika takes a container it cannot tell (application/x-tika-msoffice) for Word when it is named .doc.
     */
    private static final Set<String> OLE2_TYPES = Set.of("application/msword", "application/vnd.ms-excel",
            "application/vnd.ms-powerpoint", MailDocument.MSG);
    static final String ALLOWED_NAMES = String.join(", ", TYPES.stream().map(AllowedType::name).distinct().toList());
    private static final Set<String> EXTENSIONS = extensions();

    private final Detector detector = new DefaultDetector();
    private final MimeTypes byName = MimeTypes.getDefaultMimeTypes();
    private final MediaTypeRegistry registry = MediaTypeRegistry.getDefaultRegistry();
    /**
     * One parser for every document - Tika's parsers are thread-safe, and building them loads every parser module.
     * Without RarParser: junrar is excluded from the build (THIRD-PARTY.md), and Tika would log a failed load with its
     * stack trace for every parser built. Without MarkdownParser (new in Tika 4): it renders Markdown as XHTML, whose
     * plain text loses the headings' marks and the blank lines between paragraphs the chunking splits at - Markdown is
     * read as the text it is, by the text parser. PDFs go to a PDFParser that counts what it unpacks.
     */
    private final Parser parser = new AutoDetectParser(
            new DefaultParser(registry, new ServiceLoader(),
                    List.of(RarParser.class, MarkdownParser.class, PDFParser.class)),
            new PdfContent.Parser());

    /** The document's type and text. 400 for an empty or unreadable document, 415 for a type that is not allowed. */
    public ExtractedText extract(String fileName, byte[] content) {
        String type = detect(fileName, content);
        if (!ALLOWED.containsKey(type)) {
            throw new ServiceException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "document.typeNotSupported",
                    "This file type is not supported (" + type + ") - allowed: " + ALLOWED_NAMES,
                    Map.of("type", type));
        }
        return new ExtractedText(type, text(fileName, type, content));
    }

    /**
     * The type Tika recognises from the content (e.g. application/pdf) - before anything is parsed, so a type that is
     * not allowed never is. The name only helps to tell apart what the content leaves open (CSV or Markdown look like
     * plain text) - and a text the content mistakes for another kind of text ({@link #textByName}). 400 for an empty
     * document and for a password-protected DOCX, XLSX or PPTX.
     */
    public String detect(String fileName, byte[] content) {
        if (content == null || content.length == 0) {
            throw ServiceException.badRequest("document.empty", "The document is empty");
        }
        requireModestDescription(content);
        try {
            MediaType detected = detect(content, nameOnly(fileName));
            if (detected.toString().equals(PROTECTED_OOXML)) {
                throw passwordProtected();
            }
            if (OLE2_TYPES.contains(detected.toString())) {
                return detect(content, new Metadata()).toString();
            }
            return textByName(detected, fileName).toString();
        } catch (IOException e) {
            return MediaType.OCTET_STREAM.toString();
        }
    }

    private MediaType detect(byte[] content, Metadata metadata) throws IOException {
        try (TikaInputStream stream = TikaInputStream.get(content)) {
            return detector.detect(stream, metadata, new ParseContext()).getBaseType();
        }
    }

    /**
     * A text type not allowed gives way to the allowed text type the name says: Tika's magic takes a CSV opening with
     * "Article" for a Usenet message (message/news). A text that looks like a mail (message/rfc822, opening with
     * "From:") is a mail only when its name says .eml (or no text type): a .txt or .csv opening so is read as the text
     * its name says, headers included (decided 21 December 2026). Content that is not text keeps its type, whatever the
     * name. Tika knows a mail by some first headers only: plain text named .eml is a mail too (one opening with
     * "Authentication-Results:" or "Reply-To:" was read as text, its attachments' base64 included).
     */
    private MediaType textByName(MediaType detected, String fileName) {
        if (detected.equals(MediaType.TEXT_PLAIN) && fileName != null && fileName.toLowerCase(Locale.ROOT).endsWith(".eml")) {
            return MediaType.parse(MailDocument.EML);
        }
        boolean mailLike = detected.toString().equals(MailDocument.EML);
        if (!mailLike && (ALLOWED.containsKey(detected.toString())
                || !registry.isSpecializationOf(detected, MediaType.TEXT_PLAIN))) {
            return detected;
        }
        MediaType named;
        try {
            named = byName.detect(null, nameOnly(fileName), new ParseContext()).getBaseType();
        } catch (IOException e) {
            return detected;
        }
        boolean allowedText = ALLOWED.containsKey(named.toString()) && !named.toString().equals(MailDocument.EML)
                && (named.equals(MediaType.TEXT_PLAIN) || registry.isSpecializationOf(named, MediaType.TEXT_PLAIN));
        return allowedText ? named : detected;
    }

    /**
     * The plain text of a document of the type the caller has already checked ({@link #detect}) - parsed as that type,
     * not as Tika would detect it again. 400 if it cannot be read or has more than {@link #MAX_TEXT_CHARACTERS}
     * characters of text.
     */
    public String text(String fileName, String type, byte[] content) {
        if (MailDocument.TYPES.contains(type)) {
            return mailText(content, type);
        }
        requireModestParts(content, isZipArchive(type));
        OleCompressedData.requireModest(content);
        ParseContext context = outerFileOnly();
        if (type.equals("application/pdf")) {
            PdfContent.requireModest(content);
            context.set(EmbeddedDocumentExtractor.class, new AttachmentsLeftPacked());
        }
        BodyContentHandler handler = new BodyContentHandler(MAX_TEXT_CHARACTERS);
        Metadata metadata = nameOnly(fileName);
        metadata.set(TikaCoreProperties.CONTENT_TYPE_USER_OVERRIDE, type);
        try (TikaInputStream stream = TikaInputStream.get(content)) {
            parser.parse(stream, handler, metadata, context);
        } catch (EncryptedDocumentException e) {
            throw passwordProtected();
        } catch (Exception | LinkageError | StackOverflowError e) {
            // The two errors too: a parser missing a library for what the file holds, or one led too deep by it - the
            // file's fault, and an error nobody catches would end a knowledge source's run at this file every time.
            if (WriteLimitReachedException.isWriteLimitReached(e)) {
                throw tooMuchText();
            }
            for (Throwable cause = e; cause != null; cause = cause.getCause()) {
                if (cause instanceof ServiceException refused) {
                    throw refused;
                }
            }
            // The message may quote the document's content - only its kind goes to the log.
            LOG.warn("Document could not be read: {}", e.getClass().getName());
            throw ServiceException.badRequest("document.unreadable", "The document could not be read");
        }
        return handler.toString().strip();
    }

    /**
     * A mail's text ({@link MailDocument}). Not under {@link OleCompressedData}'s guard although a .msg is an OLE2
     * container: nothing in a mail is inflated while it is read, and the guard would unpack the zlib streams of its
     * attachments (a PDF's) that are never read - a mail with a large PDF attached would be refused for them.
     */
    private static String mailText(byte[] content, String type) {
        String text;
        try {
            text = MailDocument.text(type, content);
        } catch (ServiceException e) {
            throw e;
        } catch (Exception | LinkageError | StackOverflowError e) {
            // The message may quote the mail's content - only its kind goes to the log.
            LOG.warn("Mail could not be read: {}", e.getClass().getName());
            throw ServiceException.badRequest("document.unreadable", "The document could not be read");
        }
        if (text.length() > MAX_TEXT_CHARACTERS) {
            throw tooMuchText();
        }
        return text;
    }

    static ServiceException tooMuchText() {
        return ServiceException.badRequest("document.tooMuchText", "The document has too much text - at most "
                + MAX_TEXT_CHARACTERS + " characters", Map.of("max", String.valueOf(MAX_TEXT_CHARACTERS)));
    }

    /**
     * An Office file is a ZIP archive, and a spreadsheet's shared strings are held in memory whole before any text
     * comes out - a file of a few megabytes made for it unpacks into gigabytes there, which the limit of the text
     * never sees. So every part is unpacked once and only counted: 400 for one of more than
     * {@link #MAX_PART_BYTES}, for all of them together of more than {@link #MAX_PARTS_BYTES} and for more than
     * {@link #MAX_PARTS} parts - many parts just below the limit of one would keep a thread unpacking for minutes.
     * Read by the archive's directory, as the parsers read it. An Office file whose archive or one of its parts cannot
     * be unpacked is refused (400): the count would end there, while the parser salvages what it can of such a file
     * and reads the parts behind it, uncounted.
     */
    private static void requireModestParts(byte[] content, boolean zipArchive) {
        try (ZipFile zip = ZipFile.builder().setByteArray(content).get()) {
            List<ZipArchiveEntry> parts = Collections.list(zip.getEntries());
            if (parts.size() > MAX_PARTS) {
                throw tooManyParts(MAX_PARTS);
            }
            long total = 0;
            for (ZipArchiveEntry part : parts) {
                requireUsualPacking(part);
                long left = MAX_PARTS_BYTES - total;
                total += left < MAX_PART_BYTES ? unpackedSize(zip, part, left, MAX_PARTS_BYTES)
                        : unpackedSize(zip, part, MAX_PART_BYTES, MAX_PART_BYTES);
            }
        } catch (IOException e) {
            if (zipArchive) {
                throw ServiceException.badRequest("document.unreadable", "The document could not be read");
            }
            // No archive, and none expected: the parser says what the file is.
        }
    }

    /** The Office types that are a ZIP archive - the old ones are under {@link OleCompressedData}'s guard. */
    private static boolean isZipArchive(String type) {
        return type.startsWith("application/vnd.openxmlformats-officedocument.")
                || type.startsWith("application/vnd.oasis.opendocument.");
    }

    /**
     * Tika already opens an Office file to tell its type, and POI then holds the parts describing it in memory whole:
     * the list of content types, the relationships and the core properties - 150 kilobytes made for it took a
     * gigabyte. So these are unpacked and counted before the type is detected. The core properties are found by their
     * content type like POI does: the file chooses the part's name. Whatever opens as an archive is counted, also one
     * with other bytes in front of it - POI skips them.
     */
    private static void requireModestDescription(byte[] content) {
        try (ZipFile zip = ZipFile.builder().setByteArray(content).get()) {
            List<ZipArchiveEntry> parts = Collections.list(zip.getEntries());
            Description description = new Description();
            for (ZipArchiveEntry part : parts) {
                if (isContentTypes(part) || part.getName().toLowerCase(Locale.ROOT).endsWith(".rels")) {
                    description.count(zip, part);
                }
            }
            // The exact name first, then any case - the one POI reads.
            ZipArchiveEntry types = parts.stream().filter(DocumentTextExtractor::isContentTypes)
                    .min(Comparator.comparing(part -> !part.getName().equals(ContentTypeManager.CONTENT_TYPES_PART_NAME)))
                    .orElse(null);
            if (types == null) {
                return;
            }
            ContentTypeManager contentTypes;
            try (InputStream list = zip.getInputStream(types)) {
                contentTypes = new ZipContentTypeManager(list, null);
            }
            for (ZipArchiveEntry part : parts) {
                if (isCoreProperties(contentTypes, part)) {
                    description.count(zip, part);
                }
            }
        } catch (IOException | InvalidFormatException e) {
            // No Office file that can be walked: the detector says what it is.
        }
    }

    private static boolean isContentTypes(ZipArchiveEntry part) {
        return part.getName().equalsIgnoreCase(ContentTypeManager.CONTENT_TYPES_PART_NAME);
    }

    private static boolean isCoreProperties(ContentTypeManager contentTypes, ZipArchiveEntry part) {
        try {
            return ContentTypes.CORE_PROPERTIES_PART.equals(contentTypes.getContentType(
                    PackagingURIHelper.createPartName(ZipHelper.getOPCNameFromZipItemName(part.getName()))));
        } catch (InvalidFormatException | RuntimeException e) {
            // No name POI would take for a part.
            return false;
        }
    }

    /** The bytes and tags of the parts describing an Office file, counted together. */
    private static final class Description {
        private long bytes;
        private int tags;

        /** A part that cannot be unpacked counts as far as it unpacks - the others are still counted after it. */
        void count(ZipFile zip, ZipArchiveEntry part) {
            requireUsualPacking(part);
            byte[] buffer = new byte[64 * 1024];
            try (InputStream unpacked = zip.getInputStream(part)) {
                for (int read = unpacked.read(buffer); read > 0; read = unpacked.read(buffer)) {
                    bytes += read;
                    for (int i = 0; i < read; i++) {
                        if (buffer[i] == '<') {
                            tags++;
                        }
                    }
                    if (bytes > MAX_DESCRIPTION_BYTES) {
                        throw partTooLarge(MAX_DESCRIPTION_BYTES);
                    }
                    if (tags > MAX_DESCRIPTION_TAGS) {
                        throw tooManyParts(MAX_DESCRIPTION_TAGS);
                    }
                }
            } catch (IOException e) {
                // Counted as far as it went.
            }
        }
    }

    /**
     * An Office file's parts are stored or deflated. The archive library also knows packings it needs a further
     * library for (zstd) and fails without it with an error nothing expects - a part packed otherwise is no document.
     */
    private static void requireUsualPacking(ZipArchiveEntry part) {
        if (part.getMethod() != ZipArchiveEntry.STORED && part.getMethod() != ZipArchiveEntry.DEFLATED) {
            throw ServiceException.badRequest("document.unreadable", "The document could not be read");
        }
    }

    /** Unpacks the part and counts it - 400, naming the limit, as soon as it is more than what is left for it. */
    private static long unpackedSize(ZipFile zip, ZipArchiveEntry part, long allowed, long limit) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        long size = 0;
        try (InputStream unpacked = zip.getInputStream(part)) {
            for (int read = unpacked.read(buffer); read > 0; read = unpacked.read(buffer)) {
                size += read;
                if (size > allowed) {
                    throw partTooLarge(limit);
                }
            }
        }
        return size;
    }

    static ServiceException tooManyParts(int limit) {
        return ServiceException.badRequest("document.tooManyParts", "The document has more than " + limit + " parts",
                Map.of("max", String.valueOf(limit)));
    }

    static ServiceException partTooLarge(long limit) {
        String max = String.valueOf(limit / (1024 * 1024));
        return ServiceException.badRequest("document.partTooLarge", "The document unpacks into more than " + max + " MB",
                Map.of("max", max));
    }

    static ServiceException passwordProtected() {
        return ServiceException.badRequest("document.passwordProtected", "The document is password-protected");
    }

    private static Metadata nameOnly(String fileName) {
        Metadata metadata = new Metadata();
        metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, fileName);
        return metadata;
    }

    /**
     * Whether a file of this name may be one of the allowed types - or, when the tenant's image model reads images, an
     * image ({@link DocumentImages#EXTENSIONS}). Only to leave files out before reading them (a knowledge source):
     * whether a file is read is still decided by its content ({@link #detect}).
     */
    public static boolean readableByName(String fileName, boolean imagesRead) {
        int dot = fileName.lastIndexOf('.');
        if (dot < 0) {
            return false;
        }
        String extension = fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
        return EXTENSIONS.contains(extension) || imagesRead && DocumentImages.EXTENSIONS.contains(extension);
    }

    private static Map<String, AllowedType> byMediaType() {
        Map<String, AllowedType> types = new HashMap<>();
        for (AllowedType type : TYPES) {
            types.put(type.mediaType(), type);
        }
        return Map.copyOf(types);
    }

    private static Set<String> extensions() {
        Set<String> extensions = new HashSet<>();
        for (AllowedType type : TYPES) {
            extensions.addAll(type.extensions());
        }
        return Set.copyOf(extensions);
    }

    /** An allowed type: Tika's name (e.g. application/pdf), its name in the error message, its extensions. */
    public record AllowedType(String mediaType, String name, List<String> extensions) {
        AllowedType(String mediaType, String name, String... extensions) {
            this(mediaType, name, List.of(extensions));
        }
    }

    /** The detected type (e.g. application/pdf) and the plain text. */
    public record ExtractedText(String mediaType, String text) {
    }

    /** A PDF's attached files are not even unpacked: Tika would hold each in memory whole before leaving it out. */
    private static final class AttachmentsLeftPacked extends ParsingEmbeddedDocumentExtractor {
        @Override
        public boolean shouldParseEmbedded(Metadata metadata, ParseContext context) {
            return false;
        }
    }

    /**
     * What a file carries inside - an attachment of a PDF, an object embedded in a DOCX - is not read: Tika would parse
     * it with every parser it has, archives and the old Office formats included, which the agreed types leave out.
     */
    private static ParseContext outerFileOnly() {
        ParseContext context = new ParseContext();
        context.set(Parser.class, new EmptyParser());
        return context;
    }

}
