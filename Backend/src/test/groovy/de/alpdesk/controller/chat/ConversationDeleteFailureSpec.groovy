package de.alpdesk.controller.chat

import de.alpdesk.entities.chat.ConversationOwner
import de.alpdesk.repositories.chat.ConversationRepository
import de.alpdesk.repositories.tenant.TenantRepository
import de.alpdesk.services.ai.AiApi
import de.alpdesk.services.ai.FakeAiModels
import de.alpdesk.services.tenant.TenantDatabases
import io.micronaut.context.annotation.Property
import io.micronaut.context.annotation.Replaces
import io.micronaut.context.annotation.Requires
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import jakarta.inject.Singleton
import spock.lang.Shared
import spock.lang.Specification

import javax.sql.DataSource

/**
 * A deleted user's conversations are deleted after the user (docs/privacy.md). One conversation that cannot be
 * removed stays behind unreachable - the others go all the same: nobody deletes the user a second time.
 */
@MicronautTest(transactional = false)
@Property(name = "spec.name", value = "ConversationDeleteFailureSpec")
class ConversationDeleteFailureSpec extends Specification {

    @Inject
    @Client("/")
    HttpClient client

    @Inject
    FakeAiModels fake

    @Inject
    TenantRepository tenants

    @Inject
    TenantDatabases databases

    @Inject
    FailingConversations conversations

    @Shared
    AiApi api

    def setup() {
        api = api ?: new AiApi(client)
        fake.reset()
    }

    def cleanup() {
        conversations.failing.clear()
    }

    def "a conversation that cannot be removed does not keep the deleted user's other conversations"() {
        given:
        def tenant = api.tenant()
        def model = api.chatModel()
        api.allow(tenant.id, model)
        def admin = api.tenantAdminToken(tenant.id)
        api.call(admin, "PUT", "/tenant/admin/provider-keys/OPENAI", [apiKey: "own-key-of-OPENAI"])
        api.call(admin, "PUT", "/tenant/admin/provider-keys/ANTHROPIC", [apiKey: "own-key-of-ANTHROPIC"])
        api.call(admin, "PUT", "/tenant/admin/provider-keys/GEMINI", [apiKey: "own-key-of-GEMINI"])
        def leaving = api.user(tenant.id)
        3.times { api.ask(leaving.token, [modelId: model.id, message: "Frage " + it]) }
        def ids = (api.call(leaving.token, "GET", "/tenant/chat/conversations") as List)*.id
        // The middle one fails: whichever way the list is walked, one conversation comes after it.
        conversations.failing << (ids[1] as Long)

        when:
        def status = api.status(api.adminToken, "DELETE", "/admin/tenants/${tenant.id}/users/${leaving.id}")

        then:
        status == HttpStatus.NO_CONTENT
        conversationsOf(tenant, leaving.id) == [ids[1] as Long]
    }

    private List<Long> conversationsOf(Map tenant, Object userId) {
        def databaseName = tenants.findById(tenant.id as Long).get().databaseName()
        databases.dataSource(databaseName).connection.withCloseable { connection ->
            def result = connection.createStatement().executeQuery("SELECT id FROM conversation WHERE user_id = ${userId}")
            def ids = []
            while (result.next()) {
                ids << result.getLong(1)
            }
            ids
        }
    }

    /** The real repository, failing to delete the conversations named. */
    @Singleton
    @Replaces(ConversationRepository)
    @Requires(property = "spec.name", value = "ConversationDeleteFailureSpec")
    static class FailingConversations extends ConversationRepository {

        final Set<Long> failing = Collections.synchronizedSet([] as Set<Long>)

        @Override
        boolean delete(DataSource dataSource, Long id, ConversationOwner owner) {
            if (failing.contains(id)) {
                throw new IllegalStateException("The tenant database is out of reach")
            }
            super.delete(dataSource, id, owner)
        }
    }
}
