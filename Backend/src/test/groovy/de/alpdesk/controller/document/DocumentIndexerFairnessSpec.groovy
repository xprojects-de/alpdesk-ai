package de.alpdesk.controller.document

import de.alpdesk.services.ai.AiApi
import de.alpdesk.services.ai.FakeAiModels
import de.alpdesk.services.document.DocumentIndexer
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import spock.lang.Shared
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

/**
 * The indexer takes the tenants in turn (docs/architecture/knowledge-sources.md "The indexer, fair between tenants"):
 * one tenant's import of many documents holds up another tenant's single upload by a document, not by all of them;
 * within a tenant the order stays as queued.
 */
@MicronautTest(transactional = false)
class DocumentIndexerFairnessSpec extends Specification {

    @Inject
    @Client("/")
    HttpClient client

    @Inject
    FakeAiModels models

    @Inject
    DocumentIndexer indexer

    @Shared
    AiApi api

    def conditions = new PollingConditions(timeout: 10)

    def setup() {
        api = api ?: new AiApi(client)
        models.reset()
    }

    def "another tenant's upload is embedded while a large import still waits"() {
        given: "every embedding takes a while"
        def large = adminWithModels(api.tenant())
        def small = adminWithModels(api.tenant())
        models.embeddingDelay = 150

        when: "one tenant imports 30 documents, then another uploads one"
        def files = api.importArchive(large, (1..30).collectEntries {
            ["dokument-${String.format('%02d', it)}.txt".toString(), "Dokument ${it} über die Werkstatt.".getBytes("UTF-8")]
        }) as List<Map>
        def single = api.upload(small, "einzeln.txt", "Ein einzelnes Dokument über das Lager.")
        def ready = api.awaitDocument(small, single.id)
        def largeNow = api.call(large, "GET", "/tenant/admin/documents") as List<Map>

        then: "the single one is ready while most of the import still waits"
        ready.status == "READY"
        largeNow.count { it.status == "READY" } < 15

        when: "the import ends"
        files.each { api.awaitDocument(large, it.documentId) }
        def order = models.embeddings.findAll { it.texts.any { text -> text =~ /Dokument \d+/ } }
                .collect { (it.texts.find { text -> text =~ /Dokument \d+/ } =~ /Dokument (\d+)/)[0][1] as int }

        then: "within the tenant in the order queued"
        order == (1..30).toList()
    }

    def "a tenant's full-text index waits behind its document without holding up another tenant"() {
        given: "a tenant whose document takes long to embed"
        def busyTenant = api.tenant()
        def busy = adminWithModels(busyTenant)
        def other = adminWithModels(api.tenant())
        models.embeddingDelay = 3000
        def slow = api.upload(busy, "lang.txt", "Ein langes Dokument über die Werkstatt.")
        conditions.eventually {
            assert models.embeddingsBegun.get() == 1
        }
        models.embeddingDelay = 0

        when: "its full-text index is to be built meanwhile, and another tenant uploads a document"
        indexer.ensureTextIndex(busyTenant.id as Long)
        def single = api.upload(other, "einzeln.txt", "Ein einzelnes Dokument über das Lager.")
        def ready = api.awaitDocument(other, single.id)
        def slowNow = (api.call(busy, "GET", "/tenant/admin/documents") as List<Map>).find { it.id == slow.id }

        then: "the other tenant's document is ready while the long one is still embedded"
        ready.status == "READY"
        slowNow.status == "PROCESSING"

        and: "the long one ends too"
        api.awaitDocument(busy, slow.id).status == "READY"
    }

    /** A tenant admin with an embedding model and the tenant's own OpenAI key: its token. */
    private String adminWithModels(Map tenant) {
        def token = api.tenantAdminToken(tenant.id)
        api.call(token, "PUT", "/tenant/admin/provider-keys/OPENAI", [apiKey: "sk-own-openai-key-1"])
        def embedding = api.embeddingModel()
        api.allow(tenant.id, embedding)
        api.call(token, "PUT", "/tenant/admin/embedding-model", [modelId: embedding.id])
        token
    }
}
