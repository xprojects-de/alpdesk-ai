package de.alpdesk.services.mcp;

import de.alpdesk.entities.ai.AiModel;
import de.alpdesk.entities.tenant.Tenant;
import de.alpdesk.repositories.tenant.TenantRepository;
import de.alpdesk.services.common.ServiceException;
import de.alpdesk.services.tools.TenantWebSearch;
import io.micronaut.context.annotation.Factory;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.server.McpStatelessServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema;
import jakarta.inject.Singleton;

import java.util.Map;

/**
 * The tenant's web search as a tool of its MCP server (docs/architecture/mcp.md "Searching the web"): the client's
 * model searches itself, with the tenant's web search entry and key, each search recorded as the tenant's usage.
 * Offered to a key with web search where the tenant has one ({@link McpKeyService#toolsOf}).
 * <p>
 * A web search and nothing else (decided 23 December 2026): /mcp keeps nothing between calls, so the chat's rules of
 * one answer - the documents first, at most three searches - have nothing to hold on to here. What a client's model
 * searches for and how often is the client's matter; the tenant admin's switch at the key is the release.
 */
@Factory
public class WebMcpTools {

    static final String WEB_SEARCH = "web_search";
    /** Reads only, and reaches beyond the company: the open world. */
    private static final McpSchema.ToolAnnotations READ_ONLY_OPEN_WORLD =
            new McpSchema.ToolAnnotations(null, true, false, null, true, null);
    private static final String SCHEMA = """
            {
              "type": "object",
              "properties": {
                "query": {"type": "string", "description": "The search query, as typed into a search engine: a few key words or a short question, e.g. \\"current base interest rate\\". Only the public topic - never names, numbers or details from the company's documents or files"}
              },
              "required": ["query"]
            }""";
    private static final String DESCRIPTION = "Searches the web and returns the best pages, each with its address and "
            + "the part that matches the query. Use it for anything that needs current or public information from the "
            + "internet. Name the pages' addresses as sources. Each search is billed to the company.";

    private final TenantWebSearch webSearch;
    private final TenantRepository tenants;
    private final McpJsonMapper json;

    public WebMcpTools(TenantWebSearch webSearch, TenantRepository tenants, McpJsonMapper json) {
        this.webSearch = webSearch;
        this.tenants = tenants;
        this.json = json;
    }

    @Singleton
    SyncToolSpecification webSearch() {
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name(WEB_SEARCH)
                .description(DESCRIPTION)
                .inputSchema(json, SCHEMA)
                .annotations(READ_ONLY_OPEN_WORLD)
                .build();
        return SyncToolSpecification.builder().tool(tool)
                .callHandler(AssistantMcpTools.guarded(WEB_SEARCH, this::search)).build();
    }

    /**
     * The pages that match the query, marked as unchecked material. A failing search is a tool error the client's
     * model reads. A web search or key taken from the tenant since the client listed its tools is an unknown tool
     * before this runs (BrandedMcpServer.notOffered) - the checks here are for the moment in between.
     */
    private McpSchema.CallToolResult search(McpTransportContext context, McpSchema.CallToolRequest request) {
        Map<String, Object> arguments = request.arguments() == null ? Map.of() : request.arguments();
        if (!(arguments.get("query") instanceof String query) || query.isBlank()) {
            return text("The query is required.", true);
        }
        Long tenantId = AssistantMcpTools.tenantId(context);
        Tenant tenant = tenants.findById(tenantId)
                .orElseThrow(() -> new IllegalStateException("The MCP key's tenant " + tenantId + " is gone"));
        AiModel entry = webSearch.entryOf(tenantId).orElse(null);
        if (entry == null) {
            return text("There is no web search.", true);
        }
        try {
            return text(webSearch.search(tenant, entry, null, query).text(), false);
        } catch (TenantWebSearch.Failed e) {
            return text("The web search failed - answer without it and say so.", true);
        } catch (ServiceException e) {
            return text(e.getMessage(), true);
        }
    }

    private static McpSchema.CallToolResult text(String text, boolean isError) {
        return McpSchema.CallToolResult.builder().addTextContent(text).isError(isError).build();
    }
}
