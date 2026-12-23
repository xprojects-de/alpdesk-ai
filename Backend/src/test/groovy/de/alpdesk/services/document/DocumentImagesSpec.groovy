package de.alpdesk.services.document

import de.alpdesk.services.common.ServiceException
import org.apache.pdfbox.cos.COSName
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory
import spock.lang.Specification

import javax.imageio.ImageIO
import java.awt.image.BufferedImage
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

/**
 * Images, TIFF pages and PDF pages for a model: never held in memory at their full size - an image or a page may
 * declare any size in a few kilobytes.
 */
class DocumentImagesSpec extends Specification {

    def "an image declaring more pixels than any camera is refused before it is decoded"() {
        when: "a PNG of a few bytes that says 40,000 x 40,000 pixels - gigabytes once decoded"
        DocumentImages.imageAsJpeg(pngDeclaring(40_000, 40_000))

        then:
        def e = thrown(ServiceException)
        e.message == "The image is too large - at most 200 megapixels"
    }

    def "a large image is decoded at about the size a model gets"() {
        when:
        def jpeg = ImageIO.read(new ByteArrayInputStream(DocumentImages.imageAsJpeg(png(4100, 100))))

        then:
        jpeg.width == DocumentImages.MAX_EDGE
    }

    def "a page of any declared size is rendered at most MAX_EDGE pixels long"() {
        given: "a page of 200 x 200 inches - 24,000 pixels square at 120 dpi"
        def pdf = new ByteArrayOutputStream()
        new PDDocument().withCloseable { document ->
            document.addPage(new PDPage(new PDRectangle(14_400, 14_400)))
            document.save(pdf)
        }

        when:
        def page = ImageIO.read(new ByteArrayInputStream(DocumentImages.renderPages(pdf.toByteArray(), 1, 1).images().first()))

        then:
        Math.max(page.width, page.height) <= DocumentImages.MAX_EDGE
    }

    def "a PDF holding an image that declares more pixels than a scan has is refused before it is decoded"() {
        given: "a page drawing a 1 x 1 image whose dictionary says 40,000 x 40,000 pixels - gigabytes once decoded"
        def pdf = new ByteArrayOutputStream()
        new PDDocument().withCloseable { document ->
            def page = new PDPage(PDRectangle.A4)
            document.addPage(page)
            def image = LosslessFactory.createFromImage(document, new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB))
            image.COSObject.setInt(COSName.WIDTH, 40_000)
            image.COSObject.setInt(COSName.HEIGHT, 40_000)
            new PDPageContentStream(document, page).withCloseable { it.drawImage(image, 0, 0, 100, 100) }
            document.save(pdf)
        }

        when:
        DocumentImages.renderPages(pdf.toByteArray(), 1, 1)

        then:
        def e = thrown(ServiceException)
        e.message == "The image is too large - at most 40 megapixels"
    }

    def "a PDF's image of a few pixels whose data unpacks to megabytes is refused before PDFBox unpacks it"() {
        given: "a 1 x 1 image with 2 MB of packed data - PDFBox unpacks all of it into memory, gigabytes from a small file"
        def pdf = new ByteArrayOutputStream()
        new PDDocument().withCloseable { document ->
            def page = new PDPage(PDRectangle.A4)
            document.addPage(page)
            def image = LosslessFactory.createFromImage(document, new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB))
            image.COSObject.createOutputStream(COSName.FLATE_DECODE).withCloseable { it.write(new byte[2 * 1024 * 1024]) }
            new PDPageContentStream(document, page).withCloseable { it.drawImage(image, 0, 0, 100, 100) }
            document.save(pdf)
        }

        when:
        DocumentImages.renderPages(pdf.toByteArray(), 1, 1)

        then:
        def e = thrown(ServiceException)
        e.message == "The document unpacks into more than 1 MB"
    }

    def "a TIFF's pages are read one by one - #compression"() {
        given:
        def tiff = Tiffs.tiff(["Wartung Kran 2", "Prüfung Hebebühne", "Lager Halle 1"], compression)

        when:
        def pages = DocumentImages.pages(tiff)
        def count = pages.count()
        def first = ImageIO.read(new ByteArrayInputStream(pages.pageAsJpeg(1)))
        def third = ImageIO.read(new ByteArrayInputStream(pages.pageAsJpeg(3)))
        pages.close()

        then:
        count == 3
        [first.width, first.height] == [400, 120]
        [third.width, third.height] == [400, 120]

        and: "an image is read as its first page"
        ImageIO.read(new ByteArrayInputStream(DocumentImages.imageAsJpeg(tiff))).width == 400

        where:
        compression << [Tiffs.CCITT_G4, "CCITT T.4", "CCITT RLE", Tiffs.LZW, "PackBits", "Deflate", "JPEG"]
    }

    def "every other image has one page - an animated GIF's frames are no pages"() {
        given:
        def writer = ImageIO.getImageWritersByFormatName("gif").next()
        def gif = new ByteArrayOutputStream()
        ImageIO.createImageOutputStream(gif).withCloseable { stream ->
            writer.output = stream
            writer.prepareWriteSequence(null)
            3.times { writer.writeToSequence(new javax.imageio.IIOImage(new BufferedImage(20, 20, BufferedImage.TYPE_INT_RGB), null, null), null) }
            writer.endWriteSequence()
        }

        expect:
        DocumentImages.pages(gif.toByteArray()).withCloseable { it.count() } == 1
        DocumentImages.pages(png(30, 20)).withCloseable { it.count() } == 1
    }

    def "a TIFF page declaring #declared is refused before it is decoded"() {
        given: "a TIFF of a few kilobytes whose first page says it is larger than it is"
        def tiff = Tiffs.withTag(Tiffs.withTag(Tiffs.withTag(Tiffs.tiff(["Musterfirma"], compression), 1,
                Tiffs.IMAGE_WIDTH, size), 1, Tiffs.IMAGE_LENGTH, size), 1, Tiffs.ROWS_PER_STRIP, size)

        when:
        DocumentImages.pages(tiff).withCloseable { it.pageAsJpeg(1) }

        then:
        def e = thrown(ServiceException)
        e.message == message

        where:
        declared                                          | compression     | size   || message
        "more than 200 megapixels"                        | Tiffs.CCITT_G4  | 40_000 || "The image is too large - at most 200 megapixels"
        "a strip of 190 MB (8,000 x 8,000 in colour)"     | Tiffs.LZW       | 8_000  || "A page of the image is stored in a block of more than 128 MB"
    }

    def "a TIFF page in one strip that declares more rows than the page has is read - the strip holds the page's"() {
        expect: "an A4 page at 300 dpi: 65,535 rows of it would be 162 MB, its 3,508 are 9"
        DocumentImages.pages(Tiffs.singleStrip(2480, 3508, 65_535)).withCloseable { it.pageAsJpeg(1) }.length > 0
    }

    def "a TIFF page Java cannot decode (#reason) is refused - the pages around it are read"() {
        given:
        def tiff = Tiffs.withTag(Tiffs.pages(3), 2, tag, value)

        when:
        def pages = DocumentImages.pages(tiff)

        then:
        pages.count() == 3
        pages.pageAsJpeg(1).length > 0
        pages.pageAsJpeg(3).length > 0

        when:
        pages.pageAsJpeg(2)

        then:
        def e = thrown(ServiceException)
        e.message == "The image could not be read"

        cleanup:
        pages?.close()

        where:
        reason                                  | tag                 | value
        "a compression it does not know: JBIG"  | Tiffs.COMPRESSION   | Tiffs.JBIG
        "its data beyond the end of the file"   | Tiffs.STRIP_OFFSETS | 10_000_000
    }

    def "a TIFF whose last page points back to the first is counted up to a limit - not for ever"() {
        given:
        def tiff = Tiffs.circular(Tiffs.pages(2))

        expect:
        DocumentImages.pages(tiff).withCloseable { it.count() } == DocumentImages.MAX_COUNTED_PAGES
    }

    def "Java's own reader is the only one for an image - no library brings a second for the same type: #type"() {
        expect: "build.gradle leaves jai-imageio out: its readers allocate what a file declares its data to be"
        ImageIO.createImageInputStream(new ByteArrayInputStream(image)).withCloseable { input ->
            ImageIO.getImageReaders(input).collect { it.class.name } == [reader]
        }

        where:
        type   | image          | reader
        "PNG"  | png(8, 8)      | "com.sun.imageio.plugins.png.PNGImageReader"
        "BMP"  | bmp(8, 8)      | "com.sun.imageio.plugins.bmp.BMPImageReader"
        "TIFF" | Tiffs.pages(1) | "com.sun.imageio.plugins.tiff.TIFFImageReader"
    }

    def "a BMP of a few bytes declaring 2 GB of compressed data is not given the memory it asks for"() {
        given: "a run-length encoded BMP whose header says its data is 2 GB long - a library's reader allocates that"
        def header = ByteBuffer.allocate(54 + 1024 + 4).order(ByteOrder.LITTLE_ENDIAN)
        header.put("BM".bytes).putInt(54 + 1024 + 4).putInt(0).putInt(54 + 1024)
        header.putInt(40).putInt(4).putInt(4).putShort((short) 1).putShort((short) 8).putInt(1)
        header.putInt(0x7FFFFFF0).putInt(0).putInt(0).putInt(0).putInt(0)

        when: "read as an image - refused or read, whatever Java makes of it"
        try {
            DocumentImages.imageAsJpeg(header.array())
        } catch (ServiceException ignored) {
        }

        then: "no OutOfMemoryError"
        noExceptionThrown()
    }

    def "a BMP that holds another image instead of pixels is refused - Java's reader allocates what its header says: #holds"() {
        given: "60 bytes whose header says the image inside is 2 GB long"
        def header = ByteBuffer.allocate(60).order(ByteOrder.LITTLE_ENDIAN)
        header.put("BM".bytes).putInt(60).putInt(0).putInt(54)
        header.putInt(40).putInt(10).putInt(10).putShort((short) 1).putShort((short) 24).putInt(compression)
        header.putInt(0x7FFFFFF0).putInt(0).putInt(0).putInt(0).putInt(0)

        when:
        DocumentImages.imageAsJpeg(header.array())

        then:
        def e = thrown(ServiceException)
        e.message == "The image could not be read"

        where:
        holds    | compression
        "a JPEG" | 4
        "a PNG"  | 5
    }

    def "a file of no image Java reads is refused"() {
        when:
        DocumentImages.pages("Musterfirma".getBytes("UTF-8"))

        then:
        def e = thrown(ServiceException)
        e.message == "The image could not be read"
    }

    private static byte[] bmp(int width, int height) {
        def out = new ByteArrayOutputStream()
        ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), "bmp", out)
        out.toByteArray()
    }

    private static byte[] png(int width, int height) {
        def out = new ByteArrayOutputStream()
        ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), "png", out)
        out.toByteArray()
    }

    /** A real 1 x 1 PNG whose header claims another size (with the header's checksum fixed). */
    private static byte[] pngDeclaring(int width, int height) {
        byte[] bytes = png(1, 1)
        ByteBuffer.wrap(bytes, 16, 8).putInt(width).putInt(height)
        def crc = new CRC32()
        crc.update(bytes, 12, 17)
        ByteBuffer.wrap(bytes, 29, 4).putInt((int) crc.value)
        bytes
    }
}
