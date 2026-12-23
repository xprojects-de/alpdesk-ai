package de.alpdesk.controller.common

import io.micronaut.context.annotation.Value
import io.micronaut.http.server.HttpServerConfiguration
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import spock.lang.Specification

import java.time.Duration

/**
 * An answer in one piece (ask_assistant at /mcp, POST /api/v1/chat, /a2a) sends nothing until it is done. The server
 * closes a connection nothing went over for its idle timeout - so that one must outlast the longest such answer.
 */
@MicronautTest(startApplication = false)
class IdleTimeoutSpec extends Specification {

    @Inject
    HttpServerConfiguration server

    @Value('${app.a2a.timeout}')
    Duration agentTimeout

    def "the server keeps a quiet connection longer than an answering agent may take"() {
        expect:
        server.idleTimeout > agentTimeout
    }
}
