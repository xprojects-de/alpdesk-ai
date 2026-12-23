package de.alpdesk.services.document;

import de.alpdesk.services.common.ServiceException;
import org.apache.poi.poifs.filesystem.DirectoryEntry;
import org.apache.poi.poifs.filesystem.DocumentEntry;
import org.apache.poi.poifs.filesystem.DocumentInputStream;
import org.apache.poi.poifs.filesystem.Entry;
import org.apache.poi.poifs.filesystem.FileMagic;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Locale;
import java.util.Map;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * The old binary Office formats (DOC, XLS, PPT) are OLE2 containers, not ZIP archives, and what they hold compressed
 * are zlib streams: drawings (EMF, WMF, PICT) and a presentation's embedded objects. POI unpacks each of them into a
 * byte array without a limit while the text is read - even with embedded objects not parsed - so a file of a few
 * kilobytes made for it takes gigabytes. Before such a file is parsed, every zlib stream in it is unpacked once and only
 * counted, against the limit of all parts of an OOXML file together ({@link DocumentTextExtractor#MAX_PARTS_BYTES}).
 * The streams are found by their two-byte zlib header, read through the container (its sectors may lie in any order):
 * whatever starts like one is counted - a real document never comes near the limit. Each such start costs a call of
 * the inflater, so a file with more of them than {@link #MAX_STARTS} is refused as well: 50 MB of nothing but zlib
 * headers kept a thread busy for minutes; a real file has some ten thousand at most (pictures, objects, and a chance
 * pair of bytes in every 2 kilobytes of other binary data).
 */
final class OleCompressedData {

    /** 50 MB of random data have about 25,000 chance starts. */
    private static final int MAX_STARTS = 100_000;

    /** The record of an Excel file that says it is encrypted. */
    private static final int FILEPASS = 0x2F;

    private static final int ENCRYPTED_PRESENTATION = 0xF3D1C4DF;

    private final Inflater inflater = new Inflater();
    private final byte[] buffer = new byte[64 * 1024];
    private long unpacked;
    private int streams;

    private OleCompressedData() {
    }

    /**
     * 400 when the zlib streams of an OLE2 file unpack into more than the limit together, or its streams are longer
     * than the file could hold ({@link #requireOwnStreams}); any other file passes.
     */
    static void requireModest(byte[] content) {
        if (FileMagic.valueOf(content) != FileMagic.OLE2) {
            return;
        }
        OleCompressedData counter = new OleCompressedData();
        try (POIFSFileSystem container = new POIFSFileSystem(new ByteArrayInputStream(content))) {
            requireOwnStreams(container.getRoot(), content.length);
            counter.countDirectory(container.getRoot());
        } catch (ServiceException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            // No container that can be walked: the parser says what the file is.
        } finally {
            counter.inflater.end();
        }
    }

    /**
     * 400 when the streams of an OLE2 file are longer together than the file could hold. Every entry of its directory
     * says where its stream begins, and nothing keeps thousands of entries from naming the same megabytes: read one by
     * one - by the guard above, by POI for an Outlook message, whose every stream it keeps - a file of 50 MB would be
     * hours of reading or gigabytes of memory. Only the declared sizes are added up; any other file passes.
     */
    static void requireOwnStreams(byte[] content) {
        if (FileMagic.valueOf(content) != FileMagic.OLE2) {
            return;
        }
        try (POIFSFileSystem container = new POIFSFileSystem(new ByteArrayInputStream(content))) {
            requireOwnStreams(container.getRoot(), content.length);
        } catch (IOException | RuntimeException e) {
            if (e instanceof ServiceException refused) {
                throw refused;
            }
            // No container that can be walked: the parser says what the file is.
        }
    }

    /** A real file's streams are no longer together than the file - twice its length leaves room for any writer. */
    private static void requireOwnStreams(DirectoryEntry root, long fileLength) {
        if (declaredBytes(root, 2 * fileLength) > 2 * fileLength) {
            throw ServiceException.badRequest("document.unreadable", "The document could not be read");
        }
    }

    /**
     * The sizes the directory's streams declare, added up - no further than just beyond the limit. A negative size
     * counts as none: it would take from the sum what other entries add.
     */
    private static long declaredBytes(DirectoryEntry directory, long limit) {
        long bytes = 0;
        for (Entry entry : directory) {
            bytes += entry instanceof DirectoryEntry inner ? declaredBytes(inner, limit - bytes)
                    : entry instanceof DocumentEntry document ? Math.max(0, document.getSize()) : 0;
            if (bytes > limit) {
                break;
            }
        }
        return bytes;
    }

    private void countDirectory(DirectoryEntry directory) throws IOException {
        for (Entry entry : directory) {
            if (entry instanceof DirectoryEntry inner) {
                countDirectory(inner);
            } else if (entry instanceof DocumentEntry document) {
                try (DocumentInputStream stream = new DocumentInputStream(document)) {
                    byte[] content = stream.readAllBytes();
                    refuseEncrypted(document.getName(), content);
                    countStream(isWorkbook(document) ? withoutRecordHeaders(content) : content);
                }
            }
        }
    }

    /**
     * 400 for an encrypted Word or PowerPoint file (an Excel file: {@link #withoutRecordHeaders}) - also one with
     * Office's default password, which POI opens unasked: what is encrypted cannot be counted here. Word says it in a
     * flag of its header (fEncrypted), PowerPoint in the token of its stream "Current User".
     */
    private static void refuseEncrypted(String name, byte[] content) {
        boolean word = name.equals("WordDocument") && content.length > 11 && (content[11] & 1) != 0;
        boolean powerPoint = name.equals("Current User") && content.length >= 16
                && ByteBuffer.wrap(content).order(ByteOrder.LITTLE_ENDIAN).getInt(12) == ENCRYPTED_PRESENTATION;
        if (word || powerPoint) {
            throw DocumentTextExtractor.passwordProtected();
        }
    }

    private static boolean isWorkbook(DocumentEntry document) {
        String name = document.getName().toLowerCase(Locale.ROOT);
        return name.equals("workbook") || name.equals("book");
    }

    /**
     * An Excel file's stream as POI reads it: the records' data without their headers (two bytes of type, two of
     * length). Excel cuts a drawing into records of 8 KB, and POI joins them before it unpacks the drawing - with the
     * headers in between, the stream would end at the first of them and count as nothing. An encrypted file (a record
     * FILEPASS) is refused as password-protected, like {@link #refuseEncrypted}.
     */
    private static byte[] withoutRecordHeaders(byte[] stream) {
        ByteArrayOutputStream data = new ByteArrayOutputStream(stream.length);
        int offset = 0;
        while (offset + 4 <= stream.length) {
            if ((stream[offset] & 0xFF | (stream[offset + 1] & 0xFF) << 8) == FILEPASS) {
                throw DocumentTextExtractor.passwordProtected();
            }
            int length = stream[offset + 2] & 0xFF | (stream[offset + 3] & 0xFF) << 8;
            int end = Math.min(offset + 4 + length, stream.length);
            data.write(stream, offset + 4, end - offset - 4);
            offset = end;
        }
        return data.toByteArray();
    }

    private void countStream(byte[] stream) {
        int offset = 0;
        while (offset < stream.length - 1) {
            int consumed = isZlibHeader(stream[offset], stream[offset + 1]) ? inflate(stream, offset) : 0;
            offset += Math.max(consumed, 1);
        }
    }

    /**
     * Deflate with any window the inflater takes (up to 32 KB - "78 9C", "78 DA", "78 01", "78 5E" are what zlib and
     * Java's Deflater write; a smaller one, "68 05", unpacks all the same) and no preset dictionary.
     */
    private static boolean isZlibHeader(byte first, byte second) {
        int header = (first & 0xFF) << 8 | second & 0xFF;
        return (first & 0x0F) == 8 && (first & 0xFF) <= 0x78 && header % 31 == 0 && (second & 0x20) == 0;
    }

    /** Unpacks and counts one stream; the bytes it took when it ended properly, 0 for what only looked like one. */
    private int inflate(byte[] stream, int offset) {
        if (++streams > MAX_STARTS) {
            throw ServiceException.badRequest("document.tooManyParts", "The document has more than "
                    + MAX_STARTS + " parts", Map.of("max", String.valueOf(MAX_STARTS)));
        }
        inflater.reset();
        inflater.setInput(stream, offset, stream.length - offset);
        try {
            while (!inflater.finished() && !inflater.needsInput() && !inflater.needsDictionary()) {
                unpacked += inflater.inflate(buffer);
                if (unpacked > DocumentTextExtractor.MAX_PARTS_BYTES) {
                    long max = DocumentTextExtractor.MAX_PARTS_BYTES / (1024 * 1024);
                    throw ServiceException.badRequest("document.partTooLarge", "The document unpacks into more than "
                            + max + " MB", Map.of("max", String.valueOf(max)));
                }
            }
        } catch (DataFormatException e) {
            return 0;
        }
        return inflater.finished() ? (int) inflater.getBytesRead() : 0;
    }
}
