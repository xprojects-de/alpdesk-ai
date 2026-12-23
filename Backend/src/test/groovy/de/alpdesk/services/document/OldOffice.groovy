package de.alpdesk.services.document

import org.apache.poi.hslf.usermodel.HSLFSlideShow
import org.apache.poi.hssf.record.crypto.Biff8EncryptionKey
import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.hwpf.HWPFDocument
import org.apache.poi.poifs.filesystem.POIFSFileSystem
import org.apache.poi.sl.usermodel.PictureData
import org.apache.poi.ss.usermodel.Workbook

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

/**
 * Files of the old binary Office formats with invented text, for the specs. Excel and PowerPoint are written by POI;
 * POI cannot write a Word file from nothing, so the Word file is a fixture (made with macOS's textutil from invented
 * HTML, no author in it) - and changed here through POI where a spec needs it.
 */
class OldOffice {

    /** A Word file: a heading, a paragraph with umlauts and a table of three rows. */
    static byte[] doc() {
        OldOffice.getResourceAsStream("/documents/wartungsplan.doc").bytes
    }

    /** An Excel file of two sheets. */
    static byte[] xls(String sheetText = "Brennerdüse Größe 3") {
        write(null) { OutputStream out -> workbook(sheetText).write(out) }
    }

    /** A PowerPoint file of two slides. */
    static byte[] ppt() {
        write(null) { OutputStream out -> slides().write(out) }
    }

    static byte[] protectedDoc(String password = "geheim") {
        write(password) { OutputStream out -> new HWPFDocument(new ByteArrayInputStream(doc())).write(out) }
    }

    static byte[] protectedXls(String password = "geheim") {
        write(password) { OutputStream out -> workbook("Brennerdüse").write(out) }
    }

    static byte[] protectedPpt(String password = "geheim") {
        write(password) { OutputStream out -> slides().write(out) }
    }

    /** The file with a macro project, as Word keeps one: a storage "Macros" with the VBA modules. */
    static byte[] withMacros(byte[] doc) {
        def container = new POIFSFileSystem(new ByteArrayInputStream(doc))
        def vba = container.root.createDirectory("Macros").createDirectory("VBA")
        vba.createDocument("Module1", new ByteArrayInputStream(
                "Attribute VB_Name = \"Module1\"\r\nSub AutoOpen()\r\n    Shell \"calc.exe\"\r\nEnd Sub\r\n".getBytes("UTF-8")))
        writeContainer(container)
    }

    /** An OLE2 container holding none of the three - what Tika names application/x-tika-msoffice. */
    static byte[] otherOle2() {
        ole2("Inhalt", "Musterfirma".getBytes("UTF-8"))
    }

    static byte[] ole2(String streamName, byte[] content) {
        def container = new POIFSFileSystem()
        container.createDocument(new ByteArrayInputStream(content), streamName)
        writeContainer(container)
    }

    /**
     * A presentation with one EMF drawing that unpacks into this many bytes (zeros, compressed to a thousandth): POI
     * writes a small drawing, whose compressed data in the stream "Pictures" is then replaced - so the file stays small
     * whatever the drawing unpacks to.
     */
    static byte[] pptWithDrawing(long unpackedBytes, boolean smallWindow = false) {
        def show = slides()
        def emf = new byte[200]
        // An EMF header: record type 1, size 88, signature " EMF".
        ByteBuffer.wrap(emf).order(ByteOrder.LITTLE_ENDIAN).putInt(0, 1).putInt(4, 88).putInt(40, 0x464D4520)
        show.slides.first().createPicture(show.addPicture(emf, PictureData.PictureType.EMF))
        def container = new POIFSFileSystem(new ByteArrayInputStream(write(null) { OutputStream out -> show.write(out) }))
        byte[] pictures = container.createDocumentInputStream("Pictures").readAllBytes()
        container.root.getEntry("Pictures").delete()
        byte[] compressed = zeros(unpackedBytes)
        if (smallWindow) {
            // a zlib header declaring a 16 KB window, which the inflater takes like the usual 32 KB one
            compressed[0] = 0x68
            compressed[1] = 0x05
        }
        container.createDocument(new ByteArrayInputStream(withCompressedData(pictures, compressed, unpackedBytes)), "Pictures")
        writeContainer(container)
    }

    /**
     * An Excel file with one EMF drawing that unpacks into this many bytes: POI adds a small drawing, whose compressed
     * data is replaced before the file is written - cut into records of 8 KB, as Excel stores a drawing.
     */
    static byte[] xlsWithDrawing(long unpackedBytes) {
        def workbook = workbook("Brennerdüse")
        int index = workbook.addPicture(new byte[200], Workbook.PICTURE_TYPE_EMF)
        def entry = workbook.workbook.getBSERecord(index)
        byte[] compressed = zeros(unpackedBytes)
        entry.blipRecord.@raw_pictureData = compressed
        entry.blipRecord.compressedSize = compressed.length
        entry.size = entry.blipRecord.recordSize
        write(null) { OutputStream out -> workbook.write(out) }
    }

    /**
     * The picture's record (8 bytes header, its id, 34 bytes metafile header, the compressed data) with other
     * compressed data: the record's length and the header's sizes follow it.
     */
    private static byte[] withCompressedData(byte[] record, byte[] compressed, long unpackedBytes) {
        int instance = (ByteBuffer.wrap(record).order(ByteOrder.LITTLE_ENDIAN).getShort(0) & 0xFFFF) >> 4
        int ids = instance == 0x3D5 ? 32 : 16
        int headerAt = 8 + ids
        def recordHeader = Arrays.copyOfRange(record, 0, 8)
        ByteBuffer.wrap(recordHeader).order(ByteOrder.LITTLE_ENDIAN).putInt(4, ids + 34 + compressed.length)
        def metafileHeader = Arrays.copyOfRange(record, headerAt, headerAt + 34)
        ByteBuffer.wrap(metafileHeader).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(0, (int) Math.min(unpackedBytes, Integer.MAX_VALUE)).putInt(28, compressed.length)
        def out = new ByteArrayOutputStream()
        out.write(recordHeader)
        out.write(record, 8, ids)
        out.write(metafileHeader)
        out.write(compressed)
        out.toByteArray()
    }

    /** Zeros compressed by zlib - written a megabyte at a time, never held whole. */
    private static byte[] zeros(long bytes) {
        def compressed = new ByteArrayOutputStream()
        new DeflaterOutputStream(compressed, new Deflater(Deflater.BEST_COMPRESSION)).withCloseable { zlib ->
            def megabyte = new byte[1024 * 1024]
            for (long written = 0; written < bytes; written += megabyte.length) {
                zlib.write(megabyte)
            }
        }
        compressed.toByteArray()
    }

    private static HSSFWorkbook workbook(String sheetText) {
        def workbook = new HSSFWorkbook()
        workbook.createSheet("Preise").createRow(0).createCell(0).setCellValue(sheetText)
        workbook.createSheet("Termine").createRow(0).createCell(0).setCellValue("Prüfung im März")
        workbook
    }

    private static HSLFSlideShow slides() {
        def show = new HSLFSlideShow()
        show.createSlide().addTitle().setText("Schulung Wärmepumpe")
        show.createSlide().addTitle().setText("Sicherheit für den Außendienst")
        show
    }

    /** Writes with POI - encrypted with the password, if one is given (POI takes it from a thread-local setting). */
    private static byte[] write(String password, Closure writer) {
        def out = new ByteArrayOutputStream()
        Biff8EncryptionKey.setCurrentUserPassword(password)
        try {
            writer(out)
        } finally {
            Biff8EncryptionKey.setCurrentUserPassword(null)
        }
        out.toByteArray()
    }

    private static byte[] writeContainer(POIFSFileSystem container) {
        def out = new ByteArrayOutputStream()
        container.writeFilesystem(out)
        out.toByteArray()
    }
}
