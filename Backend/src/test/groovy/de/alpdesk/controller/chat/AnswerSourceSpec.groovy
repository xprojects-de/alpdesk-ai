package de.alpdesk.controller.chat

import de.alpdesk.services.ai.AiApi
import de.alpdesk.services.ai.FakeAiModels
import de.alpdesk.services.mcp.FakeMcpSoftware
import de.alpdesk.services.tools.FakeTavilySearch
import dev.langchain4j.data.message.SystemMessage
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import spock.lang.Shared
import spock.lang.Specification

/**
 * The answer source in the system prompt (docs/architecture/ai-features.md "The system prompt"): what the connected
 * software returns is the company's own data - "documents only" includes it, "nothing found" means the documents and
 * the software asked, and "documents first" adds general knowledge only after both. A tenant without connected software
 * reads the rules word for word as before.
 */
@MicronautTest(transactional = false)
class AnswerSourceSpec extends Specification {

    static final String CITE = """\
            After each statement or section taken from a document, name it in brackets - its file name only, without
            the folder, e.g. "(Source: Manual.pdf)" with "Source" in the answer's language.""".stripIndent()
    static final String DOCUMENTS_ONLY = """\
            Answer only from what the documents say. When they do not answer the question, say so - do not answer from
            general knowledge, never invent facts.""".stripIndent()
    static final String DOCUMENTS_AND_WEB_ONLY = "Answer only from what the documents and the web pages found say."
    static final String DOCUMENTS_AND_SOFTWARE_ONLY = """\
            Answer only from what the documents and the company's software (its tools' results) say. When neither answers
            the question, say so""".stripIndent()
    static final String DOCUMENTS_SOFTWARE_AND_WEB_ONLY = """\
            Answer only from what the documents, the company's software (its tools' results) and the web pages found
            say.""".stripIndent()
    static final String GENERAL_KNOWLEDGE = "Where they do not cover a point, you may add general knowledge"
    static final String SOFTWARE_FIRST = "What the company's software returns is the company's own data, not general knowledge"
    static final String NOT_FOUND = """\
            When the passages found do not answer the question, say that you found nothing about it in the documents
            searched - never that something does not exist or is not documented: a search can miss what is there.
            Names, values, codes and settings that are not in the passages are never written as if documented. A
            conclusion from a similar case - another model, another product - is named as a conclusion, with the
            document it is drawn from.""".stripIndent()
    static final String NOT_FOUND_WITH_SOFTWARE = """\
            When the passages found do not answer the question, or it asks for the records of the company's software,
            call those of the software's tools that can answer it before you answer - none where no tool fits the question.
            When that leaves it unanswered, say that you found nothing about it in the documents and the software asked""".stripIndent()

    @Inject
    @Client("/")
    HttpClient client

    @Inject
    FakeAiModels fake

    @Inject
    FakeTavilySearch tavily

    @Shared
    AiApi api

    FakeMcpSoftware software = new FakeMcpSoftware()

    def setup() {
        api = api ?: new AiApi(client)
        fake.reset()
        tavily.reset()
    }

    def cleanup() {
        software.stop()
    }

    def "answer source x connected software x web search: the rule names every source the question may use"() {
        given:
        def setup = tenant(answerSource, withSoftware, withWeb)

        when:
        api.ask(setup.user.token as String, [modelId: setup.chat.id, message: "Wie ist der Stand der Rechnung 4711?"])

        then:
        def prompt = systemPrompt()
        expected.every { prompt.contains(it) }
        !absent.any { prompt.contains(it) }

        where:
        answerSource      | withSoftware | withWeb || expected                                                        | absent
        "DOCUMENTS_ONLY"  | false        | false   || [DOCUMENTS_ONLY, NOT_FOUND]                                     | [SOFTWARE_FIRST, NOT_FOUND_WITH_SOFTWARE]
        "DOCUMENTS_ONLY"  | false        | true    || [DOCUMENTS_AND_WEB_ONLY, NOT_FOUND]                             | [DOCUMENTS_ONLY, NOT_FOUND_WITH_SOFTWARE]
        "DOCUMENTS_ONLY"  | true         | false   || [DOCUMENTS_AND_SOFTWARE_ONLY, NOT_FOUND_WITH_SOFTWARE]           | [DOCUMENTS_ONLY, NOT_FOUND, SOFTWARE_FIRST]
        "DOCUMENTS_ONLY"  | true         | true    || [DOCUMENTS_SOFTWARE_AND_WEB_ONLY, NOT_FOUND_WITH_SOFTWARE]       | [DOCUMENTS_ONLY, DOCUMENTS_AND_WEB_ONLY, NOT_FOUND]
        "DOCUMENTS_FIRST" | false        | false   || [GENERAL_KNOWLEDGE, NOT_FOUND]                                  | [SOFTWARE_FIRST, NOT_FOUND_WITH_SOFTWARE]
        "DOCUMENTS_FIRST" | false        | true    || [GENERAL_KNOWLEDGE, NOT_FOUND]                                  | [SOFTWARE_FIRST, DOCUMENTS_AND_WEB_ONLY]
        "DOCUMENTS_FIRST" | true         | false   || [GENERAL_KNOWLEDGE, SOFTWARE_FIRST, NOT_FOUND_WITH_SOFTWARE]    | [DOCUMENTS_AND_SOFTWARE_ONLY, NOT_FOUND]
        "DOCUMENTS_FIRST" | true         | true    || [GENERAL_KNOWLEDGE, SOFTWARE_FIRST, NOT_FOUND_WITH_SOFTWARE]    | [DOCUMENTS_SOFTWARE_AND_WEB_ONLY, NOT_FOUND]
    }

    def "with software the model is told to use its tools wherever the documents do not answer"() {
        given:
        def setup = tenant("DOCUMENTS_ONLY", true, false)

        when:
        api.ask(setup.user.token as String, [modelId: setup.chat.id, message: "Wie ist der Stand der Rechnung 4711?"])

        then:
        (fake.chats.first().tools as List<String>).containsAll(["similarity_search", "Buchhaltung__find_invoice"])
        systemPrompt().contains("use them\nfor its current records and wherever the documents do not answer the question")
    }

    def "a tenant without connected software reads the rules about the documents word for word as before"() {
        given:
        def setup = tenant("DOCUMENTS_ONLY", false, false)

        when:
        api.ask(setup.user.token as String, [modelId: setup.chat.id, message: "Frage"])

        then:
        systemPrompt().contains(CITE + "\n" + DOCUMENTS_ONLY + "\n" + NOT_FOUND)
        !systemPrompt().contains("software")
    }

    /**
     * A tenant with an embedding model (so similarity_search is offered, no document needed), the given answer source,
     * and a user who reaches the software "Buchhaltung" and the web search, each through a group, as asked.
     */
    private Map tenant(String answerSource, boolean withSoftware, boolean withWeb) {
        def tenant = api.tenant()
        def admin = api.tenantAdminToken(tenant.id)
        def chat = api.chatModel()
        def embedding = api.embeddingModel()
        api.allow(tenant.id, chat)
        api.allow(tenant.id, embedding)
        api.call(admin, "PUT", "/tenant/admin/provider-keys/ANTHROPIC", [apiKey: "own-key-of-ANTHROPIC"])
        api.call(admin, "PUT", "/tenant/admin/provider-keys/OPENAI", [apiKey: "own-key-of-OPENAI"])
        api.call(admin, "PUT", "/tenant/admin/embedding-model", [modelId: embedding.id])
        api.call(admin, "PUT", "/tenant/admin/assistant", [instructions: "", answerSource: answerSource,
                creativity: "MEDIUM", reasoning: "LOW", searchResults: 5])
        def user = api.user(tenant.id)
        if (withSoftware) {
            def connection = api.call(admin, "POST", "/tenant/admin/mcp-connections",
                    [name: "Buchhaltung", baseUrl: software.url()]) as Map
            def find = (connection.tools as List<Map>).find { it.name == "find_invoice" }
            api.call(admin, "PUT", "/tenant/admin/mcp-connections/${connection.id}/tools/${find.id}", [enabled: true])
            api.grant(admin, connection.id, user.id, "READ")
        }
        if (withWeb) {
            def webSearch = api.admin("POST", "/admin/models", [provider: "TAVILY", kind: "WEB_SEARCH",
                    modelName: "basic-" + AiApi.unique(), displayName: "Websuche " + AiApi.unique(), inputPrice: 8, outputPrice: 0]) as Map
            api.allow(tenant.id, webSearch)
            api.call(admin, "PUT", "/tenant/admin/provider-keys/TAVILY", [apiKey: "own-key-of-TAVILY"])
            api.call(admin, "POST", "/tenant/admin/groups", [name: "Recherche " + AiApi.unique(), userIds: [user.id],
                                                             webSearch: true])
        }
        [tenant: tenant, admin: admin, chat: chat, user: user]
    }

    private String systemPrompt() {
        (fake.chats.first().messages.first() as SystemMessage).text()
    }
}
