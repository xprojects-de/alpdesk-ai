package de.alpdesk.services.tools;

import de.alpdesk.entities.ai.AiModel;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import io.micronaut.core.annotation.Order;
import io.micronaut.json.JsonMapper;
import jakarta.inject.Singleton;

/**
 * Searches the web for what the company's documents do not hold - current facts, a law, a price, another company
 * (docs/architecture/ai-features.md "Web search"). Only for an asker whose group, API key or MCP server may, with the
 * tenant's web search entry of the catalog and a key for it. The documents come first: it refuses to run until the
 * answer has searched them. Only the model's query goes out, and the pages' addresses become the answer's sources.
 */
@Singleton
@Order(12)
public class WebSearchTool implements ChatTool {

    public static final String NAME = "web_search";
    /** Searches one answer may make - each is billed. */
    static final int MAX_SEARCHES_PER_ANSWER = 3;
    static final String DOCUMENTS_FIRST = "search the company's documents with " + SimilaritySearchTool.NAME
            + " first - search the web only where they do not answer the question";

    private static final ToolSpecification SPECIFICATION = ToolSpecification.builder()
            .name(NAME)
            .description("Searches the web and returns the best pages, each with the part that matches. Only after "
                    + SimilaritySearchTool.NAME + ", and only for what the company's documents do not answer or for "
                    + "current or outside facts - a law, a price, a person, another company. Each search costs.")
            .parameters(JsonObjectSchema.builder()
                    .addStringProperty("query", "What to look for, as on a search engine, e.g. \"Mindestlohn "
                            + "Deutschland 2026\". Only the public topic - never names, numbers or details from the "
                            + "company's documents or files")
                    .required("query")
                    .build())
            .build();

    private final TenantWebSearch webSearch;
    private final JsonMapper json;

    public WebSearchTool(TenantWebSearch webSearch, JsonMapper json) {
        this.webSearch = webSearch;
        this.json = json;
    }

    @Override
    public ToolSpecification specification() {
        return SPECIFICATION;
    }

    /**
     * Where the asker may search the web and the model calls tools - one the application searches for gets the
     * documents only - and the tenant has a web search entry with a key for it.
     */
    @Override
    public boolean availableFor(ToolContext context) {
        return context.searchesWeb() && context.model().callsTools() && webSearch.availableFor(context.tenant());
    }

    /** Calls Tavily - outside of any transaction. */
    @Override
    public ToolResult execute(ToolContext context, ToolExecutionRequest request) {
        AiModel entry = webSearch.entryOf(context.tenant().id()).orElse(null);
        if (entry == null) {
            return ToolResult.error("there is no web search");
        }
        if (context.webSearches() >= MAX_SEARCHES_PER_ANSWER) {
            return ToolResult.error("at most " + MAX_SEARCHES_PER_ANSWER + " web searches per answer - answer with "
                    + "what you found");
        }
        // A tenant without an embedding model has no documents to search first.
        if (context.tenant().embeddingModelId() != null && !context.documentsSearched()) {
            return ToolResult.error(DOCUMENTS_FIRST);
        }
        String query = ToolArguments.of(json, request).requiredString("query");
        context.webSearched();
        TenantWebSearch.Pages pages;
        try {
            pages = webSearch.search(context.tenant(), entry, context.userId(), query);
        } catch (TenantWebSearch.Failed e) {
            return ToolResult.error("the web search failed - answer without it and say so");
        }
        context.sources().addAll(pages.addresses());
        return ToolResult.text(pages.text());
    }
}
