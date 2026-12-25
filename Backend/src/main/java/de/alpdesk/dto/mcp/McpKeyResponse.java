package de.alpdesk.dto.mcp;

import de.alpdesk.entities.mcp.TenantMcpKey;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;

import java.time.Instant;
import java.util.List;

/**
 * One of the tenant's MCP keys as shown - its prefix, never the key; description: what it releases, in the tenant
 * admin's words; areaIds: what it finds besides the company knowledge;
 * connectionIds: the connected software it may use; changingConnectionIds: those of them whose changing tools go to its
 * MCP client too; taskIds: the scheduled tasks it may list and start; asksAssistant, searchesKnowledge,
 * listsDocuments: our own tools it is offered at /mcp.
 */
@Serdeable
public record McpKeyResponse(Long id, String name, @Nullable String description, String keyPrefix, boolean webSearch, List<Long> areaIds,
                             List<Long> connectionIds, List<Long> taskIds, Instant createdAt,
                             @Nullable Instant lastUsedAt,
                             /** The doors it opens: /mcp and /a2a. */
                             boolean mcp, boolean a2a, List<Long> changingConnectionIds,
                             boolean asksAssistant, boolean searchesKnowledge, boolean listsDocuments) {

    public static McpKeyResponse from(TenantMcpKey key, List<Long> areaIds, List<Long> connectionIds,
                                      List<Long> changingConnectionIds, List<Long> taskIds) {
        return new McpKeyResponse(key.id(), key.name(), key.description(), key.keyPrefix(), key.webSearch(), List.copyOf(areaIds),
                List.copyOf(connectionIds), List.copyOf(taskIds), key.createdAt(), key.lastUsedAt(), key.mcp(), key.a2a(),
                List.copyOf(changingConnectionIds), key.asksAssistant(), key.searchesKnowledge(), key.listsDocuments());
    }
}
