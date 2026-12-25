package de.alpdesk.services.document;

import de.alpdesk.services.common.ServiceException;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSInputStream;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.filter.DecodeOptions;
import org.apache.pdfbox.filter.FilterFactory;
import org.apache.pdfbox.io.RandomAccessRead;
import org.apache.pdfbox.io.RandomAccessReadBuffer;
import org.apache.pdfbox.io.RandomAccessReadBufferedFile;
import org.apache.pdfbox.io.RandomAccessStreamCache.StreamCacheCreateFunction;
import org.apache.pdfbox.pdfparser.PDFParser;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.ParseContext;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * What a PDF costs in memory while its text is read has little to do with its size: a string is held whole, and PDFBox
 * keeps an object for every character of a page - also for those of a form a page of one kilobyte draws a thousand
 * times. So before a PDF is parsed its pages are read once and only counted, and the parser itself ({@link Parser})
 * works on a document that counts every stream before unpacking it. An image or an attached file is never unpacked for
 * the text, however large.
 */
final class PdfContent extends PDFTextStripper {

    /** The most a stream may unpack to - page content, a form, a font. */
    static final long MAX_STREAM_BYTES = 50L * 1024 * 1024;
    /** The most characters a page may show - a full page of small print has some 10,000, a large plan ten times that. */
    static final int MAX_PAGE_CHARACTERS = 500_000;
    private int pageCharacters;
    private int characters;

    private PdfContent() {
    }

    /** 400 when what is unpacked for the text, a page's characters or all of them are above the limits. */
    static void requireModest(byte[] pdf) {
        try (PDDocument document = new CountingParser(new RandomAccessReadBuffer(pdf), "").parse()) {
            new PdfContent().getText(document);
        } catch (ServiceException e) {
            throw e;
        } catch (IOException e) {
            // No PDF that can be opened (or one with a password): the parser says what it is.
        } catch (RuntimeException | StackOverflowError e) {
            // What breaks the count could hide from it - refused like by the parser.
            throw ServiceException.badRequest("document.unreadable", "The document could not be read");
        }
    }

    @Override
    public void processPage(PDPage page) {
        pageCharacters = 0;
        try {
            // PDFBox unpacks a page's content packed with Flate alone past the counted methods.
            page.getContentsForRandomAccess().close();
            super.processPage(page);
        } catch (ServiceException e) {
            throw e;
        } catch (IOException | RuntimeException | StackOverflowError e) {
            // A broken page: the parser goes on with the next one, so does the count.
        }
    }

    /** Counts the character instead of keeping it. */
    @Override
    protected void processTextPosition(TextPosition text) {
        if (++pageCharacters > MAX_PAGE_CHARACTERS) {
            throw ServiceException.badRequest("document.pageTooMuchText", "A page of the document has too much text - at "
                    + "most " + MAX_PAGE_CHARACTERS + " characters", Map.of("max", String.valueOf(MAX_PAGE_CHARACTERS)));
        }
        if (++characters > DocumentTextExtractor.MAX_TEXT_CHARACTERS) {
            throw DocumentTextExtractor.tooMuchText();
        }
    }

    /** Tika's parser on a document that counts: also what it reads beside the pages - metadata, a form's fields. */
    static final class Parser extends org.apache.tika.parser.pdf.PDFParser {
        @Override
        protected PDDocument getPDDocument(RandomAccessRead pdf, String password, StreamCacheCreateFunction cache,
                                           Metadata metadata, ParseContext context) throws IOException {
            return new CountingParser(pdf, password).parse();
        }

        @Override
        protected PDDocument getPDDocument(Path pdf, String password, StreamCacheCreateFunction cache,
                                           Metadata metadata, ParseContext context) throws IOException {
            RandomAccessRead file = new RandomAccessReadBufferedFile(pdf);
            try {
                return new CountingParser(file, password).parse();
            } catch (IOException | RuntimeException e) {
                file.close();
                throw e;
            }
        }
    }

    private static final class CountingParser extends PDFParser {
        CountingParser(RandomAccessRead pdf, String password) throws IOException {
            super(pdf, password);
        }

        @Override
        protected COSStream parseCOSStream(COSDictionary dictionary) throws IOException {
            return new CountedStream(super.parseCOSStream(dictionary));
        }

        /** Counted before PDFBox unpacks it. */
        private static final class CountedStream extends COSStream {
            private final COSStream packed;
            private boolean counted;

            CountedStream(COSStream packed) {
                this.packed = packed;
                addAll(packed);
                setKey(packed.getKey());
            }

            private void count() {
                if (!counted) {
                    requireModestSize(packed, MAX_STREAM_BYTES);
                    counted = true;
                }
            }

            @Override
            public COSInputStream createInputStream(DecodeOptions options) throws IOException {
                count();
                return packed.createInputStream(options);
            }

            @Override
            public COSInputStream createInputStream() throws IOException {
                return createInputStream(DecodeOptions.DEFAULT);
            }

            @Override
            public RandomAccessRead createView() throws IOException {
                count();
                return packed.createView();
            }

            @Override
            public InputStream createRawInputStream() throws IOException {
                return packed.createRawInputStream();
            }

            /** Where a stream of an encrypted PDF is written back decrypted. */
            @Override
            public OutputStream createRawOutputStream() throws IOException {
                return packed.createRawOutputStream();
            }

            @Override
            public boolean hasData() {
                return packed.hasData();
            }

            @Override
            public long getLength() {
                return packed.getLength();
            }

            @Override
            public void close() throws IOException {
                packed.close();
                super.close();
            }
        }
    }

    /** 400 when the stream unpacks to more than the limit - counted, never held. */
    static void requireModestSize(COSStream stream, long maxBytes) {
        List<COSName> filters = filters(stream.getFilters());
        try {
            InputStream packed = stream.createRawInputStream();
            for (int i = 0; i < filters.size(); i++) {
                Unpacked unpacked = new Unpacked(maxBytes, i < filters.size() - 1);
                FilterFactory.INSTANCE.getFilter(filters.get(i)).decode(packed, unpacked, stream, i);
                packed = unpacked.content();
            }
        } catch (IOException e) {
            // A broken stream: PDFBox reads as much of it as was counted.
        }
    }

    private static List<COSName> filters(COSBase filters) {
        List<COSName> names = new ArrayList<>();
        if (filters instanceof COSName name) {
            names.add(name);
        } else if (filters instanceof COSArray array) {
            for (int i = 0; i < array.size(); i++) {
                if (array.getObject(i) instanceof COSName name) {
                    names.add(name);
                }
            }
        }
        return names;
    }

    /** Counts what a filter unpacks, 400 above the limit - kept only where another filter follows. */
    private static final class Unpacked extends ByteArrayOutputStream {
        private final long maxBytes;
        private final boolean kept;
        private long total;

        Unpacked(long maxBytes, boolean kept) {
            this.maxBytes = maxBytes;
            this.kept = kept;
        }

        InputStream content() {
            return new ByteArrayInputStream(buf, 0, count);
        }

        @Override
        public void write(int b) {
            write(new byte[]{(byte) b}, 0, 1);
        }

        @Override
        public void write(byte[] bytes, int offset, int length) {
            total += length;
            if (total > maxBytes) {
                throw DocumentTextExtractor.partTooLarge(maxBytes);
            }
            if (kept) {
                super.write(bytes, offset, length);
            }
        }
    }
}
