package de.alpdesk.services.document

import org.apache.poi.poifs.filesystem.DirectoryEntry
import org.apache.poi.poifs.filesystem.POIFSFileSystem

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.time.Instant

/**
 * Outlook messages (.msg) with invented content, for the specs. POI reads them but cannot write one, so they are
 * written here as what they are - an OLE2 container of MAPI properties ([MS-OXMSG]): each string a stream
 * "__substg1.0_<id><type>" in UTF-16LE, the fixed-size ones (dates, a recipient's kind) in "__properties_version1.0",
 * a recipient and an attachment a storage of their own, an attached message a storage inside its attachment.
 * Nothing of the machine that runs the specs goes into them.
 */
class OutlookMail {

    private static final int STRING = 0x001F
    private static final int BINARY = 0x0102
    private static final int LONG = 0x0003
    private static final int TIME = 0x0040

    /**
     * A message: subject, from [name, email], to and cc lists of [name, email or X.500 name], date, body, html, messageClass,
     * attachments - each [name: ..., data: bytes, contentId: ...] or [message: a map like this one].
     */
    static byte[] msg(Map mail) {
        def container = new POIFSFileSystem()
        write(container.root, mail, false)
        def out = new ByteArrayOutputStream()
        container.writeFilesystem(out)
        container.close()
        out.toByteArray()
    }

    /** A message not saved as Unicode: its strings in the code page (type 001E), which two properties name. */
    static byte[] ansiMsg(int codePage, String subject, String body, int namedCodePage = codePage) {
        def container = new POIFSFileSystem()
        [0x001A: "IPM.Note", 0x0037: subject, 0x1000: body].each { id, value ->
            container.root.createDocument(String.format("__substg1.0_%04X001E", id),
                    new ByteArrayInputStream(value.getBytes("windows-" + codePage)))
        }
        properties(container.root, new byte[32], [(0x3FFD << 16 | LONG): namedCodePage as long, (0x3FDE << 16 | LONG): namedCodePage as long])
        def out = new ByteArrayOutputStream()
        container.writeFilesystem(out)
        container.close()
        out.toByteArray()
    }

    private static void write(DirectoryEntry directory, Map mail, boolean embedded) {
        string(directory, 0x001A, mail.messageClass ?: "IPM.Note")
        if (mail.subject != null) {
            string(directory, 0x0037, mail.subject as String)
        }
        if (mail.from != null) {
            string(directory, 0x0C1A, (mail.from as List)[0] as String)
            string(directory, 0x0C1F, (mail.from as List)[1] as String)
        }
        if (mail.body != null) {
            string(directory, 0x1000, mail.body as String)
        }
        if (mail.html != null) {
            string(directory, 0x1013, mail.html as String)
        }
        if (mail.rtf != null) {
            directory.createDocument(String.format("__substg1.0_1009%04X", BINARY), new ByteArrayInputStream(uncompressedRtf(mail.rtf as String)))
        }
        def recipients = (mail.to ?: []).collect { [it, 1] } + (mail.cc ?: []).collect { [it, 2] }
        def attachments = (mail.attachments ?: []) as List<Map>
        def header = ByteBuffer.allocate(embedded ? 24 : 32).order(ByteOrder.LITTLE_ENDIAN)
        header.position(8)
        header.putInt(recipients.size()).putInt(attachments.size()).putInt(recipients.size()).putInt(attachments.size())
        def date = mail.date as Instant
        properties(directory, header.array(), date == null ? [:] : [(0x0039 << 16 | TIME): filetime(date)])
        recipients.eachWithIndex { recipient, i ->
            def storage = directory.createDirectory(String.format("__recip_version1.0_#%08X", i))
            string(storage, 0x3001, (recipient[0] as List)[0] as String)
            // an Exchange recipient has no SMTP address, only its X.500 name ("/O=...")
            def address = (recipient[0] as List)[1] as String
            string(storage, address.startsWith("/") ? 0x3003 : 0x39FE, address)
            properties(storage, new byte[8], [(0x0C15 << 16 | LONG): recipient[1] as long])
        }
        attachments.eachWithIndex { attachment, i ->
            def storage = directory.createDirectory(String.format("__attach_version1.0_#%08X", i))
            if (attachment.name != null) {
                string(storage, 0x3707, attachment.name as String)
            }
            if (attachment.contentId != null) {
                string(storage, 0x3712, attachment.contentId as String)
            }
            if (attachment.message != null) {
                write(storage.createDirectory("__substg1.0_3701000D"), attachment.message as Map, true)
            } else {
                storage.createDocument(String.format("__substg1.0_3701%04X", BINARY), new ByteArrayInputStream(attachment.data as byte[]))
            }
            properties(storage, new byte[8], [:])
        }
    }

    /** PR_RTF_COMPRESSED in its uncompressed form ([MS-OXRTFCP]: the magic "MELA", the RTF as it is). */
    private static byte[] uncompressedRtf(String rtf) {
        def raw = rtf.getBytes("US-ASCII")
        ByteBuffer.allocate(16 + raw.length).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(raw.length + 12).putInt(raw.length).putInt(0x414C454D).putInt(0).put(raw).array()
    }

    private static void string(DirectoryEntry directory, int id, String value) {
        directory.createDocument(String.format("__substg1.0_%04X%04X", id, STRING),
                new ByteArrayInputStream(value.getBytes(StandardCharsets.UTF_16LE)))
    }

    /** The fixed-size properties: the header, then 16 bytes each - tag, flags, value. */
    private static void properties(DirectoryEntry directory, byte[] header, Map<Integer, Long> values) {
        def stream = ByteBuffer.allocate(header.length + 16 * values.size()).order(ByteOrder.LITTLE_ENDIAN)
        stream.put(header)
        values.each { tag, value -> stream.putInt(tag).putInt(6).putLong(value) }
        directory.createDocument("__properties_version1.0", new ByteArrayInputStream(stream.array()))
    }

    /** 100-nanosecond intervals since 1 January 1601. */
    private static long filetime(Instant time) {
        (time.epochSecond + 11_644_473_600L) * 10_000_000L
    }
}
