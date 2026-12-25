import org.apache.poi.hslf.usermodel.HSLFSlideShow;
import org.apache.poi.hslf.usermodel.HSLFTextBox;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.poifs.filesystem.DirectoryEntry;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;

import java.awt.Rectangle;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

/**
 * The browser walk's files in the old binary formats nothing on a developer's machine writes: an Excel file (.xls), a
 * PowerPoint file (.ppt) and an Outlook message (.msg), with invented content and a marker each. Run by make.py with
 * the backend's POI on the class path and an invented user name - POI writes the account's name into an Excel file.
 * <p>
 * POI reads an Outlook message but cannot write one: it is written here as what it is, an OLE2 container of MAPI
 * properties ([MS-OXMSG]) - a string a stream "__substg1.0_<id>001F" in UTF-16LE, the fixed-size values in
 * "__properties_version1.0", a recipient and an attachment a storage of their own.
 */
public class OldFiles {

    public static void main(String[] args) throws IOException {
        Path out = Path.of(args[0]);
        xls(out.resolve("pruefliste-kran.xls"));
        ppt(out.resolve("unterweisung-stapler.ppt"));
        msg(out.resolve("rueckruf-ventil.msg"));
    }

    private static void xls(Path file) throws IOException {
        try (HSSFWorkbook workbook = new HSSFWorkbook(); OutputStream out = Files.newOutputStream(file)) {
            Sheet sheet = workbook.createSheet("Prüfliste");
            row(sheet, 0, "Anlage", "Tragkraft in kg", "Nächste Prüfung");
            row(sheet, 1, "Kran 1", "5000", "März 2027");
            row(sheet, 2, "Kran 2", "6300", "Mai 2027");
            row(sheet, 3, "Prüfmarke RUNDGANG-XLS-63", "", "");
            workbook.write(out);
        }
    }

    private static void row(Sheet sheet, int number, String... cells) {
        Row row = sheet.createRow(number);
        for (int i = 0; i < cells.length; i++) {
            row.createCell(i).setCellValue(cells[i]);
        }
    }

    private static void ppt(Path file) throws IOException {
        try (HSLFSlideShow show = new HSLFSlideShow(); OutputStream out = Files.newOutputStream(file)) {
            slide(show, "Unterweisung Gabelstapler der Musterfirma");
            slide(show, "In den Hallen fahren Gabelstapler höchstens 6 km/h. Prüfmarke RUNDGANG-PPT-6.");
            show.write(out);
        }
    }

    private static void slide(HSLFSlideShow show, String text) {
        HSLFTextBox box = show.createSlide().createTextBox();
        box.setAnchor(new Rectangle(40, 40, 640, 200));
        box.setText(text);
    }

    private static void msg(Path file) throws IOException {
        try (POIFSFileSystem container = new POIFSFileSystem(); OutputStream out = Files.newOutputStream(file)) {
            DirectoryEntry root = container.getRoot();
            string(root, 0x001A, "IPM.Note");
            string(root, 0x0037, "Rückruf Sicherheitsventil SV-12");
            string(root, 0x0C1A, "Erika Muster");
            string(root, 0x0C1F, "erika@lieferant.example.com");
            string(root, 0x1000, "Guten Tag,\r\n\r\ndas Sicherheitsventil SV-12 der Charge 0815 wird zurückgerufen und bis "
                    + "zum 30. Juni getauscht. Prüfmarke RUNDGANG-MSG-12.\r\n\r\nGrüße\r\nErika Muster\r\n");
            ByteBuffer header = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN);
            header.position(8);
            header.putInt(1).putInt(1).putInt(1).putInt(1);
            // The time the message was sent (0x0039), as 100-nanosecond intervals since 1601.
            long sent = (Instant.parse("2026-05-04T07:15:00Z").getEpochSecond() + 11_644_473_600L) * 10_000_000L;
            properties(root, header.array(), 0x0039_0040, sent);

            DirectoryEntry recipient = root.createDirectory("__recip_version1.0_#00000000");
            string(recipient, 0x3001, "Instandhaltung Musterfirma");
            string(recipient, 0x39FE, "instandhaltung@musterfirma.example.com");
            properties(recipient, new byte[8], 0x0C15_0003, 1);  // a "To" recipient

            DirectoryEntry attachment = root.createDirectory("__attach_version1.0_#00000000");
            string(attachment, 0x3707, "rueckruf-formular.pdf");
            attachment.createDocument("__substg1.0_37010102",
                    new ByteArrayInputStream("%PDF-1.4 RUNDGANG-NICHT-GELESEN".getBytes(StandardCharsets.US_ASCII)));
            attachment.createDocument("__properties_version1.0", new ByteArrayInputStream(new byte[8]));
            container.writeFilesystem(out);
        }
    }

    private static void string(DirectoryEntry directory, int id, String value) throws IOException {
        directory.createDocument(String.format("__substg1.0_%04X001F", id),
                new ByteArrayInputStream(value.getBytes(StandardCharsets.UTF_16LE)));
    }

    /** The fixed-size properties: the header, then one of 16 bytes - tag, flags, value. */
    private static void properties(DirectoryEntry directory, byte[] header, int tag, long value) throws IOException {
        ByteBuffer stream = ByteBuffer.allocate(header.length + 16).order(ByteOrder.LITTLE_ENDIAN);
        stream.put(header).putInt(tag).putInt(6).putLong(value);
        directory.createDocument("__properties_version1.0", new ByteArrayInputStream(stream.array()));
    }
}
