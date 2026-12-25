package de.alpdesk.services.document

import jakarta.mail.Message
import jakarta.mail.Part
import jakarta.mail.Session
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeBodyPart
import jakarta.mail.internet.MimeMessage
import jakarta.mail.internet.MimeMultipart

import java.time.Instant

/** Mails as .eml files with invented senders and text (example.com, Musterfirma), written with jakarta.mail. */
class MimeMails {

    static final Instant SENT = Instant.parse("2026-03-14T09:30:00Z")

    /** A mail of a plain text, an HTML text or both; attachments [name: bytes]; forwarded mails attached. */
    static byte[] eml(Map mail) {
        def message = message(mail.subject as String ?: "Wartung der Anlage")
        def text = body(mail.text as String, mail.html as String, mail.logo as boolean)
        def attachments = (mail.attachments ?: [:]) as Map<String, byte[]>
        def forwarded = (mail.forwarded ?: []) as List<byte[]>
        if (attachments.isEmpty() && forwarded.isEmpty()) {
            message.setContent(text)
        } else {
            def mixed = new MimeMultipart("mixed")
            mixed.addBodyPart(new MimeBodyPart().tap { setContent(text) })
            attachments.each { name, content ->
                mixed.addBodyPart(new MimeBodyPart().tap {
                    setContent(content, "application/octet-stream")
                    setFileName(name)
                    setDisposition(Part.ATTACHMENT)
                })
            }
            forwarded.each { bytes ->
                def inner = new MimeMessage(session(), new ByteArrayInputStream(bytes))
                mixed.addBodyPart(new MimeBodyPart().tap { setContent(inner, "message/rfc822") })
            }
            message.setContent(mixed)
        }
        bytes(message)
    }

    /** A mail as its sender wrote it: the headers given, the body as it stands (already encoded). */
    static byte[] raw(List<String> headers, String body) {
        ((["From: Anna Beispiel <anna@musterfirma.example.com>", "To: werkstatt@example.com",
           "Date: Sat, 14 Mar 2026 10:30:00 +0100", "MIME-Version: 1.0"] + headers + ["", body, ""]).join("\r\n"))
                .getBytes("US-ASCII")
    }

    static byte[] bytes(MimeMessage message) {
        message.saveChanges()
        new ByteArrayOutputStream().tap { message.writeTo(it) }.toByteArray()
    }

    static MimeMessage message(String subject) {
        def message = new MimeMessage(session())
        message.setFrom(new InternetAddress("anna@musterfirma.example.com", "Anna Beispiel", "UTF-8"))
        message.setRecipient(Message.RecipientType.TO, new InternetAddress("werkstatt@example.com"))
        message.setRecipient(Message.RecipientType.CC, new InternetAddress("buero@example.com", "Büro Musterfirma", "UTF-8"))
        message.setSubject(subject, "UTF-8")
        message.setSentDate(Date.from(SENT))
        message
    }

    private static MimeMultipart body(String text, String html, boolean logo) {
        def alternative = new MimeMultipart("alternative")
        if (text != null) {
            alternative.addBodyPart(new MimeBodyPart().tap { setText(text, "UTF-8") })
        }
        if (html != null) {
            def htmlPart = new MimeBodyPart().tap { setText(html, "UTF-8", "html") }
            if (logo) {
                def related = new MimeMultipart("related")
                related.addBodyPart(htmlPart)
                related.addBodyPart(new MimeBodyPart().tap {
                    setContent([0x89, 0x50, 0x4E, 0x47] as byte[], "image/png")
                    setFileName("logo.png")
                    setContentID("<logo>")
                    setDisposition(Part.INLINE)
                })
                alternative.addBodyPart(new MimeBodyPart().tap { setContent(related) })
            } else {
                alternative.addBodyPart(htmlPart)
            }
        }
        alternative
    }

    private static Session session() {
        Session.getInstance(new Properties())
    }
}
