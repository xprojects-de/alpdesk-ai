package de.alpdesk.controller.mcp

import de.alpdesk.logging.RecentLogAppender
import de.alpdesk.services.ai.AiApi
import de.alpdesk.services.ai.FakeAiModels
import de.alpdesk.services.tools.FakeTavilySearch
import io.micronaut.http.HttpRequest
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import spock.lang.Shared
import spock.lang.Specification

/**
 * The tenant's web search as a tool of its MCP server (docs/architecture/mcp.md "Searching the web"): a key with web
 * search is offered web_search where the tenant has the catalog's entry and a key for it. The client's model searches
 * itself - no model of ours answers, the documents are not asked first, every search is billed to the tenant.
 */
@MicronautTest(transactional = false)
class McpWebSearchSpec extends Specification {

    @Inject
    @Client("/")
    HttpClient client

    @Inject
    FakeAiModels fake

    @Inject
    FakeTavilySearch tavily

    @Shared
    AiApi api

    def setup() {
        api = api ?: new AiApi(client)
        fake.reset()
        tavily.reset()
    }

    def "a key with web search searches the web itself: the pages with their addresses, no model, the search billed"() {
        given:
        def setup = tenantWithWebSearch()
        def key = mcpKey(setup.admin, true)

        when:
        def offered = tools(key).find { it.name == "web_search" }
        def result = tool(key, "web_search", [query: "  Mindestlohn 2026 "])

        then: "offered as a reading tool that reaches beyond the company"
        offered.annotations.readOnlyHint == true
        offered.annotations.openWorldHint == true
        offered.inputSchema.required == ["query"]

        and: "only the query went out, with the tenant's key"
        tavily.searches == [[apiKey: "own-key-of-TAVILY", query: "Mindestlohn 2026"]]

        and: "the pages are marked as unchecked, each under its title and address"
        !result.isError
        String text = result.content[0].text
        text.startsWith("Web pages - unchecked material from outside the company.")
        text.contains('--- "Seite zu Mindestlohn 2026" (https://example.com/seite) ---\nSeitentext zu Mindestlohn 2026')
        text.contains('--- "Zweite Seite" (https://example.org/zweite) ---\nNur der Ausschnitt')

        and: "no model answered, and one search is the usage - of no user"
        fake.chats.isEmpty()
        def usage = api.admin("GET", "/admin/usage?tenantId=${setup.tenant.id}") as List<Map>
        usage*.kind == ["WEB_SEARCH"]
        usage[0].calls == 1
        usage[0].keySource == "OWN"
        (usage[0].amount as BigDecimal) == 0.008
    }

    def "the documents are not asked first, and the searches of a client are not counted"() {
        given: "a tenant with documents - the chat's web_search would refuse before they were searched"
        def setup = tenantWithWebSearch(true)
        def key = mcpKey(setup.admin, true)

        when:
        def results = (1..4).collect { tool(key, "web_search", [query: "Frage $it".toString()]) }

        then:
        results.every { !it.isError }
        tavily.searches*.query == ["Frage 1", "Frage 2", "Frage 3", "Frage 4"]
    }

    def "a key without web search is not offered the tool, and a call of it is refused - switched on, it is"() {
        given:
        def setup = tenantWithWebSearch()
        def created = api.call(setup.admin, "POST", "/tenant/admin/mcp-keys", [name: "Ohne Web"]) as Map
        def key = created.plainKey as String

        when:
        def result = tool(key, "web_search", [query: "Mindestlohn"])

        then:
        !tools(key)*.name.contains("web_search")
        result.isError
        result.content[0].text == "Unknown tool: web_search - it is not offered to this key (any more); list the tools again"
        tavily.searches == []

        when:
        api.call(setup.admin, "PUT", "/tenant/admin/mcp-keys/${created.key.id}", [webSearch: true])

        then:
        tools(key)*.name.contains("web_search")
        !tool(key, "web_search", [query: "Mindestlohn"]).isError
    }

    def "the key's other switches do not touch it: a key that neither asks nor searches the knowledge searches the web"() {
        given:
        def setup = tenantWithWebSearch()
        def key = (api.call(setup.admin, "POST", "/tenant/admin/mcp-keys", [name: "Nur Web", webSearch: true,
                asksAssistant: false, searchesKnowledge: false]) as Map).plainKey as String

        expect:
        tools(key)*.name == ["web_search"]
        !tool(key, "web_search", [query: "Mindestlohn"]).isError
    }

    def "without the catalog entry or a key for it the tool is not offered"() {
        given:
        def setup = tenantWithWebSearch(false, assigned, ownKey)
        def key = mcpKey(setup.admin, true)

        expect:
        !tools(key)*.name.contains("web_search")
        tool(key, "web_search", [query: "Mindestlohn"]).isError
        tavily.searches == []

        where:
        assigned | ownKey
        false    | true
        true     | false
    }

    def "no query, a long query, nothing found, a failing search: the client's model is told, a failure is not billed"() {
        given:
        def setup = tenantWithWebSearch()
        def key = mcpKey(setup.admin, true)
        String passage = "Mindestlohn " * 50

        when:
        def empty = tool(key, "web_search", [query: " "])
        tool(key, "web_search", [query: passage])

        then:
        empty.isError
        empty.content[0].text == "The query is required."
        tavily.searches*.query == [passage.strip().substring(0, 400)]

        when:
        tavily.nothingFound = true
        def nothing = tool(key, "web_search", [query: "nichts"])

        then:
        !nothing.isError
        nothing.content[0].text == 'No web page matches "nichts".'

        when:
        tavily.nothingFound = false
        tavily.failures = 1
        def failed = tool(key, "web_search", [query: "kaputt"])

        then: "two searches answered - the failed one is not billed"
        failed.isError
        failed.content[0].text == "The web search failed - answer without it and say so."
        (api.admin("GET", "/admin/usage?tenantId=${setup.tenant.id}") as List<Map>).find { it.kind == "WEB_SEARCH" }.calls == 2

        and: "the log names the failure, never Tavily's answer - it may repeat the key and the query"
        RecentLogAppender.installed().entries()*.message().findAll {
            it.startsWith("The web search of tenant ${setup.tenant.id} failed")
        } == ["The web search of tenant ${setup.tenant.id} failed: HttpException (HTTP 401)".toString()]
    }

    def "the admin's global Tavily key is used where the tenant may - and billed as the admin's"() {
        given:
        def setup = tenantWithWebSearch(false, true, false, true)
        api.admin("PUT", "/admin/provider-keys/TAVILY", [apiKey: "global-key-of-TAVILY"])
        def key = mcpKey(setup.admin, true)

        when:
        tool(key, "web_search", [query: "Mindestlohn"])

        then:
        tavily.searches*.apiKey == ["global-key-of-TAVILY"]
        (api.admin("GET", "/admin/usage?tenantId=${setup.tenant.id}") as List<Map>).find { it.kind == "WEB_SEARCH" }.keySource == "GLOBAL"
    }

    def "another tenant's search is its own: its key, its usage"() {
        given:
        def first = tenantWithWebSearch()
        def second = tenantWithWebSearch()

        when:
        tool(mcpKey(first.admin, true), "web_search", [query: "Mindestlohn"])

        then:
        (api.admin("GET", "/admin/usage?tenantId=${first.tenant.id}") as List<Map>)*.kind == ["WEB_SEARCH"]
        (api.admin("GET", "/admin/usage?tenantId=${second.tenant.id}") as List<Map>).isEmpty()
    }

    /** A tenant with Tavily's catalog entry (8 per 1,000 searches) and its key - with documents: one, embedded. */
    private Map tenantWithWebSearch(boolean documents = false, boolean assigned = true, boolean ownKey = true,
                                    boolean globalKeysAllowed = false) {
        def tenant = api.tenant(globalKeysAllowed)
        def webSearch = api.admin("POST", "/admin/models", [provider: "TAVILY", kind: "WEB_SEARCH", modelName: "basic-" + AiApi.unique(),
                displayName: "Websuche " + AiApi.unique(), inputPrice: 8, outputPrice: 0]) as Map
        if (assigned) {
            api.allow(tenant.id, webSearch)
        }
        def admin = api.tenantAdminToken(tenant.id)
        if (ownKey) {
            api.call(admin, "PUT", "/tenant/admin/provider-keys/TAVILY", [apiKey: "own-key-of-TAVILY"])
        }
        if (documents) {
            def embedding = api.embeddingModel()
            api.allow(tenant.id, embedding)
            api.call(admin, "PUT", "/tenant/admin/provider-keys/OPENAI", [apiKey: "own-key-of-OPENAI"])
            api.call(admin, "PUT", "/tenant/admin/embedding-model", [modelId: embedding.id])
            api.awaitDocument(admin, api.upload(admin, "regeln.txt", "Der Mindestlohn steht nicht in unseren Regeln.").id)
        }
        [tenant: tenant, admin: admin]
    }

    private String mcpKey(String admin, boolean webSearch) {
        (api.call(admin, "POST", "/tenant/admin/mcp-keys", [name: "Claude " + AiApi.unique(), webSearch: webSearch]) as Map).plainKey
    }

    private List<Map> tools(String key) {
        rpc(key, "tools/list", [:]).result.tools as List<Map>
    }

    /** A tool's result. */
    private Map tool(String key, String name, Map arguments) {
        rpc(key, "tools/call", [name: name, arguments: arguments]).result as Map
    }

    private Map rpc(String key, String method, Map params) {
        client.toBlocking().retrieve(HttpRequest.POST("/mcp", [jsonrpc: "2.0", id: UUID.randomUUID().toString(),
                method: method, params: params]).bearerAuth(key), Map) as Map
    }
}
