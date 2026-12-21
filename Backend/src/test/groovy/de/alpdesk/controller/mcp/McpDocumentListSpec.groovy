package de.alpdesk.controller.mcp

import de.alpdesk.entities.document.DocumentOrigin
import de.alpdesk.entities.document.DocumentStatus
import de.alpdesk.repositories.document.DocumentRepository
import de.alpdesk.repositories.document.DocumentRepository.ListedDocument
import de.alpdesk.repositories.tenant.TenantRepository
import de.alpdesk.services.ai.AiApi
import de.alpdesk.services.ai.FakeAiModels
import de.alpdesk.services.mcp.DocumentList
import de.alpdesk.services.tenant.TenantDatabases
import io.micronaut.http.HttpRequest
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import spock.lang.Shared
import spock.lang.Specification

import javax.sql.DataSource
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * The MCP server's list of the documents a key finds (list_documents): the company knowledge and each of the key's
 * areas as a group of its own, one line per READY document with path, title, id, length and last change - nothing of
 * another area or tenant, a large group by folder, a long list in pages. No model is called.
 * <p>
 * Most documents are stored through the repository and marked READY: the list reads the table, not the embeddings.
 */
@MicronautTest(transactional = false)
class McpDocumentListSpec extends Specification {

    @Inject
    @Client("/")
    HttpClient client

    @Inject
    FakeAiModels fake

    @Inject
    DocumentRepository documents

    @Inject
    TenantRepository tenants

    @Inject
    TenantDatabases databases

    @Shared
    AiApi api

    def setup() {
        api = api ?: new AiApi(client)
        fake.reset()
    }

    def "a small knowledge: every document by path, with title, id, characters and date - one being embedded or failed is not listed"() {
        given:
        def setup = knowledgeTenant()
        def uploaded = api.awaitDocument(setup.admin, api.upload(setup.admin, "wartung.txt",
                "Wartungsplan der Anlage\nDie Wartung ist jeden Montag.").id)
        def heading = "# Regelung für Überstunden und Freizeitausgleich\n"
        def rule = stored(setup, "Arbeitszeit", "Überstunden.md", heading + "a" * (3_400 - heading.length()))
        def untitled = stored(setup, "", "notiz.txt", "---\n|---|")
        stored(setup, "", "wartet.txt", "Wartet noch auf das Embedding", null, DocumentStatus.PENDING)
        stored(setup, "", "kaputt.txt", "Ist fehlgeschlagen", null, DocumentStatus.FAILED)
        def today = LocalDate.now(ZoneId.of("Europe/Berlin"))
        def chatsBefore = fake.chats.size()

        when:
        def result = tool(setup.key, "list_documents", [:])

        then:
        !result.isError
        result.content[0].text == """Company knowledge (3 documents):
- "Arbeitszeit/Überstunden.md" – Regelung für Überstunden und Freizeitausgleich (document $rule, 3,400 characters, updated $today)
- "notiz.txt" (document $untitled, 9 characters, updated $today)
- "wartung.txt" – Wartungsplan der Anlage (document ${uploaded.id}, 53 characters, updated $today)

Read a document by its id with read_document - whole up to 12,000 characters, a longer one in parts; search_knowledge finds the passages that answer a question."""
        fake.chats.size() == chatsBefore
    }

    def "every document listed can be read with read_document by its id"() {
        given:
        def setup = knowledgeTenant()
        stored(setup, "Handbuch", "a.md", "# A\nText A")
        stored(setup, "Handbuch/Teil 2", "b.md", "# B\nText B")
        stored(setup, "", "c.txt", "C")

        when:
        def ids = ids(text(setup.key, [:]))

        then:
        ids.size() == 3
        ids.every { !tool(setup.key, "read_document", [document: it]).isError }
    }

    def "the company knowledge and the key's areas, each a group of its own - never another area's documents"() {
        given:
        def setup = knowledgeTenant()
        def workshop = area(setup, "Werkstatt")
        def office = area(setup, "Büro")
        stored(setup, "", "firma.txt", "Firmenregel")
        stored(setup, "", "werkstatt.txt", "Drehbank", workshop)
        stored(setup, "", "buero.txt", "Druckerpapier", office)
        def workshopKey = mcpKey(setup, [workshop])

        when:
        def withArea = text(workshopKey, [:])
        def withoutArea = text(setup.key, [:])

        then:
        withArea.startsWith('Company knowledge (1 document):\n- "firma.txt" – Firmenregel')
        withArea.contains('\n\nArea "Werkstatt" (1 document):\n- "werkstatt.txt" – Drehbank')
        !withArea.contains("buero.txt")
        withoutArea.startsWith('Company knowledge (1 document):\n- "firma.txt"')
        !withoutArea.contains("Area ")
        !withoutArea.contains("werkstatt.txt")
    }

    def "area narrows the list to one group - an unknown area and one the key is not assigned to answer the same"() {
        given:
        def setup = knowledgeTenant()
        def workshop = area(setup, "Werkstatt")
        area(setup, "Büro")
        stored(setup, "", "firma.txt", "Firmenregel")
        stored(setup, "", "werkstatt.txt", "Drehbank", workshop)
        def key = mcpKey(setup, [workshop])

        when:
        def onlyArea = text(key, [area: "werkstatt"])
        def onlyCompany = text(key, [area: "Company knowledge"])
        def unknown = tool(key, "list_documents", [area: "Nirgends"])
        def notAssigned = tool(key, "list_documents", [area: "Büro"])

        then:
        onlyArea.startsWith('Area "Werkstatt" (1 document):\n- "werkstatt.txt"')
        !onlyArea.contains("firma.txt")
        onlyCompany.startsWith('Company knowledge (1 document):\n- "firma.txt"')
        !onlyCompany.contains("werkstatt.txt")
        unknown.isError
        unknown.content[0].text == 'There is no area "Nirgends" to list. The area can be: "Company knowledge", "Werkstatt".'
        notAssigned.isError
        notAssigned.content[0].text == unknown.content[0].text.replace("Nirgends", "Büro")
    }

    def "another tenant's documents never appear"() {
        given:
        def setup = knowledgeTenant()
        def other = knowledgeTenant()
        stored(other, "", "fremd.txt", "Die Preise der anderen Firma")
        stored(setup, "", "eigen.txt", "Eigene Preise")

        when:
        def listed = text(setup.key, [:])

        then:
        listed.contains("eigen.txt")
        !listed.contains("fremd.txt")
    }

    def "filter: every word in the path or the title, ignoring case - words further down the text do not count"() {
        given:
        def setup = knowledgeTenant()
        stored(setup, "Arbeitszeit", "Überstunden.md", "# Regelung für Freizeitausgleich\nDie Wartung ruht.")
        stored(setup, "Technik", "anlage.md", "# Wartungsplan der Anlage\nMontags")
        stored(setup, "", "liste.txt", "Preisliste\nÜberstunden werden hier nicht geregelt.")

        expect:
        paths(text(setup.key, [filter: filter])) == listed

        where:
        filter                        || listed
        "überstunden"                 || ["Arbeitszeit/Überstunden.md"]
        "WARTUNGSPLAN"                || ["Technik/anlage.md"]
        "arbeitszeit freizeitausgleich" || ["Arbeitszeit/Überstunden.md"]
        "anlage montags"              || []
        "md"                          || ["Arbeitszeit/Überstunden.md", "Technik/anlage.md"]
    }

    def "a filter and a folder only narrow what the key finds - never another area's documents"() {
        given: "the same word and the same folder in the company knowledge, the key's area and another area"
        def setup = knowledgeTenant()
        def workshop = area(setup, "Werkstatt")
        def office = area(setup, "Büro")
        stored(setup, "Regeln", "firma.txt", "Wartung der Firma")
        stored(setup, "Regeln", "werkstatt.txt", "Wartung der Drehbank", workshop)
        stored(setup, "Regeln", "buero.txt", "Wartung des Druckers", office)
        def workshopKey = mcpKey(setup, [workshop])

        expect:
        paths(text(workshopKey, arguments)) == ["Regeln/firma.txt", "Regeln/werkstatt.txt"]
        paths(text(setup.key, arguments)) == ["Regeln/firma.txt"]

        where:
        arguments << [[filter: "wartung"], [folder: "Regeln"], [filter: "wartung regeln", folder: "regeln"]]
    }

    def "a filter is a few words - a longer one is refused, a word given twice counts once"() {
        given:
        def setup = knowledgeTenant()
        stored(setup, "", "a.txt", "Wartung")

        when:
        def tooLong = tool(setup.key, "list_documents", [filter: "wartung " * 30])

        then:
        tooLong.isError
        tooLong.content[0].text == "The filter is too long - a few words of at most 200 characters together."
        paths(text(setup.key, [filter: "wartung Wartung wartung"])) == ["a.txt"]
    }

    def "a folder of more documents than a filter may load is listed in pages - the limit is the filter's alone"() {
        given:
        def setup = knowledgeTenant()
        dataSource(setup).connection.withCloseable { connection ->
            connection.createStatement().withCloseable { statement ->
                statement.execute("""INSERT INTO document (file_name, folder, content_type, size_bytes, text,
                        reads_images, status, origin, content_hash, chunk_count, created_at, updated_at)
                        SELECT 'p-' || n || '.txt', 'Archiv', 'text/plain', 9, 'Protokoll', FALSE, 'READY', 'UPLOAD',
                        'hash-' || n, 1, now(), now()
                        FROM generate_series(1, ${DocumentList.MAX_FILTERED + 1}) AS n""".toString())
            }
        }

        when:
        def first = text(setup.key, [folder: "Archiv"])

        then:
        paths(first).size() == 200
        first.contains("Page 1 of 26 - call again with page 2.")
    }

    def "nothing matches: the group says so"() {
        given:
        def setup = knowledgeTenant()
        stored(setup, "", "a.txt", "Text")

        expect:
        text(setup.key, [filter: "Kantine"]).startsWith("Company knowledge: no document matches.\n\n")
    }

    def "folder: the folder with its sub-folders; (no folder) for the documents without one"() {
        given:
        def setup = knowledgeTenant()
        stored(setup, "Handbuch", "a.md", "A")
        stored(setup, "Handbuch/Wartung", "b.md", "B")
        stored(setup, "Handbuchalt", "c.md", "C")
        stored(setup, "", "d.txt", "D")

        expect:
        paths(text(setup.key, [folder: "Handbuch"])) == ["Handbuch/a.md", "Handbuch/Wartung/b.md"]
        paths(text(setup.key, [folder: "/handbuch/wartung/"])) == ["Handbuch/Wartung/b.md"]
        paths(text(setup.key, [folder: "(no folder)"])) == ["d.txt"]
    }

    def "a long list with a folder or a filter comes in pages of 200 - a page beyond the end is said, an invalid one is an error"() {
        given:
        def setup = knowledgeTenant()
        def dataSource = dataSource(setup)
        (1..205).each { storedIn(dataSource, "Archiv", String.format("protokoll-%03d.txt", it), "Protokoll $it") }
        stored(setup, "", "anderes.txt", "Anderes")

        when:
        def first = text(setup.key, [folder: "Archiv"])
        def second = text(setup.key, [folder: "Archiv", page: 2])
        def filtered = text(setup.key, [filter: "protokoll", page: 2])
        def beyond = tool(setup.key, "list_documents", [folder: "Archiv", page: 3])

        then:
        first.startsWith("Company knowledge (205 documents):\n")
        paths(first).size() == 200
        paths(first).first() == "Archiv/protokoll-001.txt"
        first.contains('- "Archiv/protokoll-001.txt" – Protokoll 1 (document ')
        second.contains('- "Archiv/protokoll-205.txt" – Protokoll 205 (document ')
        first.contains("\n\nPage 1 of 2 - call again with page 2.\n\n")
        paths(second) == (201..205).collect { "Archiv/protokoll-${it}.txt" }
        second.contains("\n\nPage 2 of 2.\n\n")
        paths(filtered) == paths(second)
        !beyond.isError
        beyond.content[0].text == "There are only 2 pages - call again with page 1 to 2."

        and:
        [0, -1].collect { tool(setup.key, "list_documents", [page: it]) }.every { invalid ->
            invalid.isError && invalid.content[0].text == "The page must be a whole number from 1."
        }
        tool(setup.key, "list_documents", [page: 1.5]).isError
    }

    def "a filter whose words stand in more documents than it may load asks to narrow it - one more word lists"() {
        given: "one document more than the limit with the word in its text's beginning, three of them named apart"
        def setup = knowledgeTenant()
        def dataSource = dataSource(setup)
        dataSource.connection.withCloseable { connection ->
            connection.createStatement().withCloseable { statement ->
                statement.execute("""INSERT INTO document (file_name, folder, content_type, size_bytes, text,
                        reads_images, status, origin, content_hash, chunk_count, created_at, updated_at)
                        SELECT CASE WHEN n <= 3 THEN 'wartung-' ELSE 'p-' END || n || '.txt', 'Archiv', 'text/plain',
                        9, 'Protokoll', FALSE, 'READY', 'UPLOAD', 'hash-' || n, 1, now(), now()
                        FROM generate_series(1, ${DocumentList.MAX_FILTERED + 1}) AS n""".toString())
            }
        }

        when:
        def tooMany = tool(setup.key, "list_documents", [filter: "protokoll"])
        def narrowed = text(setup.key, [filter: "protokoll wartung"])

        then:
        !tooMany.isError
        tooMany.content[0].text == 'More than 5,000 documents have "protokoll" in their path or at the start of ' +
                "their text - too many to list. Narrow the filter: add a word, or name a folder or an area."
        paths(narrowed) == (1..3).collect { "Archiv/wartung-${it}.txt" }
    }

    def "more than 200 documents in a group and no folder or filter: the group shows its folders with their counts"() {
        given:
        def setup = knowledgeTenant()
        def workshop = area(setup, "Werkstatt")
        def dataSource = dataSource(setup)
        (1..205).each { storedIn(dataSource, "Archiv/${it % 3}", "p-${it}.txt", "Protokoll $it") }
        (1..2).each { storedIn(dataSource, "Handbuch", "h-${it}.txt", "Handbuch $it") }
        (1..3).each { storedIn(dataSource, "", "lose-${it}.txt", "Lose $it") }
        stored(setup, "", "werkstatt.txt", "Drehbank", workshop)

        when:
        def listed = text(mcpKey(setup, [workshop]), [:])

        then:
        listed.startsWith("""Company knowledge (210 documents - too many to list, by folder):
- (no folder): 3 documents
- "Archiv": 205 documents
- "Handbuch": 2 documents
List them with folder (e.g. "Archiv") or narrow down with filter.

Area "Werkstatt" (1 document):
- "werkstatt.txt" – Drehbank""")
        !listed.contains("Page ")
    }

    def "a group of more folders than an overview names shows the largest ones - the others as a sum, found with filter"() {
        given: "a folder per message, as a knowledge source on a mailbox files them - two of them hold more"
        def setup = knowledgeTenant()
        def dataSource = dataSource(setup)
        (1..205).each { storedIn(dataSource, String.format("mail-%03d", it), "mail.txt", "Mail $it") }
        (1..2).each { storedIn(dataSource, "mail-204", "anhang-${it}.txt", "Anhang $it") }
        storedIn(dataSource, "mail-205", "anhang.txt", "Anhang")

        when:
        def listed = text(setup.key, [:])
        def folders = listed.readLines().findAll { it.startsWith('- "') }

        then: "200 folders by name, the two large ones among them; the five left out are of the smallest"
        listed.startsWith("Company knowledge (208 documents - too many to list, by folder):\n")
        folders.size() == 200
        folders.contains('- "mail-204": 3 documents')
        folders.contains('- "mail-205": 2 documents')
        folders == folders.sort(false)
        listed.contains("\n- 5 more folders: 5 documents - find them with filter\nList them with folder (e.g. \"")

        and: "a folder the overview left out is still listed by its name"
        (1..205).count { paths(text(setup.key, [folder: String.format("mail-%03d", it)])).size() >= 1 } == 205
    }

    def "the title comes from the text's beginning - a line cut off at its end never becomes the title"() {
        expect:
        DocumentList.title(listed(beginning, length)) == title

        where:
        beginning                                | length || title
        "# Handbuch\nText"                        | 16     || "Handbuch"
        "---\n" * 499 + "Abge"                    | 5_000  || ""
        "---\n" * 499 + "Abge"                    | 2_000  || "Abge"
        "Eine einzige lange Zeile " + "x" * 1_975 | 9_000  || "Eine einzige lange Zeile " + "x" * 95 + "…"
    }

    def "tools/list offers list_documents read-only, named by the tenant's brand"() {
        given:
        def tenant = api.tenant()
        api.admin("PUT", "/admin/tenants/${tenant.id}/branding", [name: "Musterfirma Wissen"])
        def key = (api.call(api.tenantAdminToken(tenant.id), "POST", "/tenant/admin/mcp-keys", [name: "Claude"]) as Map).plainKey as String

        when:
        def tools = rpc(key, "tools/list").result.tools as List<Map>
        def list = tools.find { it.name == "list_documents" }

        then:
        (list.description as String).startsWith("Lists the documents of Musterfirma Wissen - the company knowledge and each knowledge area")
        list.annotations.readOnlyHint == true
        list.annotations.destructiveHint == false
        (list.inputSchema.get("properties") as Map).keySet() == ["filter", "area", "folder", "page"] as Set
        !list.inputSchema.required
    }

    /** A tenant with a chat and an embedding model, its tenant admin and an MCP key without areas. */
    private Map knowledgeTenant() {
        def tenant = api.tenant()
        def admin = api.tenantAdminToken(tenant.id)
        def chat = api.chatModel()
        def embedding = api.embeddingModel()
        api.allow(tenant.id, chat, embedding)
        api.call(admin, "PUT", "/tenant/admin/provider-keys/ANTHROPIC", [apiKey: "sk-ant-own-key-1"])
        api.call(admin, "PUT", "/tenant/admin/provider-keys/OPENAI", [apiKey: "sk-own-openai-key-1"])
        api.call(admin, "PUT", "/tenant/admin/embedding-model", [modelId: embedding.id])
        def setup = [tenant: tenant, admin: admin]
        setup.key = mcpKey(setup, [])
        setup
    }

    private Long area(Map setup, String name) {
        (api.call(setup.admin, "POST", "/tenant/admin/knowledge-areas", [name: name]) as Map).id as Long
    }

    private String mcpKey(Map setup, List<Long> areaIds) {
        (api.call(setup.admin, "POST", "/tenant/admin/mcp-keys", [name: "Claude " + UUID.randomUUID(), areaIds: areaIds]) as Map).plainKey
    }

    private DataSource dataSource(Map setup) {
        databases.dataSource(tenants.findById(setup.tenant.id as Long).get().databaseName())
    }

    /** A document stored in the table as an upload would be, READY unless told otherwise - no embedding. */
    private Long stored(Map setup, String folder, String name, String text, Long areaId = null,
                        DocumentStatus status = DocumentStatus.READY) {
        storedIn(dataSource(setup), folder, name, text, areaId, status)
    }

    private Long storedIn(DataSource dataSource, String folder, String name, String text, Long areaId = null,
                          DocumentStatus status = DocumentStatus.READY) {
        def hash = UUID.randomUUID().toString()
        def document = documents.insert(dataSource, new DocumentRepository.NewDocument(name, folder, "text/plain",
                text.length(), text, false, null, DocumentOrigin.UPLOAD, null, hash, areaId, null))
        if (status == DocumentStatus.READY) {
            documents.markReady(dataSource, document.id(), hash, 1)
        } else if (status == DocumentStatus.FAILED) {
            documents.updateStatus(dataSource, document.id(), status, "kaputt", 0)
        }
        document.id()
    }

    private static ListedDocument listed(String beginning, int length) {
        new ListedDocument(1L, "", "a.md", null, length, Instant.now(), beginning)
    }

    private static List<Long> ids(String listed) {
        (listed =~ /\(document (\d+),/).collect { (it as List)[1] as Long }
    }

    private static List<String> paths(String listed) {
        (listed =~ /(?m)^- "([^"]+)" /).collect { (it as List)[1] as String }
    }

    private String text(String key, Map arguments) {
        def result = tool(key, "list_documents", arguments)
        assert !result.isError: result.content[0].text
        result.content[0].text as String
    }

    private Map rpc(String key, String method) {
        client.toBlocking().retrieve(HttpRequest.POST("/mcp", [jsonrpc: "2.0", id: UUID.randomUUID().toString(),
                                                              method : method, params: [:]]).bearerAuth(key), Map) as Map
    }

    /** A tool's result. */
    private Map tool(String key, String name, Map arguments) {
        Map message = [jsonrpc: "2.0", id: UUID.randomUUID().toString(), method: "tools/call",
                       params : [name: name, arguments: arguments]]
        try {
            Map body = client.toBlocking().retrieve(HttpRequest.POST("/mcp", message).bearerAuth(key), Map) as Map
            body.result as Map ?: [isError: true, content: [[text: body.error?.message]]]
        } catch (HttpClientResponseException e) {
            [isError: true, content: [[text: e.response.getBody(Map).orElse([:]).toString()]]]
        }
    }
}
