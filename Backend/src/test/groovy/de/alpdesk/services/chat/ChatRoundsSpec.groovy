package de.alpdesk.services.chat

import spock.lang.Specification

/**
 * app.chat.rounds (docs/architecture/ai-features.md "Tools"): the last round of an answer must answer without tools,
 * so with fewer than two rounds the assistant would never search the documents - such a value is refused.
 */
class ChatRoundsSpec extends Specification {

    def "fewer than two rounds are refused: #rounds"() {
        when:
        chatService(rounds)

        then:
        def e = thrown(IllegalArgumentException)
        e.message == "app.chat.rounds must be at least 2"

        where:
        rounds << [1, 0, -3]
    }

    def "two rounds and more are taken: #rounds"() {
        expect:
        chatService(rounds) != null

        where:
        rounds << [2, 12, 40]
    }

    private static ChatService chatService(int rounds) {
        new ChatService(null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, rounds, 12, 16)
    }
}
