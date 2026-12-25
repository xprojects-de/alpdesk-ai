package de.alpdesk.services.document;

import de.alpdesk.services.common.ServiceException;
import io.micronaut.core.annotation.Nullable;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.PDImage;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.rendering.PageDrawer;
import org.apache.pdfbox.rendering.PageDrawerParameters;
import org.apache.pdfbox.text.PDFTextStripper;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Images for a model to look at - the chat's files (services.chat.ChatFileReader) and the company's documents
 * ({@link ScanReader}): an image, a page of a TIFF or a PDF page as a JPEG of at most {@link #MAX_EDGE} pixels, and a
 * PDF's text page by page, to tell the pages with text from the scanned ones.
 */
public final class DocumentImages {

    /** The longest edge of an image sent to a model: larger ones only cost tokens (the providers scale them down). */
    public static final int MAX_EDGE = 2048;
    /** A TIFF - a scan, often of several pages (decided 21 December 2026): read page by page ({@link #pages}). */
    public static final String TIFF = "image/tiff";
    /** The image types Java reads without a plugin. WebP and HEIC would need one - not supported. */
    public static final Set<String> IMAGES = Set.of("image/png", "image/jpeg", "image/gif", "image/bmp", TIFF);
    /** Their file name extensions - a knowledge source reads images only when the tenant's image model reads them. */
    public static final Set<String> EXTENSIONS = Set.of("png", "jpg", "jpeg", "gif", "bmp", "tif", "tiff");
    private static final float RENDER_DPI = 120;
    /**
     * The most pixels an image may declare - above any camera's. A few kilobytes of PNG may declare 40,000 x 40,000
     * pixels, gigabytes once decoded: what the server's memory would not survive is refused before it is decoded.
     */
    public static final long MAX_PIXELS = 200_000_000L;
    /**
     * The most pixels an image in a PDF may declare - a page of A4 scanned at 600 dpi has 35 million. PDFBox decodes it
     * at its full size (about 7 bytes a pixel), whatever size it is drawn at.
     */
    private static final long MAX_PDF_IMAGE_PIXELS = 40_000_000L;
    private static final float JPEG_QUALITY = 0.85f;
    /**
     * The most bytes one strip or tile of a TIFF page may decode to. Java's TIFF reader decodes a strip whole before it
     * takes every n-th pixel, and a scanner often stores a page as one strip: an A4 page at 600 dpi in colour is about
     * 105 MB. A few kilobytes of LZW may declare a strip of gigabytes - refused before it is decoded.
     */
    static final long MAX_TIFF_STRIP_BYTES = 128L * 1024 * 1024;
    /**
     * The pages of a TIFF counted at most. The count follows the chain of the file's page directories, which a broken
     * or crafted file may lead in a circle - Java's own count would follow it for ever.
     */
    static final int MAX_COUNTED_PAGES = 10_000;

    private DocumentImages() {
    }

    /**
     * The image as a JPEG for a model - of a TIFF its first page. 400 if it cannot be read or declares more than
     * {@link #MAX_PIXELS}.
     */
    public static byte[] imageAsJpeg(byte[] content) {
        try (ImagePages pages = pages(content)) {
            return pages.pageAsJpeg(1);
        }
    }

    /**
     * The image's pages, decoded one at a time when asked for - a TIFF of 200 pages is never held whole. Every other
     * image type has one page (an animated GIF's frames are no pages). Close it. 400 if Java reads no image in it.
     */
    public static ImagePages pages(byte[] content) {
        ImageInputStream input = null;
        try {
            if (isBmpHoldingAnotherImage(content)) {
                throw unreadable();
            }
            input = ImageIO.createImageInputStream(new ByteArrayInputStream(content));
            Iterator<ImageReader> readers = input == null ? Collections.emptyIterator() : ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                throw unreadable();
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(input, false, true);
            } catch (RuntimeException e) {
                reader.dispose();
                throw e;
            }
            return new ImagePages(input, reader);
        } catch (IOException | RuntimeException e) {
            closeQuietly(input);
            if (e instanceof ServiceException refused) {
                throw refused;
            }
            throw unreadable();
        }
    }

    /** The image's width and height as its header declares them - null when Java reads no image in it. */
    public static @Nullable Dimension size(byte[] content) {
        try (ImageInputStream input = ImageIO.createImageInputStream(new ByteArrayInputStream(content))) {
            Iterator<ImageReader> readers = input == null ? Collections.emptyIterator() : ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                return null;
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(input, true, true);
                return new Dimension(reader.getWidth(0), reader.getHeight(0));
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /**
     * A BMP may hold a JPEG or PNG instead of pixels (compression 4 and 5 - made for printers, no program writes one).
     * Java's reader allocates what the header says that image's data is long, up to 2 GB from a file of 60 bytes, and
     * decodes it without our limits.
     */
    private static boolean isBmpHoldingAnotherImage(byte[] content) {
        if (content.length < 34 || content[0] != 'B' || content[1] != 'M') {
            return false;
        }
        int compression = ByteBuffer.wrap(content, 30, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
        return compression == 4 || compression == 5;
    }

    private static ServiceException unreadable() {
        return ServiceException.badRequest("image.unreadable", "The image could not be read");
    }

    private static void closeQuietly(@Nullable ImageInputStream input) {
        try {
            if (input != null) {
                input.close();
            }
        } catch (IOException e) {
            // A stream over bytes in memory: nothing to release.
        }
    }

    /**
     * The pages of an image ({@link #pages}), each decoded at about the size a model gets ({@link #MAX_EDGE}): every
     * n-th pixel of a large page only - its full size is never held in memory. One page that cannot be read does not
     * keep the others from being read.
     */
    public static final class ImagePages implements AutoCloseable {

        private final ImageInputStream input;
        private final ImageReader reader;
        private final boolean tiff;
        private int count;

        private ImagePages(ImageInputStream input, ImageReader reader) {
            this.input = input;
            this.reader = reader;
            this.tiff = List.of(reader.getOriginatingProvider().getFormatNames()).contains("tiff");
        }

        /** The number of pages - of a TIFF counted along its page directories, at most {@link #MAX_COUNTED_PAGES}. */
        public int count() {
            if (count == 0) {
                count = tiff ? countedPages() : 1;
            }
            return count;
        }

        private int countedPages() {
            int pages = 0;
            while (pages < MAX_COUNTED_PAGES) {
                try {
                    reader.getWidth(pages);
                } catch (IndexOutOfBoundsException e) {
                    break;
                } catch (IOException | RuntimeException e) {
                    // The page is there, but broken - pageAsJpeg says so when it is read.
                }
                pages++;
            }
            return Math.max(1, pages);
        }

        /**
         * The page (1-based) as a JPEG. 400 if it cannot be decoded (a compression Java does not read, a broken page),
         * declares more than {@link #MAX_PIXELS} or, in a TIFF, a strip of more than {@link #MAX_TIFF_STRIP_BYTES}.
         */
        public byte[] pageAsJpeg(int page) {
            int index = page - 1;
            try {
                long width = reader.getWidth(index);
                long height = reader.getHeight(index);
                refuseLargerThan(MAX_PIXELS, width, height);
                if (tiff) {
                    refuseLargeStrips(index);
                }
                int step = (int) Math.max(1, Math.max(width, height) / MAX_EDGE);
                ImageReadParam parameters = reader.getDefaultReadParam();
                parameters.setSourceSubsampling(step, step, 0, 0);
                return toJpeg(reader.read(index, parameters));
            } catch (IOException | RuntimeException e) {
                if (e instanceof ServiceException refused) {
                    throw refused;
                }
                throw unreadable();
            }
        }

        private void refuseLargeStrips(int index) throws IOException {
            long bitsPerPixel = 0;
            for (int bits : reader.getRawImageType(index).getSampleModel().getSampleSize()) {
                bitsPerPixel += bits;
            }
            // A strip may declare more rows than the page has (RowsPerStrip 65535): it holds the page's at most. A tile
            // is decoded whole, whatever the page's size.
            int rows = reader.isImageTiled(index) ? reader.getTileHeight(index)
                    : Math.min(reader.getTileHeight(index), reader.getHeight(index));
            long stripBytes = ((long) reader.getTileWidth(index) * bitsPerPixel + 7) / 8 * rows;
            if (stripBytes > MAX_TIFF_STRIP_BYTES) {
                long maxMb = MAX_TIFF_STRIP_BYTES / (1024 * 1024);
                throw ServiceException.badRequest("image.stripTooLarge", "A page of the image is stored in a block of "
                        + "more than " + maxMb + " MB", Map.of("maxMb", String.valueOf(maxMb)));
            }
        }

        @Override
        public void close() {
            reader.dispose();
            closeQuietly(input);
        }
    }

    private static void refuseLargerThan(long maxPixels, long width, long height) {
        if (width * height > maxPixels) {
            throw ServiceException.badRequest("image.tooLarge", "The image is too large - at most "
                    + maxPixels / 1_000_000 + " megapixels",
                    Map.of("maxMegapixels", String.valueOf(maxPixels / 1_000_000)));
        }
    }

    /** The text of each page of the PDF, in order, without the character U+0000. 400 if it cannot be read. */
    public static List<String> pageTexts(byte[] pdf) {
        try (PDDocument document = Loader.loadPDF(pdf)) {
            PDFTextStripper stripper = new PDFTextStripper();
            List<String> pages = new ArrayList<>();
            // The pages there are - the number a PDF gives for them may be anything.
            int count = 0;
            for (PDPage ignored : document.getPages()) {
                count++;
            }
            for (int page = 1; page <= count; page++) {
                stripper.setStartPage(page);
                stripper.setEndPage(page);
                // A font may name U+0000 for a glyph, which the database stores in no text: replaced, as Tika does for
                // the text the upload was checked with.
                pages.add(stripper.getText(document).replace('\u0000', '\uFFFD').strip());
            }
            return pages;
        } catch (IOException | RuntimeException e) {
            // PDFBox throws runtime exceptions on broken page content too - like imageAsJpeg: refused, not a 500 that
            // ends a whole archive's import.
            throw ServiceException.badRequest("pdf.unreadable", "The PDF could not be read");
        }
    }

    /**
     * Pages of a PDF (1-based, inclusive) as JPEGs; pages beyond the last are left out. 400 if it cannot be read, holds
     * an image larger than {@link #MAX_PDF_IMAGE_PIXELS} or a page cannot be drawn.
     */
    public static RenderedPages renderPages(byte[] pdf, int firstPage, int lastPage) {
        try (PDDocument document = Loader.loadPDF(pdf)) {
            int pages = document.getNumberOfPages();
            PDFRenderer renderer = new ImageLimitingRenderer(document);
            List<byte[]> images = new ArrayList<>();
            for (int page = Math.max(1, firstPage); page <= Math.min(lastPage, pages); page++) {
                images.add(toJpeg(renderer.renderImageWithDPI(page - 1, dpi(document.getPage(page - 1)), ImageType.RGB)));
            }
            return new RenderedPages(pages, images);
        } catch (IOException | RuntimeException e) {
            if (e instanceof ServiceException refused) {
                throw refused;
            }
            // PDFBox draws a broken colour space or image with a runtime exception, not an IOException - refused like
            // an unreadable PDF, so ScanReader keeps the page's text instead of failing the whole document.
            throw ServiceException.badRequest("pdf.unreadable", "The PDF could not be read");
        }
    }

    /**
     * 120 dpi, less for a page so large its longest edge would pass MAX_EDGE: a page may declare any size, and is
     * rendered in memory whole.
     */
    private static float dpi(PDPage page) {
        PDRectangle box = page.getCropBox();
        float longestEdgeInches = Math.max(box.getWidth(), box.getHeight()) / 72f;
        return longestEdgeInches <= 0 ? RENDER_DPI : Math.min(RENDER_DPI, MAX_EDGE / longestEdgeInches);
    }

    /**
     * Refuses an image (or its mask) before PDFBox decodes it: one that declares more than MAX_PDF_IMAGE_PIXELS, and
     * one whose data unpacks to more than its declared size needs - PDFBox unpacks all of it into memory.
     */
    private static final class ImageLimitingRenderer extends PDFRenderer {

        ImageLimitingRenderer(PDDocument document) {
            super(document);
        }

        @Override
        protected PageDrawer createPageDrawer(PageDrawerParameters parameters) throws IOException {
            return new PageDrawer(parameters) {
                @Override
                public void drawImage(PDImage image) throws IOException {
                    refuseLarge(image);
                    if (image instanceof PDImageXObject xObject) {
                        refuseLarge(xObject.getSoftMask());
                        refuseLarge(xObject.getMask());
                    }
                    super.drawImage(image);
                }
            };
        }

        private static void refuseLarge(PDImage image) {
            if (image == null) {
                return;
            }
            refuseLargerThan(MAX_PDF_IMAGE_PIXELS, image.getWidth(), image.getHeight());
            if (image instanceof PDImageXObject xObject) {
                // At most 8 bytes a declared pixel (four colours of 16 bits), and 1 MB for a small image.
                long maxBytes = Math.max(1024 * 1024, (long) image.getWidth() * image.getHeight() * 8);
                PdfContent.requireModestSize(xObject.getCOSObject(), maxBytes);
            }
        }
    }

    /** Scaled down to MAX_EDGE, transparency on white (JPEG has none). */
    public static byte[] toJpeg(BufferedImage source) {
        double scale = Math.min(1.0, (double) MAX_EDGE / Math.max(source.getWidth(), source.getHeight()));
        int width = Math.max(1, (int) Math.round(source.getWidth() * scale));
        int height = Math.max(1, (int) Math.round(source.getHeight() * scale));
        BufferedImage target = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = target.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            graphics.setColor(Color.WHITE);
            graphics.fillRect(0, 0, width, height);
            graphics.drawImage(source, 0, 0, width, height, null);
        } finally {
            graphics.dispose();
        }
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ImageOutputStream stream = ImageIO.createImageOutputStream(out)) {
            writer.setOutput(stream);
            ImageWriteParam parameters = writer.getDefaultWriteParam();
            parameters.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            parameters.setCompressionQuality(JPEG_QUALITY);
            writer.write(null, new IIOImage(target, null, null), parameters);
        } catch (IOException e) {
            throw new IllegalStateException("Could not encode the image", e);
        } finally {
            writer.dispose();
        }
        return out.toByteArray();
    }

    /** The number of pages of the PDF and the rendered ones. */
    public record RenderedPages(int pageCount, List<byte[]> images) {
    }
}
