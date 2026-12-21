package de.alpdesk.services.document;

import de.alpdesk.services.common.ServiceException;
import org.apache.poi.poifs.filesystem.DirectoryEntry;
import org.apache.poi.poifs.filesystem.DocumentEntry;
import org.apache.poi.poifs.filesystem.DocumentInputStream;
import org.apache.poi.poifs.filesystem.Entry;
import org.apache.poi.poifs.filesystem.FileMagic;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;

import java.io.ByteArrayInputStream;
import java.io.IOException;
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
 * the inflater, so a file with more of them than {@link DocumentTextExtractor#MAX_PARTS} is refused as well: 50 MB of
 * nothing but zlib headers kept a thread busy for minutes; a real file has a few thousand at most (pictures, objects,
 * and a chance pair of bytes in every 16 kilobytes of other binary data).
 */
final class OleCompressedData {

    private final Inflater inflater = new Inflater();
    private final byte[] buffer = new byte[64 * 1024];
    private long unpacked;
    private int streams;

    private OleCompressedData() {
    }

    /** 400 when the zlib streams of an OLE2 file unpack into more than the limit together; any other file passes. */
    static void requireModest(byte[] content) {
        if (FileMagic.valueOf(content) != FileMagic.OLE2) {
            return;
        }
        OleCompressedData counter = new OleCompressedData();
        try (POIFSFileSystem container = new POIFSFileSystem(new ByteArrayInputStream(content))) {
            counter.countDirectory(container.getRoot());
        } catch (ServiceException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            // No container that can be walked: the parser says what the file is.
        } finally {
            counter.inflater.end();
        }
    }

    private void countDirectory(DirectoryEntry directory) throws IOException {
        for (Entry entry : directory) {
            if (entry instanceof DirectoryEntry inner) {
                countDirectory(inner);
            } else if (entry instanceof DocumentEntry document) {
                try (DocumentInputStream stream = new DocumentInputStream(document)) {
                    countStream(stream.readAllBytes());
                }
            }
        }
    }

    private void countStream(byte[] stream) {
        int offset = 0;
        while (offset < stream.length - 1) {
            int consumed = isZlibHeader(stream[offset], stream[offset + 1]) ? inflate(stream, offset) : 0;
            offset += Math.max(consumed, 1);
        }
    }

    /**
     * Deflate with a 32 KB window and no preset dictionary - what zlib and Java's Deflater write ("78 9C", "78 DA",
     * "78 01", "78 5E").
     */
    private static boolean isZlibHeader(byte first, byte second) {
        int header = (first & 0xFF) << 8 | second & 0xFF;
        return (first & 0xFF) == 0x78 && header % 31 == 0 && (second & 0x20) == 0;
    }

    /** Unpacks and counts one stream; the bytes it took when it ended properly, 0 for what only looked like one. */
    private int inflate(byte[] stream, int offset) {
        if (++streams > DocumentTextExtractor.MAX_PARTS) {
            throw ServiceException.badRequest("document.tooManyParts", "The document has more than "
                    + DocumentTextExtractor.MAX_PARTS + " parts", Map.of("max", String.valueOf(DocumentTextExtractor.MAX_PARTS)));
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
