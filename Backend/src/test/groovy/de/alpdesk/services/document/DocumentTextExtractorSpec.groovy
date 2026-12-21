package de.alpdesk.services.document

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import de.alpdesk.services.common.ServiceException
import io.micronaut.http.HttpStatus
import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDDocumentNameDictionary
import org.apache.pdfbox.pdmodel.PDEmbeddedFilesNameTreeNode
import org.apache.pdfbox.pdmodel.common.filespecification.PDComplexFileSpecification
import org.apache.pdfbox.pdmodel.common.filespecification.PDEmbeddedFile
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import org.apache.poi.poifs.crypt.EncryptionInfo
import org.apache.poi.poifs.crypt.EncryptionMode
import org.apache.poi.poifs.filesystem.POIFSFileSystem
import org.apache.poi.xwpf.usermodel.XWPFDocument
import org.slf4j.LoggerFactory
import spock.lang.Specification

import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Only the agreed file types are read - recognised by their content, not their name. */
class DocumentTextExtractorSpec extends Specification {

    DocumentTextExtractor extractor = new DocumentTextExtractor()

    def "reading documents logs no parser Tika failed to load - junrar is excluded on purpose"() {
        given:
        def tikaLoader = (Logger) LoggerFactory.getLogger("org.apache.tika.config.ServiceLoader")
        def logged = new ListAppender<ILoggingEvent>()
        logged.start()
        tikaLoader.addAppender(logged)

        when:
        def reader = new DocumentTextExtractor()
        reader.extract("info.docx", docx("Die Werkstatt ist ab 15 Uhr offen."))
        reader.extract("info.pdf", pdf("Die Werkstatt ist ab 15 Uhr offen."))

        then:
        logged.list.findAll { it.level.isGreaterOrEqual(Level.WARN) }.isEmpty()

        cleanup:
        tikaLoader.detachAppender(logged)
    }

    def "a #kind is read"() {
        when:
        def extracted = extractor.extract(name, content)

        then:
        extracted.mediaType() == type
        extracted.text().contains("Werkstatt")

        where:
        kind       | name            | content                                    | type
        "DOCX"     | "info.docx"     | docx("Die Werkstatt ist ab 15 Uhr offen.")     | "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "PDF"      | "info.pdf"      | pdf("Die Werkstatt ist ab 15 Uhr offen.")      | "application/pdf"
        "text"     | "info.txt"      | bytes("Die Werkstatt ist ab 15 Uhr offen.")    | "text/plain"
        "CSV"      | "preise.csv"    | bytes("Leistung;Preis\nWerkstatt;10")          | "text/csv"
        "Markdown" | "info.md"       | bytes("# Betrieb\n\nDie Werkstatt ist offen") | "text/markdown"
        "log"      | "server.log"    | bytes("08:00 Werkstatt geöffnet")            | "text/x-log"
        "HTML"     | "info.html"     | bytes("<html><body><p>Werkstatt</p></body></html>") | "text/html"
    }

    def "Markdown is read as written - its headings and the blank lines between its paragraphs stay"() {
        given:
        def markdown = "# Betrieb\n\nDie Werkstatt ist offen.\n\n- Montag\n- Dienstag"

        expect:
        extractor.extract("info.md", bytes(markdown)).text() == markdown
    }

    def "a #kind the content mistakes for a mail is read as the text its name says"() {
        when:
        def extracted = extractor.extract(name, bytes(content))

        then:
        extracted.mediaType() == type
        extracted.text().contains(found)

        and: "parsed as that type - a mail parser would take the first line for a header and leave it out"
        extracted.text().contains(firstLine)

        where:
        kind                          | name                  | content                                                                                                         | type         | found                    | firstLine
        // Tika's magic takes "Article" at the start for a Usenet message (message/news).
        "CSV opening with Article"    | "Price List 2026.csv" | "Article,Description,Unit,Price EUR,Delivery time\nMF-1001,Steel bracket 40x40 galvanised,piece,2.40,3 days" | "text/csv"   | "Steel bracket"          | "Article,Description"
        // A mail saved as text: "From:" / "Received:" look like message/rfc822.
        "text opening with From:"     | "mail.txt"            | "From: anna@example.com\nSubject: Werkstatt\n\nDie Werkstatt ist ab 15 Uhr offen."                             | "text/plain" | "Werkstatt ist ab 15 Uhr" | "From: anna@example.com"
        "text opening with Received:" | "mail.txt"            | "Received: from mail.example.com\nFrom: anna@example.com\n\nDie Werkstatt ist offen."                          | "text/plain" | "Werkstatt ist offen"     | "Received: from"
    }

    def "Tika counts the mail types as text - which the rule above rests on"() {
        given:
        def registry = org.apache.tika.mime.MediaTypeRegistry.defaultRegistry

        expect:
        registry.isSpecializationOf(org.apache.tika.mime.MediaType.parse(type), org.apache.tika.mime.MediaType.TEXT_PLAIN)

        where:
        type << ["message/news", "message/rfc822", "text/csv", "text/html", "text/markdown"]
    }

    def "a document with more text than its limit is refused - not held in memory whole"() {
        when:
        extractor.text("export.txt", "text/plain", bytes("x" * (DocumentTextExtractor.MAX_TEXT_CHARACTERS + 1)))

        then:
        def e = thrown(ServiceException)
        e.message == "The document has too much text - at most 20000000 characters"

        expect:
        extractor.text("export.txt", "text/plain", bytes("x" * 1000)).length() == 1000
    }

    def "a spreadsheet of a few kilobytes that unpacks into more than its limit is refused before it is parsed"() {
        given: "shared strings of 201 MB - a parser holds them in memory whole"
        def archive = new ByteArrayOutputStream()
        new ZipOutputStream(archive).withCloseable { zip ->
            zip.putNextEntry(new ZipEntry("xl/sharedStrings.xml"))
            byte[] megabyte = new byte[1024 * 1024]
            201.times { zip.write(megabyte) }
            zip.closeEntry()
        }

        when:
        extractor.text("mappe.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", archive.toByteArray())

        then:
        archive.size() < 1024 * 1024
        def e = thrown(ServiceException)
        e.code() == "document.partTooLarge"
        e.params() == [max: "200"]
    }

    def "a spreadsheet whose parts are modest each but unpack into more than their limit together is refused"() {
        given: "three parts of 180 MB - none above the limit of one part"
        def archive = new ByteArrayOutputStream()
        new ZipOutputStream(archive).withCloseable { zip ->
            byte[] megabyte = new byte[1024 * 1024]
            3.times { sheet ->
                zip.putNextEntry(new ZipEntry("xl/worksheets/sheet${sheet}.xml"))
                180.times { zip.write(megabyte) }
                zip.closeEntry()
            }
        }

        when:
        extractor.text("mappe.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", archive.toByteArray())

        then:
        archive.size() < 1024 * 1024
        def e = thrown(ServiceException)
        e.code() == "document.partTooLarge"
        e.params() == [max: "500"]
    }

    def "a spreadsheet of more parts than a real one has is refused before any is unpacked"() {
        given:
        def archive = new ByteArrayOutputStream()
        new ZipOutputStream(archive).withCloseable { zip ->
            (DocumentTextExtractor.MAX_PARTS + 1).times { part ->
                zip.putNextEntry(new ZipEntry("xl/media/part${part}.bin"))
                zip.closeEntry()
            }
        }

        when:
        extractor.text("mappe.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", archive.toByteArray())

        then:
        def e = thrown(ServiceException)
        e.code() == "document.tooManyParts"
        e.params() == [max: "10000"]
    }

    def "an old Word file is read - its German text and its table"() {
        when:
        def extracted = extractor.extract("wartungsplan.doc", OldOffice.doc())

        then:
        extracted.mediaType() == "application/msword"
        extracted.text().contains("Die Prüfung der Anlage erfolgt halbjährlich. Größere Störungen meldet das Team")
        extracted.text().contains("Brennerdüse")
        extracted.text().contains("Wärmetauscher")
        extracted.text().contains("Außendienst")
    }

    def "an old Excel file is read - every sheet"() {
        when:
        def extracted = extractor.extract("preise.xls", OldOffice.xls())

        then:
        extracted.mediaType() == "application/vnd.ms-excel"
        extracted.text().contains("Preise")
        extracted.text().contains("Brennerdüse Größe 3")
        extracted.text().contains("Termine")
        extracted.text().contains("Prüfung im März")
    }

    def "an old PowerPoint file is read - every slide"() {
        when:
        def extracted = extractor.extract("schulung.ppt", OldOffice.ppt())

        then:
        extracted.mediaType() == "application/vnd.ms-powerpoint"
        extracted.text().contains("Schulung Wärmepumpe")
        extracted.text().contains("Sicherheit für den Außendienst")
    }

    def "a password-protected #kind is refused with a 400 saying so"() {
        when:
        extractor.extract(name, content)

        then:
        def e = thrown(ServiceException)
        e.status() == HttpStatus.BAD_REQUEST
        e.code() == "document.passwordProtected"

        where:
        kind   | name           | content
        "DOC"  | "geheim.doc"   | OldOffice.protectedDoc()
        "XLS"  | "geheim.xls"   | OldOffice.protectedXls()
        "PPT"  | "geheim.ppt"   | OldOffice.protectedPpt()
        // An encrypted OOXML file is an OLE2 container Tika names x-tika-ooxml-protected - once a 415.
        "DOCX" | "geheim.docx"  | protectedDocx()
    }

    def "a renamed file is read as what its content is: #kind"() {
        when:
        def extracted = extractor.extract(name, content)

        then:
        extracted.mediaType() == type
        extracted.text().contains("Werkstatt Süd")

        where:
        kind               | name          | content                                                               | type
        "RTF named .doc"   | "brief.doc"   | bytes("{\\rtf1\\ansi\\deff0 {\\fonttbl {\\f0 Arial;}}\n\\f0 Werkstatt S\\'fcd\\par\n}") | "application/rtf"
        "HTML named .xls"  | "export.xls"  | bytes("<html><body><table><tr><td>Werkstatt Süd</td></tr></table></body></html>") | "text/html"
        "DOC named .txt"   | "notiz.txt"   | OldOffice.doc()                                                       | "application/msword"
    }

    def "a file carrying macros is read as text - the macros are neither run nor read"() {
        when:
        def extracted = extractor.extract("vorlage.doc", OldOffice.withMacros(OldOffice.doc()))

        then:
        extracted.mediaType() == "application/msword"
        extracted.text().contains("Wartungsplan der Musterfirma")
        !extracted.text().contains("AutoOpen")
        !extracted.text().contains("Shell")
    }

    def "an OLE2 file that is none of the three is refused with 415 - also under the name of one: #name"() {
        when:
        extractor.extract(name, OldOffice.otherOle2())

        then:
        def e = thrown(ServiceException)
        e.status() == HttpStatus.UNSUPPORTED_MEDIA_TYPE
        e.params() == [type: "application/x-tika-msoffice"]

        where:
        name << ["daten.bin", "daten.doc", "daten.xls", "daten.ppt", "daten.txt"]
    }

    def "a presentation of a few hundred kilobytes whose drawing unpacks into more than the limit is refused before it is parsed"() {
        given: "one EMF drawing of 600 MB, compressed - POI unpacks it into memory whole while the text is read"
        def presentation = OldOffice.pptWithDrawing(600L * 1024 * 1024)

        when:
        extractor.text("schulung.ppt", "application/vnd.ms-powerpoint", presentation)

        then:
        presentation.length < 1024 * 1024
        def e = thrown(ServiceException)
        e.code() == "document.partTooLarge"
        e.params() == [max: "500"]
    }

    def "a presentation with a modest drawing is read - the drawing is unpacked once, only counted"() {
        expect:
        extractor.extract("schulung.ppt", OldOffice.pptWithDrawing(10L * 1024 * 1024)).text().contains("Schulung")
    }

    def "an OLE2 file full of what looks like compressed data is refused at once - not tried for minutes"() {
        given: "50 MB of zlib headers: every one would cost a call of the inflater"
        def fake = new byte[50 * 1024 * 1024]
        for (int i = 0; i < fake.length; i += 2) {
            fake[i] = 0x78
            fake[i + 1] = (byte) 0x9C
        }
        def container = OldOffice.ole2("WordDocument", fake)

        when:
        long started = System.nanoTime()
        extractor.text("bericht.doc", "application/msword", container)

        then:
        def e = thrown(ServiceException)
        e.code() == "document.tooManyParts"
        (System.nanoTime() - started) / 1_000_000_000 < 10
    }

    def "an OLE2 file of random binary data is not mistaken for one full of compressed data"() {
        given:
        def noise = new byte[50 * 1024 * 1024]
        new Random(21).nextBytes(noise)

        when:
        OleCompressedData.requireModest(OldOffice.ole2("WordDocument", noise))

        then:
        noExceptionThrown()
    }

    def "a #kind is refused with 415 - also under an allowed name"() {
        when:
        extractor.extract(name, content)

        then:
        def e = thrown(ServiceException)
        e.status() == HttpStatus.UNSUPPORTED_MEDIA_TYPE
        e.message.contains("allowed: PDF, DOCX")

        where:
        kind                 | name        | content
        "ZIP archive"        | "a.zip"     | zip()
        "ZIP named like PDF" | "a.pdf"     | zip()
        // junrar is excluded from the build (THIRD-PARTY.md): a RAR is recognised by Tika's own detection and refused.
        "RAR archive"        | "a.rar"     | rar()
        "RAR named like TXT" | "a.txt"     | rar()
        "PNG image"          | "scan.png"  | png()
        "PNG named like TXT" | "scan.txt"  | png()
        "PNG named like CSV" | "preise.csv" | png()
    }

    def "what a document carries inside (an attached archive) is not read - only the agreed types are, and only as a file of their own"() {
        when:
        def extracted = extractor.extract("info.pdf", pdfWithAttachment("Die Werkstatt ist offen.", zip("innen.txt", "Geheimarchiv")))

        then:
        extracted.text().contains("Werkstatt")
        !extracted.text().contains("Geheimarchiv")
    }

    def "an empty document is a 400"() {
        when:
        extractor.extract("leer.txt", new byte[0])

        then:
        def e = thrown(ServiceException)
        e.status() == HttpStatus.BAD_REQUEST
    }

    private static byte[] bytes(String text) {
        text.getBytes("UTF-8")
    }

    private static byte[] docx(String text) {
        def document = new XWPFDocument()
        document.createParagraph().createRun().setText(text)
        def out = new ByteArrayOutputStream()
        document.write(out)
        out.toByteArray()
    }

    private static byte[] protectedDocx() {
        def plain = new ByteArrayOutputStream()
        def document = new XWPFDocument()
        document.createParagraph().createRun().setText("Die Werkstatt ist offen.")
        document.write(plain)
        def container = new POIFSFileSystem()
        def encryptor = new EncryptionInfo(EncryptionMode.agile).getEncryptor()
        encryptor.confirmPassword("geheim")
        encryptor.getDataStream(container).withCloseable { it.write(plain.toByteArray()) }
        def out = new ByteArrayOutputStream()
        container.writeFilesystem(out)
        out.toByteArray()
    }

    private static byte[] zip(String name, String text) {
        def out = new ByteArrayOutputStream()
        new ZipOutputStream(out).withCloseable { zip ->
            zip.putNextEntry(new ZipEntry(name))
            zip.write(bytes(text))
            zip.closeEntry()
        }
        out.toByteArray()
    }

    private static byte[] pdfWithAttachment(String text, byte[] attachment) {
        def document = Loader.loadPDF(pdf(text))
        def file = new PDEmbeddedFile(document, new ByteArrayInputStream(attachment))
        file.setSubtype("application/zip")
        def spec = new PDComplexFileSpecification()
        spec.setFile("anhang.zip")
        spec.setEmbeddedFile(file)
        def names = new PDEmbeddedFilesNameTreeNode()
        names.setNames(["anhang.zip": spec])
        def dictionary = new PDDocumentNameDictionary(document.documentCatalog)
        dictionary.setEmbeddedFiles(names)
        document.documentCatalog.setNames(dictionary)
        def out = new ByteArrayOutputStream()
        document.save(out)
        document.close()
        out.toByteArray()
    }

    private static byte[] pdf(String text) {
        def document = new PDDocument()
        def page = new PDPage()
        document.addPage(page)
        new PDPageContentStream(document, page).withCloseable { stream ->
            stream.beginText()
            stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12)
            stream.newLineAtOffset(50, 700)
            stream.showText(text)
            stream.endText()
        }
        def out = new ByteArrayOutputStream()
        document.save(out)
        document.close()
        out.toByteArray()
    }

    private static byte[] zip() {
        def out = new ByteArrayOutputStream()
        new ZipOutputStream(out).withCloseable { zip ->
            zip.putNextEntry(new ZipEntry("inhalt.txt"))
            zip.write(bytes("Die Werkstatt ist offen"))
            zip.closeEntry()
        }
        out.toByteArray()
    }

    /** The start of a RAR 5 archive - enough for the detection, which reads the signature. */
    private static byte[] rar() {
        def archive = new byte[72]
        byte[] signature = [0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00]
        System.arraycopy(signature, 0, archive, 0, signature.length)
        archive
    }

    def "a knowledge source leaves out what its name says cannot be read: #name"() {
        expect:
        DocumentTextExtractor.readableByName(name, imagesRead) == readable

        where:
        name               | imagesRead || readable
        "handbuch.pdf"     | false      || true
        "HANDBUCH.PDF"     | false      || true
        "angebot.docx"     | false      || true
        "notiz.txt"        | false      || true
        "server.log"       | false      || true
        "liesmich.text"    | false      || true
        "seite.htm"        | false      || true
        "seite.xhtml"      | false      || true
        "readme.markdown"  | false      || true
        "foto.jpg"         | false      || false
        "foto.jpg"         | true       || true
        "plan.PNG"         | true       || true
        "archiv.zip"       | true       || false
        "alt.doc"          | false      || true
        "preise.XLS"       | false      || true
        "schulung.ppt"     | false      || true
        "einstellung.conf" | false      || false
        "ohne-endung"      | false      || false
        "punkt."           | false      || false
    }

    def "every allowed type has an extension; the refusal names them as before"() {
        expect:
        DocumentTextExtractor.TYPES.every { !it.extensions().isEmpty() }
        DocumentTextExtractor.ALLOWED.keySet() == DocumentTextExtractor.TYPES*.mediaType() as Set
        DocumentTextExtractor.ALLOWED_NAMES == "PDF, DOCX, ODT, RTF, TXT, Markdown, HTML, PPTX, XLSX, ODS, CSV, DOC, XLS, PPT"
    }

    /** A 1x1 PNG. */
    private static byte[] png() {
        Base64.decoder.decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg==")
    }
}
