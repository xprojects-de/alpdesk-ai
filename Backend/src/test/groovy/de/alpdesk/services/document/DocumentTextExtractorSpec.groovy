package de.alpdesk.services.document

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import de.alpdesk.mail.MimeMail
import de.alpdesk.services.common.ServiceException
import io.micronaut.http.HttpStatus
import org.apache.pdfbox.Loader
import org.apache.pdfbox.cos.COSDictionary
import org.apache.pdfbox.cos.COSName
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDDocumentNameDictionary
import org.apache.pdfbox.pdmodel.PDEmbeddedFilesNameTreeNode
import org.apache.pdfbox.pdmodel.common.filespecification.PDComplexFileSpecification
import org.apache.pdfbox.pdmodel.common.filespecification.PDEmbeddedFile
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.PDResources
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.common.PDStream
import org.apache.pdfbox.pdmodel.encryption.AccessPermission
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import org.apache.pdfbox.pdmodel.graphics.PDXObject
import org.apache.pdfbox.pdmodel.graphics.form.PDFormXObject
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import org.apache.poi.poifs.crypt.EncryptionInfo
import org.apache.poi.poifs.crypt.EncryptionMode
import org.apache.poi.poifs.filesystem.POIFSFileSystem
import org.apache.poi.xwpf.usermodel.XWPFDocument
import org.slf4j.LoggerFactory
import spock.lang.Specification

import java.time.Instant
import java.util.zip.DeflaterOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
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

    def "an Office file whose #part unpacks into more than its limit is refused before its type is detected"() {
        when: "detecting opens the file and holds these parts in memory whole"
        extractor.detect("info.docx", blownUp(docx("Die Werkstatt ist offen."), part, newName))

        then:
        def e = thrown(ServiceException)
        e.code() == "document.partTooLarge"
        e.params() == [max: "20"]

        where:
        part                           | newName
        "[Content_Types].xml"          | part
        "_rels/.rels"                  | part
        "docProps/core.xml"            | part
        // found by its content type - the file chooses the name
        "docProps/core.xml"            | "word/any.xml"
    }

    def "an Office file with a part that cannot be unpacked is refused - nothing of it is read uncounted"() {
        given: "a part nobody can unpack - the count ended there, and the parser read on"
        def file = withBrokenPart(docx("Die Werkstatt ist offen."), "customXml/item.xml")

        when:
        extractor.text("info.docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", file)

        then:
        def e = thrown(ServiceException)
        e.code() == "document.unreadable"
    }

    def "a describing part that cannot be unpacked does not end the count of the others"() {
        given:
        def blown = blownUp(docx("Offen."), "docProps/core.xml", "docProps/core.xml")

        when:
        extractor.detect("info.docx", withBrokenPart(blown, "customXml/_rels/item.xml.rels"))

        then:
        def e = thrown(ServiceException)
        e.code() == "document.partTooLarge"
    }

    def "an Office file is counted also with a byte in front, which its reader skips"() {
        given:
        def shifted = new ByteArrayOutputStream()
        shifted.write(0)
        shifted.write(blownUp(docx("Offen."), "docProps/core.xml", "docProps/core.xml"))

        when:
        extractor.detect("info.docx", shifted.toByteArray())

        then:
        def e = thrown(ServiceException)
        e.code() == "document.partTooLarge"
    }

    def "an Office file whose description is made of small tags is refused - each costs far more than its size"() {
        when:
        extractor.detect("info.docx", blownUp(docx("Offen."), "docProps/core.xml", "docProps/core.xml", "--><a/><!--" * 260_000))

        then:
        def e = thrown(ServiceException)
        e.code() == "document.tooManyParts"
        e.params() == [max: "500000"]
    }

    def "a ZIP archive with a large file is still no document, not too large a one"() {
        expect:
        extractor.detect("a.zip", blownUp(zip(), "inhalt.txt", "inhalt.txt")) == "application/zip"
    }

    def "a PDF of a few kilobytes whose page shows more characters than any real one is refused before it is parsed: #kind"() {
        when: "the parser would keep an object for each of them"
        extractor.text("plan.pdf", "application/pdf", content)

        then:
        content.length < 100 * 1024
        def e = thrown(ServiceException)
        e.code() == "document.pageTooMuchText"
        e.params() == [max: "500000"]

        where:
        kind                         | content
        "one long text"              | pdfOf("BT /F1 12 Tf (" + "a" * 500_001 + ") Tj ET", "")
        "a form drawn over and over" | pdfOf("/X1 Do " * 501, "BT /F1 12 Tf (" + "a" * 1000 + ") Tj ET")
    }

    def "a PDF of a few kilobytes whose #kind unpacks into more than its limit is refused before it is parsed"() {
        when:
        extractor.text("plan.pdf", "application/pdf", content)

        then:
        content.length < 100 * 1024
        def e = thrown(ServiceException)
        e.code() == "document.partTooLarge"
        e.params() == [max: "50"]

        where:
        kind   | content
        "page" | pdfOf("(" + "a" * (51 * 1024 * 1024) + ") n", "")
        "form" | pdfOf("/X1 Do", "(" + "a" * (51 * 1024 * 1024) + ") n")
        // unpacked by the parser as soon as the PDF is opened, before any page is known
        "list of packed objects" | pdfWithPackedCatalog(51 * 1024 * 1024)
    }

    def "a PDF is refused by what its text costs: #kind"() {
        when:
        extractor.text("plan.pdf", "application/pdf", content)

        then:
        def e = thrown(ServiceException)
        e.code() == code
        e.params() == [max: max]

        where:
        kind                               | content                                                         || code                    | max
        "many full pages of one content"   | pdfOfPages(45, "BT /F1 12 Tf (" + "a" * 450_000 + ") Tj ET")    || "document.tooMuchText"  | "20000000"
        "a form's data"                    | plainPdf(false, "/AcroForm<</Fields[]/XFA 7 0 R>>", 60)        || "document.partTooLarge" | "50"
        "metadata"                         | plainPdf(false, "/Metadata 7 0 R", 60)                         || "document.partTooLarge" | "50"
        "an encrypted page"                | encrypted(pdfOf("(" + "a" * (51 * 1024 * 1024) + ") n", ""))    || "document.partTooLarge" | "50"
    }

    def "a PDF is read whatever it says or holds beside its text: #kind"() {
        expect:
        extractor.text("plan.pdf", "application/pdf", content).contains("offen")

        where:
        kind                              | content
        "two billion pages"               | replaced(plainPdf(), "/Count 1", "/Count 2000000000")
        "a length missing in its table"   | plainPdf(true)
        "a large attachment"              | pdfWithAttachment("Die Werkstatt ist offen.", new byte[60 * 1024 * 1024])
        "a large image"                   | pdfWithImage(210 * 1024 * 1024)
    }

    def "a PDF broken at byte #position is read or refused with a 400 - never an error of the server"() {
        given:
        def content = pdf("Die Werkstatt ist offen.")
        Arrays.fill(content, position, Math.min(position + 40, content.length), (byte) 0x3C)

        when:
        def refused = null
        try {
            extractor.text("info.pdf", "application/pdf", content)
        } catch (ServiceException e) {
            refused = e
        }

        then:
        refused == null || refused.status() == HttpStatus.BAD_REQUEST

        where:
        position << (10..<pdf("Die Werkstatt ist offen.").length).step(40)
    }

    def "a PDF with a full page and a form is read as before"() {
        expect:
        extractor.text("plan.pdf", "application/pdf", pdfOf("BT /F1 12 Tf (" + "a" * 10_000 + ") Tj ET /X1 Do",
                "BT /F1 12 Tf (Musterfirma) Tj ET")).contains("Musterfirma")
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
        // Office's default password, which POI opens unasked - the guard cannot count what is encrypted.
        "DOC with the default password" | "brief.doc"   | OldOffice.protectedDoc("VelvetSweatshop")
        "XLS with the default password" | "mappe.xls"   | OldOffice.protectedXls("VelvetSweatshop")
        "PPT with the default password" | "folien.ppt"  | OldOffice.protectedPpt("VelvetSweatshop")
        "DOCX with the default password" | "brief.docx" | protectedDocx("VelvetSweatshop")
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

    def "a crafted #file whose drawing unpacks into more than the limit is refused as well"() {
        when:
        extractor.text(name, type, content)

        then:
        content.length < 1024 * 1024
        def e = thrown(ServiceException)
        e.code() == "document.partTooLarge"

        where:
        file                                                    | name           | type                            | content
        "presentation, its zlib stream declaring a 16 KB window" | "schulung.ppt" | "application/vnd.ms-powerpoint" | OldOffice.pptWithDrawing(600L * 1024 * 1024, true)
        "Excel file, the drawing cut into records of 8 KB"       | "preise.xls"   | "application/vnd.ms-excel"      | OldOffice.xlsWithDrawing(600L * 1024 * 1024)
    }

    def "an Excel file with a modest drawing is read"() {
        expect:
        extractor.extract("preise.xls", OldOffice.xlsWithDrawing(10L * 1024 * 1024)).text().contains("Brennerdüse")
    }

    def "a presentation with a modest drawing is read - the drawing is unpacked once, only counted"() {
        expect:
        extractor.extract("schulung.ppt", OldOffice.pptWithDrawing(10L * 1024 * 1024)).text().contains("Schulung")
    }

    def "an OLE2 file whose streams all name the same megabyte is refused before any of them is read"() {
        given: "300 streams that share the sectors of one: 300 MB to read out of a file of 2.5 MB"
        def container = new POIFSFileSystem()
        container.createDocument(new ByteArrayInputStream(new byte[1024 * 1024]), "big")
        300.times { container.createDocument(new ByteArrayInputStream(new byte[5000]), "s${it}") }
        def out = new ByteArrayOutputStream()
        container.writeFilesystem(out)
        def file = out.toByteArray()
        def big = directoryEntry(file, "big")
        300.times {
            System.arraycopy(file, big + 116, file, directoryEntry(file, "s${it}") + 116, 12)
        }

        when:
        extractor.text("bericht.doc", "application/msword", file)

        then:
        def e = thrown(ServiceException)
        e.code() == "document.unreadable"
    }

    def "an Office file with a part packed in a way only a further library unpacks is refused - no error nobody expects"() {
        given: "an ODT whose content is marked as packed with zstd"
        def out = new ByteArrayOutputStream()
        new ZipOutputStream(out).withCloseable { zip ->
            zip.putNextEntry(new ZipEntry("mimetype"))
            zip.write("application/vnd.oasis.opendocument.text".bytes)
            zip.putNextEntry(new ZipEntry("content.xml"))
            zip.write("<office:document-content/>".bytes)
        }
        def file = out.toByteArray()
        def local = lastIndexOf(file, [0x50, 0x4B, 0x03, 0x04] as byte[])
        def central = lastIndexOf(file, [0x50, 0x4B, 0x01, 0x02] as byte[])
        file[local + 8] = 93
        file[central + 10] = 93

        when:
        extractor.text("bericht.odt", "application/vnd.oasis.opendocument.text", file)

        then:
        def e = thrown(ServiceException)
        e.code() == "document.unreadable"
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

    /** Where the directory entry of this name begins in an OLE2 file - its name is its first bytes, in UTF-16. */
    private static int directoryEntry(byte[] file, String name) {
        def entry = (name + "\u0000").getBytes("UTF-16LE")
        for (int at = 512; at < file.length - entry.length; at += 128) {
            if (Arrays.equals(file, at, at + entry.length, entry, 0, entry.length)) {
                return at
            }
        }
        throw new IllegalStateException("No entry " + name)
    }

    private static int lastIndexOf(byte[] file, byte[] signature) {
        for (int at = file.length - signature.length; at >= 0; at--) {
            if (Arrays.equals(file, at, at + signature.length, signature, 0, signature.length)) {
                return at
            }
        }
        throw new IllegalStateException("No such signature")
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

    private static byte[] protectedDocx(String password = "geheim") {
        def plain = new ByteArrayOutputStream()
        def document = new XWPFDocument()
        document.createParagraph().createRun().setText("Die Werkstatt ist offen.")
        document.write(plain)
        def container = new POIFSFileSystem()
        def encryptor = new EncryptionInfo(EncryptionMode.agile).getEncryptor()
        encryptor.confirmPassword(password)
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

    /** The archive with a further part in front whose packed bytes are no deflate stream. */
    private static byte[] withBrokenPart(byte[] archive, String name) {
        def out = new ByteArrayOutputStream()
        def source = new ZipInputStream(new ByteArrayInputStream(archive))
        new ZipOutputStream(out).withCloseable { zip ->
            zip.putNextEntry(new ZipEntry(name))
            zip.write(bytes("a" * 1000))
            for (def entry = source.nextEntry; entry != null; entry = source.nextEntry) {
                zip.putNextEntry(new ZipEntry(entry.name))
                zip.write(source.readAllBytes())
            }
        }
        def file = out.toByteArray()
        // The first block's type 3 does not exist.
        file[30 + name.length()] = 0x07
        file
    }

    /** The archive with 21 MB of comment (blanks in a text) at the end of one of its parts, which may get another name. */
    private static byte[] blownUp(byte[] archive, String part, String newName,
                                  String comment = " " * (21 * 1024 * 1024)) {
        def out = new ByteArrayOutputStream()
        def source = new ZipInputStream(new ByteArrayInputStream(archive))
        new ZipOutputStream(out).withCloseable { zip ->
            for (def entry = source.nextEntry; entry != null; entry = source.nextEntry) {
                def text = new String(source.readAllBytes(), "UTF-8")
                zip.putNextEntry(new ZipEntry(entry.name == part ? newName : entry.name))
                zip.write(bytes(text.replace("/" + part, "/" + newName)))
                if (entry.name == part) {
                    zip.write(bytes("<!--" + comment + "-->"))
                }
            }
        }
        out.toByteArray()
    }

    /** A PDF of one page with this content, a font F1 and a form X1 - both compressed. */
    private static byte[] pdfOf(String pageContent, String formContent) {
        def document = new PDDocument()
        def font = new PDType1Font(Standard14Fonts.FontName.HELVETICA)
        def form = new PDFormXObject(new PDStream(document, new ByteArrayInputStream(bytes(formContent)), COSName.FLATE_DECODE))
        form.setBBox(new PDRectangle(600, 800))
        form.setResources(new PDResources())
        form.resources.put(COSName.getPDFName("F1"), font)
        def page = new PDPage()
        page.setResources(new PDResources())
        page.resources.put(COSName.getPDFName("F1"), font)
        page.resources.put(COSName.getPDFName("X1"), form)
        page.setContents(new PDStream(document, new ByteArrayInputStream(bytes(pageContent)), COSName.FLATE_DECODE))
        document.addPage(page)
        def out = new ByteArrayOutputStream()
        document.save(out)
        document.close()
        out.toByteArray()
    }

    private static byte[] pdfOfPages(int count, String content) {
        def document = Loader.loadPDF(pdfOf(content, ""))
        def page = document.getPage(0)
        (count - 1).times { document.addPage(new PDPage(new COSDictionary(page.COSObject))) }
        saved(document)
    }

    private static byte[] encrypted(byte[] pdf) {
        def document = Loader.loadPDF(pdf)
        document.protect(new StandardProtectionPolicy("owner", "", new AccessPermission()))
        saved(document)
    }

    private static byte[] pdfWithImage(int size) {
        def document = Loader.loadPDF(pdf("Die Werkstatt ist offen."))
        def image = new PDStream(document, new ByteArrayInputStream(new byte[size]), COSName.FLATE_DECODE)
        image.COSObject.setItem(COSName.SUBTYPE, COSName.IMAGE)
        document.getPage(0).resources.put(COSName.getPDFName("I1"), PDXObject.createXObject(image.COSObject, null))
        saved(document)
    }

    private static byte[] saved(PDDocument document) {
        def out = new ByteArrayOutputStream()
        document.save(out)
        document.close()
        out.toByteArray()
    }

    /** A PDF written by hand - its content's length a sixth object, left out of the table when asked. */
    private static byte[] plainPdf(boolean lengthMissing = false, String catalog = "", int extraMb = 0) {
        String text = "BT /F1 12 Tf (Die Werkstatt ist offen.) Tj ET"
        def objects = ["<</Type/Catalog/Pages 2 0 R${catalog}>>", "<</Type/Pages/Kids[3 0 R]/Count 1>>",
                       "<</Type/Page/Parent 2 0 R/MediaBox[0 0 595 842]/Contents 4 0 R/Resources<</Font<</F1 5 0 R>>>>>>",
                       "<</Length 6 0 R>>\nstream\n${text}\nendstream", "<</Type/Font/Subtype/Type1/BaseFont/Helvetica>>",
                       "${text.length()}"]
        if (extraMb > 0) {
            def packed = new ByteArrayOutputStream()
            new DeflaterOutputStream(packed).withCloseable { it.write(new byte[extraMb * 1024 * 1024]) }
            objects << "<</Subtype/Image/Filter/FlateDecode/Length ${packed.size()}>>\nstream\n${packed.toString('ISO-8859-1')}\nendstream"
        }
        def out = new StringBuilder("%PDF-1.7\n")
        def table = new StringBuilder("xref\n0 1\n0000000000 65535 f \n")
        objects.eachWithIndex { object, i ->
            if (i != 5 || !lengthMissing) {
                table << "${i + 1} 1\n${String.format('%010d', out.length())} 00000 n \n"
            }
            out << "${i + 1} 0 obj\n${object}\nendobj\n"
        }
        int start = out.length()
        "${out}${table}trailer<</Root 1 0 R/Size 8>>\nstartxref\n${start}\n%%EOF".getBytes("ISO-8859-1")
    }

    private static byte[] replaced(byte[] content, String from, String to) {
        new String(content, "ISO-8859-1").replace(from, to).getBytes("ISO-8859-1")
    }

    /** A PDF whose catalog is packed into an object stream together with a text of this length (PDF 1.5). */
    private static byte[] pdfWithPackedCatalog(int textLength) {
        String catalog = "<</Type/Catalog/Pages 2 0 R>>"
        String pages = "<</Type/Pages/Kids[]/Count 0>>"
        String offsets = "1 0 2 ${catalog.length()} 5 ${catalog.length() + pages.length()} "
        def packed = new ByteArrayOutputStream()
        new DeflaterOutputStream(packed).withCloseable { it.write(bytes(offsets + catalog + pages + "(" + "a" * textLength + ")")) }
        def out = new ByteArrayOutputStream()
        out.write(bytes("%PDF-1.7\n"))
        int objectStream = out.size()
        out.write(bytes("3 0 obj\n<</Type/ObjStm/N 3/First ${offsets.length()}/Filter/FlateDecode/Length ${packed.size()}>>\nstream\n"))
        out.write(packed.toByteArray())
        out.write(bytes("\nendstream\nendobj\n"))
        int table = out.size()
        def entries = new ByteArrayOutputStream()
        new DataOutputStream(entries).withCloseable { data ->
            [[0, 0, 255], [2, 3, 0], [2, 3, 1], [1, objectStream, 0], [1, table, 0], [2, 3, 2]].each { type, position, index ->
                data.writeByte(type as int)
                data.writeInt(position as int)
                data.writeByte(index as int)
            }
        }
        out.write(bytes("4 0 obj\n<</Type/XRef/Size 6/W[1 4 1]/Root 1 0 R/Length ${entries.size()}>>\nstream\n"))
        out.write(entries.toByteArray())
        out.write(bytes("\nendstream\nendobj\nstartxref\n${table}\n%%EOF"))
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

    def "a TIFF is recognised by its content - #compression - and is no type Tika reads text of"() {
        expect:
        extractor.detect("scan", Tiffs.tiff(["Musterfirma"], compression)) == "image/tiff"
        !DocumentTextExtractor.ALLOWED.containsKey("image/tiff")
        DocumentImages.IMAGES.contains("image/tiff")

        where:
        compression << [Tiffs.CCITT_G4, Tiffs.LZW]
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
        "anfrage.eml"      | false      || true
        "anfrage.MSG"      | false      || true
        "fax.tif"          | false      || false
        "fax.tif"          | true       || true
        "SCAN.TIFF"        | true       || true
        "einstellung.conf" | false      || false
        "ohne-endung"      | false      || false
        "punkt."           | false      || false
    }

    def "a mail is read as its header block and its text - the plain text when it has one, else the HTML's: #kind"() {
        when:
        def extracted = extractor.extract("wartung.eml", MimeMails.eml(text: plain, html: html))

        then:
        extracted.mediaType() == "message/rfc822"
        extracted.text() == "From: Anna Beispiel <anna@musterfirma.example.com>\nTo: werkstatt@example.com\n" +
                "Cc: Büro Musterfirma <buero@example.com>\nDate: 2026-03-14T09:30:00Z\nSubject: Wartung der Anlage\n\n" + expected

        where:
        kind        | plain                              | html                                                                 | expected
        "plain"     | "Die Wartung ist am Montag."       | null                                                                 | "Die Wartung ist am Montag."
        "HTML only" | null                               | "<p>Die Wartung ist am <b>Montag</b>.</p><p>Gr&uuml;&szlig;e</p>"   | "Die Wartung ist am Montag .\nGrüße"
        "both"      | "Die Wartung ist am Montag (Text)." | "<p>Die Wartung ist am Montag (HTML).</p>"                          | "Die Wartung ist am Montag (Text)."
    }

    def "umlauts are read in every encoding a mail uses: #kind"() {
        when:
        def text = extractor.extract("umlaute.eml", MimeMails.raw(headers, body)).text()

        then:
        text.contains("Subject: Grüße aus Überlingen")
        text.contains("Schöne Grüße, Jürgen")

        where:
        kind               | headers                                                                                                                                                 | body
        "quoted-printable" | ["Subject: =?UTF-8?Q?Gr=C3=BC=C3=9Fe_aus_=C3=9Cberlingen?=", "Content-Type: text/plain; charset=UTF-8", "Content-Transfer-Encoding: quoted-printable"] | "Sch=C3=B6ne Gr=C3=BC=C3=9Fe, J=C3=BCrgen"
        "base64"           | ["Subject: =?UTF-8?B?R3LDvMOfZSBhdXMgw5xiZXJsaW5nZW4=?=", "Content-Type: text/plain; charset=UTF-8", "Content-Transfer-Encoding: base64"]              | Base64.encoder.encodeToString("Schöne Grüße, Jürgen".getBytes("UTF-8"))
        "Latin-1 QP"       | ["Subject: =?ISO-8859-1?Q?Gr=FC=DFe_aus_=DCberlingen?=", "Content-Type: text/plain; charset=ISO-8859-1", "Content-Transfer-Encoding: quoted-printable"]  | "Sch=F6ne Gr=FC=DFe, J=FCrgen"
    }

    def "a wrongly declared character set gives wrong umlauts - accepted, the mail is read"() {
        when: "UTF-8 declared as Latin-1"
        def text = extractor.extract("falsch.eml", MimeMails.raw(["Subject: Falsch", "Content-Type: text/plain; charset=ISO-8859-1",
                                                                 "Content-Transfer-Encoding: base64"], Base64.encoder.encodeToString("Grüße".getBytes("UTF-8")))).text()

        then:
        text.contains("GrÃ¼Ã\u009Fe")
    }

    def "a mail's attachments are named in its last line, none of their text read - a forwarded mail neither, an embedded logo not named"() {
        given:
        def forwarded = MimeMails.eml(subject: "Lieferung", text: "Die Lieferung kommt am Dienstag - Geheimtext.")

        when:
        def text = extractor.extract("rechnung.eml", MimeMails.eml(text: "Anbei die Rechnung.", html: "<p>Anbei</p><img src=\"cid:logo\">",
                logo: true, attachments: ["rechnung.pdf": pdf("Rechnungsbetrag Geheimtext"), "preise.xlsx": "Geheimtext".bytes],
                forwarded: [forwarded])).text()

        then:
        text.endsWith("\n\nAttachments: rechnung.pdf, preise.xlsx, Lieferung.eml - not read")
        text.contains("Anbei die Rechnung.")
        !text.contains("Geheimtext")
        !text.contains("Forwarded")
        !text.contains("logo.png")
    }

    def "a mail without attachments has no line naming them"() {
        expect:
        !extractor.extract("kurz.eml", MimeMails.eml(text: "Kurz.")).text().contains("Attachments")
    }

    def "an encrypted mail has no text - a signed one is read, its signature no attachment"() {
        when:
        def encrypted = extractor.extract("geheim.eml", MimeMails.raw(["Subject: Verschlüsselt",
                "Content-Type: application/pkcs7-mime; smime-type=enveloped-data; name=smime.p7m",
                "Content-Disposition: attachment; filename=smime.p7m", "Content-Transfer-Encoding: base64"],
                Base64.encoder.encodeToString(new byte[300])))
        def signed = extractor.extract("signiert.eml", MimeMails.raw(["Subject: Signiert",
                "Content-Type: multipart/signed; protocol=\"application/pkcs7-signature\"; micalg=sha-256; boundary=\"grenze\""],
                ["--grenze", "Content-Type: text/plain; charset=UTF-8", "", "Der Vertrag ist unterschrieben.", "--grenze",
                 "Content-Type: application/pkcs7-signature; name=smime.p7s", "Content-Disposition: attachment; filename=smime.p7s",
                 "Content-Transfer-Encoding: base64", "", Base64.encoder.encodeToString(new byte[90]), "--grenze--"].join("\r\n")))

        then: "the callers refuse an empty text with 400, as an empty file"
        encrypted.mediaType() == "message/rfc822"
        encrypted.text() == ""

        and:
        signed.text().endsWith("Subject: Signiert\n\nDer Vertrag ist unterschrieben.")
    }

    def "a mail named otherwise: #kind"() {
        when:
        def extracted = extractor.extract(name, content)

        then:
        extracted.mediaType() == type
        extracted.text().contains(found)

        where:
        kind                                   | name           | content                                                                   | type                         | found
        "an .eml named .txt is read as text"   | "wartung.txt"  | MimeMails.eml(text: "Die Wartung ist am Montag.")                         | "text/plain"                 | "Content-Transfer-Encoding"
        "an .eml opening with Delivered-To:"   | "wartung.eml"  | ([*"Delivered-To: werkstatt@example.com\r\n".bytes, *MimeMails.eml(text: "Die Wartung.")] as byte[]) | "message/rfc822" | "Subject: Wartung der Anlage"
        "an .eml without a name's help"        | "wartung"      | MimeMails.eml(text: "Die Wartung ist am Montag.")                         | "message/rfc822"             | "Subject: Wartung der Anlage"
        "an .msg named .doc is still a mail"   | "wartung.doc"  | OutlookMail.msg(subject: "Wartung der Anlage", body: "Am Montag.")        | "application/vnd.ms-outlook" | "Subject: Wartung der Anlage"
        "an .msg named .txt is still a mail"   | "wartung.txt"  | OutlookMail.msg(subject: "Wartung der Anlage", body: "Am Montag.")        | "application/vnd.ms-outlook" | "Subject: Wartung der Anlage"
    }

    def "an .eml opening with a header Tika does not know a mail by (#first) is read as a mail, not as text"() {
        given:
        def eml = (first + "\r\n" + new String(MimeMails.eml(text: "Der Brenner wird gewartet.", attachments: ["plan.pdf": pdf("Geheimtext")]), "US-ASCII")).getBytes("US-ASCII")

        when:
        def extracted = extractor.extract("wartung.eml", eml)

        then:
        extracted.mediaType() == "message/rfc822"
        extracted.text().contains("Der Brenner wird gewartet.")
        extracted.text().endsWith("Attachments: plan.pdf - not read")

        where:
        first << ["Authentication-Results: mx.example.com; spf=pass", "Reply-To: buero@example.com"]
    }

    def "a mail whose plain text is blank is read from its HTML text"() {
        expect:
        extractor.extract("angebot.eml", MimeMails.eml(text: " ", html: "<p>Das Angebot liegt bei.</p>")).text().endsWith("Das Angebot liegt bei.")
    }

    def "an Outlook message not saved as Unicode is read in its code page"() {
        expect:
        extractor.extract("przeglad.msg", OutlookMail.ansiMsg(1250, "Przegląd urządzenia", "Zażółć gęślą jaźń")).text()
                .endsWith("Subject: Przegląd urządzenia\n\nZażółć gęślą jaźń")
    }

    def "an Outlook message naming a code page nobody knows is read all the same"() {
        expect:
        extractor.extract("wartung.msg", OutlookMail.ansiMsg(1252, "Wartung", "Am Montag.", 4711)).text().endsWith("Subject: Wartung\n\nAm Montag.")
    }

    def "an Outlook message is read like an .eml - recipients, its text, its attachments named; an attached message and an embedded picture not read"() {
        given:
        def msg = OutlookMail.msg(subject: "Grüße aus Überlingen", from: ["Anna Beispiel", "anna@musterfirma.example.com"],
                to: [["Werkstatt", "werkstatt@example.com"]], cc: [["Büro Musterfirma", "buero@example.com"]],
                date: Instant.parse("2026-03-14T09:30:00Z"), body: "Schöne Grüße, Jürgen\r\n",
                html: "<p>Schöne Grüße</p><img src=\"cid:logo@musterfirma\">",
                attachments: [[name: "rechnung.pdf", data: pdf("Rechnungsbetrag Geheimtext")],
                              [name: "logo.png", data: png(), contentId: "logo@musterfirma"],
                              [message: [subject: "Lieferung", body: "Geheimtext der Lieferung"]]])

        when:
        def extracted = extractor.extract("gruesse.msg", msg)

        then:
        extracted.mediaType() == "application/vnd.ms-outlook"
        extracted.text() == """\
            From: Anna Beispiel <anna@musterfirma.example.com>
            To: Werkstatt <werkstatt@example.com>
            Cc: Büro Musterfirma <buero@example.com>
            Date: 2026-03-14T09:30:00Z
            Subject: Grüße aus Überlingen

            Schöne Grüße, Jürgen

            Attachments: rechnung.pdf, Lieferung.msg - not read""".stripIndent()
    }

    def "an Outlook message with HTML only gives the HTML's text"() {
        expect:
        extractor.extract("html.msg", OutlookMail.msg(subject: "HTML", html: "<p>Die Wartung ist am <b>Montag</b>.</p>")).text()
                .endsWith("Subject: HTML\n\nDie Wartung ist am Montag .")
    }

    def "an Outlook #kind gives whatever text it has"() {
        when:
        def text = extractor.extract("eintrag.msg", OutlookMail.msg(messageClass: messageClass, subject: subject, body: body)).text()

        then:
        text.contains("Subject: " + subject)
        body == null || text.contains(body)

        where:
        kind          | messageClass      | subject                   | body
        "appointment" | "IPM.Appointment" | "Wartung der Anlage"      | "Halle 2, Treffpunkt am Tor."
        "contact"     | "IPM.Contact"     | "Erika Mustermann"        | null
    }

    def "an encrypted Outlook message has no text"() {
        expect:
        extractor.extract("geheim.msg", OutlookMail.msg(messageClass: "IPM.Note.SMIME", subject: "Verschlüsselt",
                attachments: [[name: "smime.p7m", data: new byte[300]]])).text() == ""
    }

    def "an Outlook message is not under the guard of the old Office formats - an attachment unpacking into more than its limit is never unpacked"() {
        given: "an attachment of zlib streams of zeros, more than the guard's 500 MB together"
        def zeros = new ByteArrayOutputStream()
        6.times {
            def deflater = new java.util.zip.DeflaterOutputStream(zeros, new java.util.zip.Deflater(9))
            def block = new byte[1024 * 1024]
            100.times { deflater.write(block) }
            deflater.finish()
        }

        when:
        def text = extractor.extract("gross.msg", OutlookMail.msg(subject: "Archiv", body: "Anbei.",
                attachments: [[name: "archiv.bin", data: zeros.toByteArray()]])).text()

        then:
        text.endsWith("Attachments: archiv.bin - not read")
    }

    def "a mail of 40 MB that is nearly all attachment is read - the attachment named, not decoded"() {
        given:
        def large = new byte[40 * 1024 * 1024]
        new Random(7).nextBytes(large)

        when:
        def eml = extractor.extract("gross.eml", MimeMails.eml(text: "Die Zeichnungen.", attachments: ["zeichnungen.dwg": large]))
        def msg = extractor.extract("gross.msg", OutlookMail.msg(subject: "Zeichnungen", body: "Die Zeichnungen.",
                attachments: [[name: "zeichnungen.dwg", data: large]]))

        then:
        eml.text().endsWith("Die Zeichnungen.\n\nAttachments: zeichnungen.dwg - not read")
        msg.text().endsWith("Die Zeichnungen.\n\nAttachments: zeichnungen.dwg - not read")
    }

    def "nothing an HTML mail points to is fetched - its images and tracking pixel stay where they are"() {
        given: "a server that counts every request"
        def requests = new java.util.concurrent.atomic.AtomicInteger()
        def server = com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange -> requests.incrementAndGet(); exchange.sendResponseHeaders(200, -1); exchange.close() }
        server.start()
        def address = "http://127.0.0.1:${server.address.port}"
        def html = "<p>Neuigkeiten</p><img src=\"${address}/bild.png\"><img src=\"${address}/pixel.gif?id=4711\" width=1 height=1>" +
                "<link rel=\"stylesheet\" href=\"${address}/stil.css\"><iframe src=\"${address}/rahmen\"></iframe>"

        when:
        def eml = extractor.extract("news.eml", MimeMails.eml(html: html)).text()
        def msg = extractor.extract("news.msg", OutlookMail.msg(subject: "News", html: html)).text()

        then:
        eml.contains("Neuigkeiten")
        msg.contains("Neuigkeiten")
        requests.get() == 0

        cleanup:
        server?.stop(0)
    }

    def "a mail that is no mail is refused with 400: #kind"() {
        when:
        extractor.text(name, type, content)

        then:
        def e = thrown(ServiceException)
        e.code() == "document.unreadable"

        where:
        kind                  | name        | type                         | content
        "a broken .msg"       | "kaputt.msg" | "application/vnd.ms-outlook" | "kein OLE2".bytes
    }

    def "an Exchange recipient without an SMTP address is named alone - no part of its X.500 name as an address"() {
        when:
        def text = extractor.extract("intern.msg", OutlookMail.msg(subject: "Intern", body: "Zur Kenntnis.",
                from: ["Anna Beispiel", "/O=MUSTERFIRMA/OU=GRUPPE/CN=RECIPIENTS/CN=ABEISPIEL"],
                to: [["Erika Muster", "/O=MUSTERFIRMA/OU=GRUPPE/CN=RECIPIENTS/CN=EMUSTER"]],
                cc: [["Werkstatt", "werkstatt@example.com"]])).text()

        then:
        text.contains("From: Anna Beispiel\n")
        text.contains("To: Erika Muster\n")
        text.contains("Cc: Werkstatt <werkstatt@example.com>\n")
        !text.contains("CN=")
    }

    def "a mail without a date has no Date line - never a made-up one: #kind"() {
        when:
        def text = extractor.extract(name, content).text()

        then:
        text.contains("Subject: Entwurf")
        !text.contains("Date:")
        !text.contains("1970")

        where:
        kind      | name          | content
        "an .eml" | "entwurf.eml" | "From: anna@musterfirma.example.com\r\nSubject: Entwurf\r\n\r\nNoch nicht gesendet.\r\n".bytes
        "a .msg"  | "entwurf.msg" | OutlookMail.msg(subject: "Entwurf", body: "Noch nicht gesendet.")
    }

    def "a mail of thousands of nested parts is read at once: what lies deeper than 20 levels is left out"() {
        given: "30 000 multiparts inside each other - each level made the mail library search the rest of the mail"
        def levels = 30_000
        def mail = new StringBuilder("From: anna@musterfirma.example.com\r\nSubject: Verschachtelt\r\nMIME-Version: 1.0\r\n")
        levels.times { mail << "Content-Type: multipart/mixed; boundary=b${it}\r\n\r\n--b${it}\r\n" }
        mail << "Content-Type: text/plain\r\n\r\nGanz innen.\r\n"

        when:
        def started = System.currentTimeMillis()
        def text = extractor.extract("tief.eml", mail.toString().bytes).text()

        then: "no text was found above the limit - said where it would be, the mail is listed all the same"
        text.contains("Subject: Verschachtelt")
        text.contains("(the text could not be read)")
        !text.contains("Ganz innen")
        System.currentTimeMillis() - started < 10_000
    }

    def "a mail of more parts than any real one is refused before it is parsed - each would cost memory, however empty"() {
        given:
        def mail = new StringBuilder("From: anna@musterfirma.example.com\r\nSubject: Viele\r\nMIME-Version: 1.0\r\n"
                + "Content-Type: multipart/mixed; boundary=b\r\n\r\n")
        (MimeMail.MAX_BOUNDARY_LINES + 1).times { mail << "--b\r\n\r\n" }

        when:
        extractor.text("viele.eml", "message/rfc822", mail.toString().bytes)

        then:
        def e = thrown(ServiceException)
        e.code() == "document.tooManyParts"
        e.params() == [max: "100000"]
    }

    def "the parts are counted as the mail library reads lines - a line ending with a carriage return alone counts too"() {
        given:
        def mail = new StringBuilder("From: anna@musterfirma.example.com\rSubject: Viele\rMIME-Version: 1.0\r"
                + "Content-Type: multipart/mixed; boundary=b\r\r")
        (MimeMail.MAX_BOUNDARY_LINES + 1).times { mail << "--b\r\r" }

        when:
        extractor.text("viele.eml", "message/rfc822", mail.toString().bytes)

        then:
        def e = thrown(ServiceException)
        e.code() == "document.tooManyParts"
    }

    def "a mail with a header that is not well-formed is read all the same, the header as it was written: #kind"() {
        when:
        def text = extractor.extract("anfrage.eml", MimeMails.raw(headers + ["Subject: Wartung", "Content-Type: text/plain"],
                "Der Brenner wird im April gewartet.")).text()

        then:
        text.contains(line)
        text.contains("Subject: Wartung")
        text.contains("Der Brenner wird im April gewartet.")

        where:
        kind                       | headers                                                  | line
        "recipients by semicolons" | ["Cc: hans@example.com; erika@example.com"]              | "Cc: hans@example.com; erika@example.com"
        "a bracket not closed"     | ["Cc: Hans Beispiel <hans@example.com"]                  | "Cc: Hans Beispiel <hans@example.com"
        "an encoded name"          | ["Cc: =?utf-8?Q?J=C3=BCrgen?= <j@example.com; x@example.com"] | "Cc: Jürgen <j@example.com; x@example.com"
    }

    def "an attachment whose file name is written without quotes is named, the mail read: #disposition"() {
        given:
        def mail = MimeMails.raw(["Subject: Angebot", "Content-Type: multipart/mixed; boundary=b"],
                ["--b", "Content-Type: text/plain", "", "Das Angebot liegt bei.",
                 "--b", "Content-Type: application/pdf", "Content-Disposition: " + disposition, "Content-Transfer-Encoding: base64", "",
                 "JVBERi0xLjQK", "--b--"].join("\r\n"))

        when:
        def text = extractor.extract("angebot.eml", mail).text()

        then:
        text.contains("Das Angebot liegt bei.")
        text.endsWith("Attachments: " + name + " - not read")

        where:
        disposition                               | name
        "attachment; filename=Angebot 2026.pdf"   | "Angebot 2026.pdf"
        "attachment; filename=Angebot(1).pdf"     | "Angebot(1).pdf"
        "attachment; filename=Angebot 1.pdf; size=9" | "Angebot 1.pdf"
        "; filename=\"Angebot.pdf\""              | "Angebot.pdf"
    }

    def "an Outlook message whose text is kept as RTF alone says that its text was not read"() {
        when:
        def text = extractor.extract("archiv.msg", OutlookMail.msg(subject: "Archiviert", rtf: "{\\rtf1 Nur als RTF.}")).text()

        then:
        text.contains("Subject: Archiviert")
        text.contains("(the text could not be read)")
    }

    def "a mail carrying the character no database text takes is read without it - in its text and in an attachment's name"() {
        given:
        def mail = ("From: anna@musterfirma.example.com\r\nSubject: Beleg\r\nMIME-Version: 1.0\r\n"
                + "Content-Type: multipart/mixed; boundary=b\r\n\r\n"
                + "--b\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Transfer-Encoding: quoted-printable\r\n\r\n"
                + "Anbei=00der Beleg.\r\n"
                + "--b\r\nContent-Type: application/pdf\r\n"
                + "Content-Disposition: attachment; filename=\"=?utf-8?Q?beleg=00=0A1.pdf?=\"\r\n\r\nPDF\r\n--b--\r\n").bytes

        when:
        def text = extractor.extract("beleg.eml", mail).text()

        then:
        !text.contains("\u0000")
        text.contains("Anbei\uFFFDder Beleg.")
        text.endsWith("Attachments: beleg__1.pdf - not read")
    }

    def "a mail nested as real ones are keeps its text and its attachment: a forwarded message inside mixed, alternative and related"() {
        expect:
        def text = extractor.extract("echt.eml", MimeMails.eml(text: "Anbei.", html: "<p>Anbei</p>", logo: true,
                attachments: ["plan.pdf": "x".bytes])).text()
        text.contains("Anbei.")
        text.contains("Attachments: plan.pdf - not read")
    }

    def "every allowed type has an extension; the refusal names them as before"() {
        expect:
        DocumentTextExtractor.TYPES.every { !it.extensions().isEmpty() }
        DocumentTextExtractor.ALLOWED.keySet() == DocumentTextExtractor.TYPES*.mediaType() as Set
        DocumentTextExtractor.ALLOWED_NAMES == "PDF, DOCX, ODT, RTF, TXT, Markdown, HTML, PPTX, XLSX, ODS, CSV, DOC, XLS, PPT, EML, MSG"
    }

    /** A 1x1 PNG. */
    private static byte[] png() {
        Base64.decoder.decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg==")
    }
}
