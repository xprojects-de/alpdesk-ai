#!/usr/bin/env python3
"""Makes the browser walk's files (walk.md) into walk/files - run again after a change:

    python3 -I devtools/general-chat-test/walk/make.py

Standard library, plus macOS `say` and `ffmpeg` for the spoken note and the clip (left as they are when one of the two
is missing), macOS `textutil` for the old Word file and `sips` and `tiffutil` for the TIFF scan (each left as it is
without them), and `java` with the backend's POI for the old Excel and PowerPoint files and the Outlook message
(OldFiles.java; left as they are without Java or before the backend was built once). Everything is invented: Musterfirma, example.com, made-up numbers and markers. Each file carries a marker
the walk looks for in the answer - a file read wrongly or not at all shows at once.
"""
import email.message
import email.policy
import io
import pathlib
import shutil
import struct
import subprocess
import zipfile
import zlib

HERE = pathlib.Path(__file__).parent
OUT = HERE / "files"
SAMPLES = HERE.parent.parent / "task-documents"
UPLOADS = HERE.parent / "uploads"


def text(name, content):
    (OUT / name).write_text(content, encoding="utf-8")


def png(width, height, colour):
    """A plain PNG of one colour - the logo."""

    def chunk(kind, data):
        body = kind + data
        return struct.pack(">I", len(data)) + body + struct.pack(">I", zlib.crc32(body))

    row = b"\x00" + bytes(colour) * width
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(row * height)) + chunk(b"IEND", b""))


def office(parts):
    """A minimal OOXML package: {path: xml}."""
    package = io.BytesIO()
    with zipfile.ZipFile(package, "w", zipfile.ZIP_DEFLATED) as archive:
        for path, xml in parts.items():
            archive.writestr(path, xml)
    return package.getvalue()


def docx(paragraphs):
    body = "".join(f"<w:p><w:r><w:t>{line}</w:t></w:r></w:p>" for line in paragraphs)
    return office({
        "[Content_Types].xml": '<?xml version="1.0" encoding="UTF-8"?><Types xmlns="http://schemas.openxmlformats.org/'
                               'package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.'
                               'openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="'
                               'application/xml"/><Override PartName="/word/document.xml" ContentType="application/vnd.'
                               'openxmlformats-officedocument.wordprocessingml.document.main+xml"/></Types>',
        "_rels/.rels": '<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/'
                       'package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/'
                       'officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/></Relationships>',
        "word/document.xml": '<?xml version="1.0" encoding="UTF-8"?><w:document xmlns:w="http://schemas.openxmlformats.'
                             f'org/wordprocessingml/2006/main"><w:body>{body}</w:body></w:document>',
    })


def xlsx(rows):
    def cell(value):
        if isinstance(value, (int, float)):
            return f"<c><v>{value}</v></c>"
        return f'<c t="inlineStr"><is><t>{value}</t></is></c>'

    data = "".join("<row>" + "".join(cell(value) for value in row) + "</row>" for row in rows)
    main = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
    relations = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    return office({
        "[Content_Types].xml": '<?xml version="1.0" encoding="UTF-8"?><Types xmlns="http://schemas.openxmlformats.org/'
                               'package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.'
                               'openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="'
                               'application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.'
                               'openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/'
                               'worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.'
                               'spreadsheetml.worksheet+xml"/></Types>',
        "_rels/.rels": '<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/'
                       f'package/2006/relationships"><Relationship Id="rId1" Type="{relations}/officeDocument" '
                       'Target="xl/workbook.xml"/></Relationships>',
        "xl/workbook.xml": f'<?xml version="1.0" encoding="UTF-8"?><workbook xmlns="{main}" xmlns:r="{relations}">'
                           '<sheets><sheet name="Ersatzteile" sheetId="1" r:id="rId1"/></sheets></workbook>',
        "xl/_rels/workbook.xml.rels": '<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.'
                                      'openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" '
                                      f'Type="{relations}/worksheet" Target="worksheets/sheet1.xml"/></Relationships>',
        "xl/worksheets/sheet1.xml": f'<?xml version="1.0" encoding="UTF-8"?><worksheet xmlns="{main}"><sheetData>'
                                    f'{data}</sheetData></worksheet>',
    })


def archive(name, files):
    with zipfile.ZipFile(OUT / name, "w", zipfile.ZIP_DEFLATED) as package:
        for path, content in files.items():
            package.writestr(path, content)


def copy(source, name=None):
    shutil.copyfile(source, OUT / (name or source.name))


def old_word(name, html):
    """An old binary Word file (.doc) - written by macOS's textutil from HTML; nothing else here writes one."""
    if not shutil.which("textutil"):
        print(f"textutil missing - {name} left as it is")
        return
    source = OUT / (name + ".html")
    source.write_text(html, encoding="utf-8")
    subprocess.run(["textutil", "-convert", "doc", str(source), "-output", str(OUT / name)], check=True)
    source.unlink()


def simple_pdf(lines):
    """A PDF of one A4 page with these lines in Helvetica - only for the TIFF scan below, made from it."""
    content = "BT /F1 18 Tf 50 760 Td 24 TL " + " ".join(f"({line}) '" for line in lines) + " ET"
    objects = ["<< /Type /Catalog /Pages 2 0 R >>", "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
               "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Resources << /Font << /F1 5 0 R >> >> "
               "/Contents 4 0 R >>",
               f"<< /Length {len(content)} >>\nstream\n{content}\nendstream",
               "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>"]
    out = b"%PDF-1.4\n"
    offsets = []
    for number, body in enumerate(objects, 1):
        offsets.append(len(out))
        out += f"{number} 0 obj\n{body}\nendobj\n".encode("latin-1")
    xref = len(out)
    out += f"xref\n0 {len(objects) + 1}\n0000000000 65535 f \n".encode()
    out += b"".join(f"{offset:010d} 00000 n \n".encode() for offset in offsets)
    out += f"trailer\n<< /Size {len(objects) + 1} /Root 1 0 R >>\nstartxref\n{xref}\n%%EOF\n".encode()
    return out


def tiff_scan(name, pages):
    """A TIFF of several pages, as a scanner or fax files them - each page drawn by macOS's sips (LZW) from a PDF of
    its lines, joined by tiffutil; nothing else here writes one."""
    if not shutil.which("sips") or not shutil.which("tiffutil"):
        print(f"sips or tiffutil missing - {name} left as it is")
        return
    parts = []
    for number, lines in enumerate(pages, 1):
        source = OUT / f"{name}-{number}.pdf"
        source.write_bytes(simple_pdf(lines))
        part = OUT / f"{name}-{number}.tif"
        subprocess.run(["sips", "-s", "format", "tiff", "-s", "formatOptions", "lzw", str(source), "--out", str(part)],
                       check=True, stdout=subprocess.DEVNULL)
        source.unlink()
        parts.append(part)
    subprocess.run(["tiffutil", "-cat", *map(str, parts), "-out", str(OUT / name)], check=True,
                   stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    for part in parts:
        part.unlink()


# What OldFiles.java needs on its class path: POI and what POI loads - from Gradle's cache, where a build of the
# backend put them.
POI_LIBRARIES = ["poi", "poi-scratchpad", "commons-io", "commons-codec", "commons-collections4", "commons-math3",
                 "log4j-api"]


def newest_jar(artifact):
    def version(jar):
        return [int(part) if part.isdigit() else 0 for part in jar.parent.parent.name.replace("-", ".").split(".")]

    cache = pathlib.Path.home() / ".gradle" / "caches" / "modules-2" / "files-2.1"
    jars = [jar for jar in cache.glob(f"*/{artifact}/*/*/{artifact}-*.jar") if "sources" not in jar.name]
    return max(jars, key=version, default=None)


def old_files():
    """The old Excel and PowerPoint files and the Outlook message - written by OldFiles.java with POI."""
    jars = [newest_jar(artifact) for artifact in POI_LIBRARIES]
    if not shutil.which("java") or None in jars:
        print("java or the backend's POI missing - the .xls, .ppt and .msg left as they are")
        return
    # POI writes the account's name into an Excel file: an invented one, nothing of this machine.
    subprocess.run(["java", "-Duser.name=Musterfirma", "-Djava.awt.headless=true", "-cp", ":".join(map(str, jars)),
                    str(HERE / "OldFiles.java"), str(OUT)], check=True)


def mail(name, subject, text, attachments):
    """A mail as an .eml (standard library) - its attachments named in the document, not read."""
    message = email.message.EmailMessage(policy=email.policy.SMTP)
    message["From"] = "Anna Beispiel <anna@lieferant.example.com>"
    message["To"] = "instandhaltung@musterfirma.example.com"
    message["Cc"] = "Büro Musterfirma <buero@musterfirma.example.com>"
    message["Date"] = "Sat, 14 Mar 2026 10:30:00 +0100"
    message["Subject"] = subject
    message.set_content(text)
    for file_name, content in attachments.items():
        message.add_attachment(content, maintype="application", subtype="octet-stream", filename=file_name)
    message.set_boundary("grenze-rundgang")  # the same file on every run
    (OUT / name).write_bytes(message.as_bytes())


def media():
    """The spoken note and the clip - only where `say` and `ffmpeg` are (macOS with ffmpeg installed)."""
    if not shutil.which("say") or not shutil.which("ffmpeg"):
        print("say or ffmpeg missing - sprachnotiz.m4a and clip.mp4 left as they are")
        return
    spoken = OUT / "sprachnotiz.aiff"
    subprocess.run(["say", "-v", "Anna", "-o", str(spoken),
                    "Notiz der Instandhaltung. Die Hebebühne Nummer sieben wird am zwölften März geprüft."], check=True)
    quiet = ["ffmpeg", "-y", "-loglevel", "error"]
    subprocess.run(quiet + ["-i", str(spoken), "-c:a", "aac", "-b:a", "48k", str(OUT / "sprachnotiz.m4a")], check=True)
    # Three seconds of moving test picture with a tone: enough for the upload, the stills and the player.
    subprocess.run(quiet + ["-f", "lavfi", "-i", "testsrc=duration=3:size=320x240:rate=10", "-f", "lavfi", "-i",
                            "sine=frequency=440:duration=3", "-c:v", "libx264", "-pix_fmt", "yuv420p", "-c:a", "aac",
                            "-shortest", str(OUT / "clip.mp4")], check=True)
    spoken.unlink()


def main():
    OUT.mkdir(exist_ok=True)

    # The company knowledge, one file per type the walk uploads.
    text("betriebsanweisung-hebebuehne.md",
         "# Betriebsanweisung Hebebühne H7\n\nDie Hebebühne H7 der Musterfirma trägt höchstens 3200 kg. Vor jedem "
         "Einsatz wird die Verriegelung geprüft. Prüfmarke RUNDGANG-4711.\n")
    text("betriebsanweisung-hebebuehne-v2.md",
         "# Betriebsanweisung Hebebühne H7\n\nDie Hebebühne H7 der Musterfirma trägt höchstens 3500 kg (seit dem Umbau "
         "2026). Vor jedem Einsatz wird die Verriegelung geprüft. Prüfmarke RUNDGANG-4712.\n")
    (OUT / "urlaubsregelung.docx").write_bytes(docx([
        "Urlaubsregelung der Musterfirma",
        "Jede Vollzeitkraft hat 31 Urlaubstage im Jahr. Anträge gehen bis zum 15. des Vormonats an die Teamleitung.",
        "Prüfmarke RUNDGANG-DOCX-31."]))
    (OUT / "ersatzteile.xlsx").write_bytes(xlsx([
        ["Teilenummer", "Bezeichnung", "Bestand", "Lagerplatz"],
        ["ET-1001", "Dichtung H7", 14, "R3-07"],
        ["ET-1002", "Hydraulikschlauch H7", 3, "R3-09"],
        ["ET-1003", "Sicherungsbolzen RUNDGANG-XLSX", 52, "R1-02"]]))
    old_word("wartungsintervalle.doc",
             "<html><head><meta charset=\"utf-8\"></head><body><h1>Wartungsintervalle der Musterfirma</h1>"
             "<table border=\"1\"><tr><th>Bauteil</th><th>Intervall</th></tr><tr><td>Hydraulikpumpe H7</td>"
             "<td>alle 18 Monate</td></tr><tr><td>Tragseile Kran 2</td><td>alle 6 Monate</td></tr></table>"
             "<p>Prüfmarke RUNDGANG-DOC-18.</p></body></html>")
    mail("wartungsanfrage.eml", "Tausch der Hydraulikpumpe H7",
         "Guten Tag,\n\ndie Hydraulikpumpe H7 wird am 14. April getauscht. Prüfmarke RUNDGANG-EML-14.\n\nGrüße\nAnna Beispiel\n",
         {"angebot-pumpe.pdf": b"%PDF-1.4 RUNDGANG-NICHT-GELESEN"})
    tiff_scan("lieferschein-scan.tif", [
        ["Lieferschein 2026-118 der Musterfirma", "Seite 1 von 2", "Hydraulikoel HLP 46: 4 Kanister zu 20 Liter"],
        ["Lieferschein 2026-118 - Seite 2 von 2", "Empfang bestaetigt: Lager Halle 1", "Pruefmarke RUNDGANG-TIF-46"]])
    old_files()
    text("lieferzeiten.csv", "Lieferant;Artikel;Tage\nMuster Stahl GmbH;Blech 2 mm;9\nBeispiel Hydraulik AG;"
                             "Schlauch H7;21\nProbe Normteile KG;Bolzen;4\n")
    text("geheim-gehaltsband.md",
         "# Gehaltsbänder (nur Leitung)\n\nDas Gehaltsband der Schichtleitung liegt in Stufe L4. Kennwort "
         "GEHEIM-9090.\n")
    copy(SAMPLES / "eingang" / "2026" / "scan-quittung.png")
    copy(UPLOADS / "pruefprotokoll-bt220.pdf")

    # A ZIP with folders for the company knowledge.
    archive("wissen-archiv.zip", {
        "halle-1/brandschutz.md": "# Brandschutz Halle 1\n\nDer Sammelplatz der Halle 1 ist Tor C. Prüfmarke ZIP-HALLE1.\n",
        "halle-2/laerm.md": "# Lärmschutz Halle 2\n\nIn Halle 2 gilt ab 85 dB Gehörschutzpflicht. Prüfmarke ZIP-HALLE2.\n",
        "halle-2/pruefung/uvv.txt": "Die UVV-Prüfung der Krane in Halle 2 ist jedes Jahr im November. Prüfmarke ZIP-UVV.\n",
        # The app recognises a type by its content: a program's header, not just its name, makes it refused.
        "nicht-lesbar.exe": b"MZ\x90\x00\x03\x00\x00\x00\x04\x00\x00\x00\xff\xff" + bytes(50) + b"PE\x00\x00" + bytes(64),
    })

    # Files sent with a question in the chat.
    text("stoermeldung.txt",
         "Störmeldung vom 3. November 2026\nMaschine: Hebebühne H7\nLast beim Ausfall: 3400 kg\nMelder: Schicht B\n")
    text("messwerte.csv", "Tag;Temperatur\nMo;21.5\nDi;22.0\nMi;23.5\nDo;19.0\nFr;24.0\n")

    # The handbook: a small static website - and its next version.
    page = ("<!doctype html><html lang=\"de\"><head><meta charset=\"utf-8\"><title>{title}</title>"
            "<link rel=\"stylesheet\" href=\"style.css\"></head><body><h1>{title}</h1><p>{body}</p>{link}</body></html>")
    archive("handbuch.zip", {
        "index.html": page.format(title="Handbuch Musterfirma", body="Willkommen im Handbuch. Marke HANDBUCH-EINS.",
                                  link='<a href="kapitel/sicherheit.html">Sicherheit</a>'),
        "kapitel/sicherheit.html": page.format(title="Sicherheit", body="Helm und Schuhe in jeder Halle. Marke "
                                               "HANDBUCH-KAPITEL.", link='<a href="../index.html">Start</a>'),
        "style.css": "body { font-family: sans-serif; margin: 2rem; } h1 { color: #1f6f43; }",
    })
    archive("handbuch-v2.zip", {
        "index.html": page.format(title="Handbuch Musterfirma", body="Willkommen im neuen Handbuch. Marke "
                                  "HANDBUCH-ZWEI.", link=""),
        "style.css": "body { font-family: sans-serif; margin: 2rem; }",
    })

    # Branding.
    (OUT / "logo.png").write_bytes(png(96, 96, (31, 111, 67)))

    media()
    for path in sorted(OUT.iterdir()):
        print(f"{path.stat().st_size:>8}  {path.name}")


if __name__ == "__main__":
    main()
