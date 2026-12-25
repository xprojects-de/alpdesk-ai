package de.alpdesk.services.document

import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import java.awt.Color
import java.awt.Font
import java.awt.image.BufferedImage
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * TIFFs for the specs, written by Java's own TIFF writer: one page per invented text, drawn on the page - and changed
 * where a spec needs a file a scanner would not write (a page declaring gigabytes, a compression Java does not read, a
 * page directory pointing back to the first).
 */
class Tiffs {

    /** Java's TIFF writer's names: bilevel fax compression and the usual lossless one. */
    static final String CCITT_G4 = "CCITT T.6"
    static final String LZW = "LZW"

    /** One page per text, compressed as asked: black and white for the fax compressions, colour for the others. */
    static byte[] tiff(List<String> pages, String compression = LZW, int width = 400, int height = 120) {
        def writer = ImageIO.getImageWritersByFormatName("tiff").next()
        def out = new ByteArrayOutputStream()
        ImageIO.createImageOutputStream(out).withCloseable { stream ->
            writer.output = stream
            writer.prepareWriteSequence(null)
            pages.each { text ->
                def parameters = writer.defaultWriteParam
                parameters.compressionMode = ImageWriteParam.MODE_EXPLICIT
                parameters.compressionType = compression
                writer.writeToSequence(new IIOImage(page(text, compression.startsWith("CCITT"), width, height), null, null),
                        parameters)
            }
            writer.endWriteSequence()
        }
        writer.dispose()
        out.toByteArray()
    }

    /** Pages of the given numbers' texts - "Seite 1 der Musterfirma", ... */
    static byte[] pages(int count, String compression = CCITT_G4, int width = 64, int height = 32) {
        tiff((1..count).collect { "Seite ${it} der Musterfirma".toString() }, compression, width, height)
    }

    /** A grey page stored uncompressed in one strip, as scanners write it - the strip declaring this many rows. */
    static byte[] singleStrip(int width, int height, long rowsPerStrip) {
        def tags = [[IMAGE_WIDTH, width], [IMAGE_LENGTH, height], [258, 8], [COMPRESSION, 1], [262, 1], [STRIP_OFFSETS, 0],
                    [277, 1], [ROWS_PER_STRIP, rowsPerStrip], [279, width * height]]
        int data = 8 + 2 + tags.size() * 12 + 4
        def file = ByteBuffer.allocate(data + width * height).order(ByteOrder.LITTLE_ENDIAN)
        file.put("II".bytes).putShort((short) 42).putInt(8).putShort((short) tags.size())
        tags.each { tag, value -> file.putShort((short) tag).putShort((short) 4).putInt(1).putInt((int) (tag == STRIP_OFFSETS ? data : value)) }
        file.array()
    }

    /** The file with a tag of a page's directory set to another value (an inline SHORT or LONG of one value). */
    static byte[] withTag(byte[] tiff, int page, int tag, long value) {
        def copy = tiff.clone() as byte[]
        def buffer = buffer(copy)
        int directory = directories(copy)[page - 1]
        int entries = buffer.getShort(directory) & 0xffff
        for (int i = 0; i < entries; i++) {
            int entry = directory + 2 + 12 * i
            if ((buffer.getShort(entry) & 0xffff) != tag) {
                continue
            }
            assert buffer.getInt(entry + 4) == 1: "tag ${tag} holds more than one value"
            int type = buffer.getShort(entry + 2)
            if (type == 3) {
                buffer.putShort(entry + 8, value as short)
            } else {
                buffer.putInt(entry + 8, value as int)
            }
            return copy
        }
        throw new IllegalArgumentException("page ${page} has no tag ${tag}")
    }

    /** The last page's directory points back to the first: the chain of pages never ends. */
    static byte[] circular(byte[] tiff) {
        def copy = tiff.clone() as byte[]
        def buffer = buffer(copy)
        List<Integer> directories = directories(copy)
        int last = directories.last()
        buffer.putInt(last + 2 + 12 * (buffer.getShort(last) & 0xffff), directories.first())
        copy
    }

    static final int IMAGE_WIDTH = 256
    static final int IMAGE_LENGTH = 257
    static final int COMPRESSION = 259
    static final int STRIP_OFFSETS = 273
    static final int ROWS_PER_STRIP = 278
    /** A compression Java's reader does not know: JBIG. */
    static final int JBIG = 9

    private static BufferedImage page(String text, boolean bilevel, int width, int height) {
        def image = new BufferedImage(width, height, bilevel ? BufferedImage.TYPE_BYTE_BINARY : BufferedImage.TYPE_INT_RGB)
        def graphics = image.createGraphics()
        graphics.color = Color.WHITE
        graphics.fillRect(0, 0, width, height)
        graphics.color = Color.BLACK
        graphics.font = new Font(Font.SANS_SERIF, Font.PLAIN, Math.max(8, (height / 4) as int))
        graphics.drawString(text, 4, (height / 2) as int)
        graphics.dispose()
        image
    }

    private static List<Integer> directories(byte[] tiff) {
        def buffer = buffer(tiff)
        List<Integer> directories = []
        int offset = buffer.getInt(4)
        while (offset != 0 && !directories.contains(offset)) {
            directories << offset
            offset = buffer.getInt(offset + 2 + 12 * (buffer.getShort(offset) & 0xffff))
        }
        directories
    }

    private static ByteBuffer buffer(byte[] tiff) {
        ByteBuffer.wrap(tiff).order(tiff[0] == (0x49 as byte) ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN)
    }
}
