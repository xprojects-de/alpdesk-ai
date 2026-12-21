package de.alpdesk.services.mcp;

import de.alpdesk.entities.document.KnowledgeArea;
import de.alpdesk.entities.tenant.Tenant;
import de.alpdesk.repositories.document.DocumentRepository;
import de.alpdesk.repositories.document.DocumentRepository.FolderCount;
import de.alpdesk.repositories.document.DocumentRepository.Beginning;
import de.alpdesk.repositories.document.DocumentRepository.ListedDocument;
import de.alpdesk.services.document.DocumentIndexer;
import de.alpdesk.services.document.KnowledgeAreaService;
import de.alpdesk.services.document.KnowledgeScope;
import de.alpdesk.services.tenant.TenantDatabases;
import de.alpdesk.services.tools.ReadDocumentTool;
import io.micronaut.context.annotation.Value;
import io.micronaut.core.annotation.Nullable;
import jakarta.inject.Singleton;

import javax.sql.DataSource;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * The MCP server's list of the documents a key finds (list_documents, docs/architecture/mcp.md "Searching the
 * knowledge"): the company knowledge and each of the key's areas as a group of its own, one line per READY document -
 * path, title, id, length, last change - so the client's model sees what there is and reads by id with read_document.
 * No model is called: the title is the one the indexer puts in front of every chunk, computed from the text's beginning.
 * <p>
 * A group of more than {@value #PAGE} documents shows its folders with their counts instead, unless the call narrows
 * it with a filter or a folder; then the documents are listed {@value #PAGE} a page.
 */
@Singleton
public class DocumentList {

    static final int PAGE = 200;
    /**
     * The folders an overview names at most, the largest ones: a knowledge source on a mailbox has a folder per
     * message, one on a customers' folder a folder per customer - thousands of lines no MCP client takes.
     */
    static final int MAX_FOLDERS = 200;
    /**
     * The documents a filter's words may match in path or text beginning, before the titles are checked: each match is
     * loaded with 2,000 characters of its text. Beyond it the answer asks to narrow the filter - a word that stands in
     * nearly every text would load a large knowledge at once.
     */
    static final int MAX_FILTERED = 5_000;
    /** A filter is a few words: each one is a condition of the statement, read against every document's beginning. */
    static final int MAX_FILTER_LENGTH = 200;
    static final String COMPANY_KNOWLEDGE = "Company knowledge";
    /** How the folder overview names the documents without a folder - and how the folder argument asks for them. */
    static final String NO_FOLDER = "(no folder)";

    private final DocumentRepository documents;
    private final KnowledgeAreaService areas;
    private final TenantDatabases databases;
    private final ZoneId zone;

    public DocumentList(DocumentRepository documents, KnowledgeAreaService areas, TenantDatabases databases,
                        @Value("${app.timezone}") String zone) {
        this.documents = documents;
        this.areas = areas;
        this.databases = databases;
        this.zone = ZoneId.of(zone);
    }

    /** What the call asks for: words of path or title, one group by its name, a folder with its sub-folders, a page. */
    record Request(@Nullable String filter, @Nullable String area, @Nullable String folder, int page) {
    }

    /** The text the client's model reads; error: a tool error; noMatch: a filter was given and no document matches. */
    record Answer(String text, boolean error, boolean noMatch) {
    }

    private record Group(String label, @Nullable Long areaId) {
    }

    private record Line(Group group, ListedDocument document) {
    }

    Answer list(Tenant tenant, KnowledgeScope scope, Request request) {
        List<Group> groups = groups(tenant.id(), scope);
        if (request.area() != null && !request.area().isBlank()) {
            Group chosen = chosen(groups, request.area().strip());
            if (chosen == null) {
                return new Answer(unknownArea(request.area().strip(), groups), true, false);
            }
            groups = List.of(chosen);
        }
        DataSource dataSource = databases.dataSource(tenant.databaseName());
        if (request.filter() != null && request.filter().length() > MAX_FILTER_LENGTH) {
            return new Answer("The filter is too long - a few words of at most " + MAX_FILTER_LENGTH
                    + " characters together.", true, false);
        }
        List<String> words = words(request.filter());
        String folder = folder(request.folder());
        boolean narrowed = !words.isEmpty() || folder != null;
        List<Group> overviews = narrowed ? List.of() : tooLarge(dataSource, groups);
        List<Group> listed = groups.stream().filter(group -> !overviews.contains(group)).toList();
        List<ListedDocument> found = listed.isEmpty() ? List.of() : documents.findListed(dataSource,
                hasCompany(listed), areaIds(listed), folder, words, MAX_FILTERED + 1);
        if (!words.isEmpty() && found.size() > MAX_FILTERED) {
            return new Answer("More than " + number(MAX_FILTERED) + " documents have \"" + String.join(" ", words)
                    + "\" in their path or at the start of their text - too many to list. Narrow the filter: add a "
                    + "word, or name a folder or an area.", false, false);
        }
        List<Line> lines = lines(listed, found, words);
        int pages = Math.max(1, (lines.size() + PAGE - 1) / PAGE);
        if (request.page() > pages) {
            return new Answer("There " + (pages == 1 ? "is only 1 page" : "are only " + pages + " pages") + " - call "
                    + "again with page 1" + (pages == 1 ? "." : " to " + pages + "."), false, false);
        }
        return new Answer(render(dataSource, groups, overviews, lines, narrowed, request.page(), pages), false,
                !words.isEmpty() && lines.isEmpty());
    }

    /** The company knowledge first, then the key's areas by name - each a group of its own. */
    private List<Group> groups(Long tenantId, KnowledgeScope scope) {
        List<Group> groups = new ArrayList<>();
        groups.add(new Group(COMPANY_KNOWLEDGE, null));
        for (KnowledgeArea area : areas.findAll(tenantId)) {
            if (scope.includes(area.id())) {
                groups.add(new Group("Area \"" + area.name() + "\"", area.id()));
            }
        }
        return groups;
    }

    /** The group of this name - an area's name or its label as the list shows it, case-insensitive. */
    private static @Nullable Group chosen(List<Group> groups, String name) {
        for (Group group : groups) {
            if (group.label().equalsIgnoreCase(name) || group.label().equalsIgnoreCase("Area \"" + name + "\"")) {
                return group;
            }
        }
        return null;
    }

    /** The same for an area that does not exist and one the key is not assigned to: the server tells them not apart. */
    private static String unknownArea(String name, List<Group> groups) {
        List<String> names = new ArrayList<>();
        for (Group group : groups) {
            names.add(group.areaId() == null ? "\"" + COMPANY_KNOWLEDGE + "\"" : group.label().substring("Area ".length()));
        }
        return "There is no area \"" + name + "\" to list. The area can be: " + String.join(", ", names) + ".";
    }

    private static List<String> words(@Nullable String filter) {
        if (filter == null || filter.isBlank()) {
            return List.of();
        }
        return Stream.of(filter.strip().toLowerCase(Locale.ROOT).split("\\s+")).distinct().toList();
    }

    /** The folder asked for without slashes around it; "" for the documents without one; null for every folder. */
    private static @Nullable String folder(@Nullable String folder) {
        if (folder == null || folder.isBlank()) {
            return null;
        }
        if (folder.strip().equalsIgnoreCase(NO_FOLDER)) {
            return "";
        }
        String trimmed = folder.strip().replaceAll("^/+|/+$", "");
        return trimmed.isEmpty() ? null : trimmed;
    }

    private List<Group> tooLarge(DataSource dataSource, List<Group> groups) {
        Map<Long, Integer> counts = documents.countListed(dataSource, hasCompany(groups), areaIds(groups));
        return groups.stream().filter(group -> counts.getOrDefault(group.areaId(), 0) > PAGE).toList();
    }

    /**
     * The documents found, in group order, by path. The words were checked in SQL against path and text beginning
     * (coarse) and are checked here against path and title - the title exists only here. Without words the text's
     * beginnings are not read: only the page shown needs them ({@link #withTitles}).
     */
    private static List<Line> lines(List<Group> groups, List<ListedDocument> found, List<String> words) {
        List<Line> lines = new ArrayList<>();
        for (ListedDocument document : found) {
            if (words.isEmpty() || matches(document.path(), title(document), words)) {
                lines.add(new Line(groupOf(groups, document.areaId()), document));
            }
        }
        lines.sort(Comparator.<Line>comparingInt(line -> groups.indexOf(line.group()))
                .thenComparing(line -> line.document().path().toLowerCase(Locale.ROOT))
                .thenComparing(line -> line.document().id()));
        return lines;
    }

    /**
     * The indexer's title, from the beginning of the text: when the text goes on, its last line may be cut off - left
     * out, so no shortened line becomes the title (a document whose title comes later shows its path alone).
     */
    static String title(ListedDocument document) {
        String beginning = document.beginning();
        int lastBreak = beginning.lastIndexOf('\n');
        if (document.length() > DocumentRepository.LISTED_BEGINNING && lastBreak > 0) {
            beginning = beginning.substring(0, lastBreak);
        }
        return DocumentIndexer.title(beginning);
    }

    private static boolean matches(String path, String title, List<String> words) {
        String inPath = path.toLowerCase(Locale.ROOT);
        String inTitle = title.toLowerCase(Locale.ROOT);
        for (String word : words) {
            if (!inPath.contains(word) && !inTitle.contains(word)) {
                return false;
            }
        }
        return true;
    }

    private String render(DataSource dataSource, List<Group> groups, List<Group> overviews, List<Line> lines,
                          boolean narrowed, int page, int pages) {
        List<Line> ofPage = lines.subList((page - 1) * PAGE, Math.min(lines.size(), page * PAGE));
        List<Line> shown = withTitles(dataSource, groups, ofPage);
        StringBuilder text = new StringBuilder();
        for (Group group : groups) {
            if (overviews.contains(group)) {
                if (page == 1) {
                    text.append(overview(dataSource, group)).append("\n\n");
                }
                continue;
            }
            List<Line> ofGroup = shown.stream().filter(line -> line.group().equals(group)).toList();
            // Counted without the documents that left the group since the list was read (withTitles).
            long all = count(lines, group) - (count(ofPage, group) - ofGroup.size());
            if (all == 0 && page == 1) {
                text.append(group.label()).append(narrowed ? ": no document matches.\n\n" : ": no documents.\n\n");
            } else if (!ofGroup.isEmpty()) {
                text.append(group.label()).append(" (").append(documentCount(all)).append("):\n");
                ofGroup.forEach(line -> text.append(line(line)).append('\n'));
                text.append('\n');
            }
        }
        if (pages > 1) {
            text.append("Page ").append(page).append(" of ").append(pages)
                    .append(page < pages ? " - call again with page " + (page + 1) + "." : ".").append("\n\n");
        }
        return text.append("Read a document by its id with ").append(KnowledgeMcpTools.READ_DOCUMENT)
                .append(" - whole up to ").append(number(ReadDocumentTool.WHOLE_DOCUMENT))
                .append(" characters, a longer one in parts; ").append(KnowledgeMcpTools.SEARCH_KNOWLEDGE)
                .append(" finds the passages that answer a question.").toString();
    }

    private static long count(List<Line> lines, Group group) {
        return lines.stream().filter(line -> line.group().equals(group)).count();
    }

    /**
     * The lines of a page with their texts' lengths and beginnings, read now where the list was made without them. A
     * document that is no longer one of these groups' READY ones - replaced, moved or deleted since the list was
     * read - is left out.
     */
    private List<Line> withTitles(DataSource dataSource, List<Group> groups, List<Line> shown) {
        List<Long> missing = shown.stream().map(Line::document).filter(document -> document.beginning() == null)
                .map(ListedDocument::id).toList();
        if (missing.isEmpty()) {
            return shown;
        }
        Map<Long, Beginning> beginnings =
                documents.findBeginnings(dataSource, hasCompany(groups), areaIds(groups), missing);
        List<Line> titled = new ArrayList<>();
        for (Line line : shown) {
            Beginning beginning = beginnings.get(line.document().id());
            if (line.document().beginning() != null) {
                titled.add(line);
            } else if (beginning != null) {
                titled.add(new Line(line.group(), line.document().with(beginning)));
            }
        }
        return titled;
    }

    private String line(Line line) {
        ListedDocument document = line.document();
        String title = title(document);
        return "- \"" + document.path() + "\"" + (title.isEmpty() ? "" : " – " + title)
                + " (document " + document.id() + ", " + number(document.length()) + " characters, updated "
                + document.updatedAt().atZone(zone).toLocalDate() + ")";
    }

    /**
     * A group too large to list: its top folders with their counts, and how to list them - of more than
     * {@value #MAX_FOLDERS} folders the largest ones, the others as a sum.
     */
    private String overview(DataSource dataSource, Group group) {
        List<FolderCount> folders = documents.countByTopFolder(dataSource, group.areaId());
        int all = folders.stream().mapToInt(FolderCount::documents).sum();
        List<FolderCount> named = largest(folders);
        StringBuilder text = new StringBuilder(group.label()).append(" (").append(documentCount(all))
                .append(" - too many to list, by folder):\n");
        String example = null;
        for (FolderCount folder : named) {
            String name = folder.folder().isEmpty() ? NO_FOLDER : "\"" + folder.folder() + "\"";
            text.append("- ").append(name).append(": ").append(documentCount(folder.documents())).append('\n');
            example = example == null && !folder.folder().isEmpty() ? folder.folder() : example;
        }
        if (named.size() < folders.size()) {
            int left = all - named.stream().mapToInt(FolderCount::documents).sum();
            text.append("- ").append(number(folders.size() - named.size())).append(" more folders: ")
                    .append(documentCount(left)).append(" - find them with filter\n");
        }
        return text.append("List them with folder").append(example == null ? "" : " (e.g. \"" + example + "\")")
                .append(" or narrow down with filter.").toString();
    }

    /** At most {@value #MAX_FOLDERS} folders, those with the most documents - in the order they came, by name. */
    private static List<FolderCount> largest(List<FolderCount> folders) {
        if (folders.size() <= MAX_FOLDERS) {
            return folders;
        }
        List<FolderCount> bySize = new ArrayList<>(folders);
        bySize.sort(Comparator.comparingInt(FolderCount::documents).reversed());
        List<FolderCount> kept = bySize.subList(0, MAX_FOLDERS);
        return folders.stream().filter(kept::contains).toList();
    }

    private static boolean hasCompany(List<Group> groups) {
        return groups.stream().anyMatch(group -> group.areaId() == null);
    }

    private static List<Long> areaIds(List<Group> groups) {
        return groups.stream().map(Group::areaId).filter(Objects::nonNull).toList();
    }

    private static Group groupOf(List<Group> groups, @Nullable Long areaId) {
        for (Group group : groups) {
            if (Objects.equals(group.areaId(), areaId)) {
                return group;
            }
        }
        throw new IllegalStateException("A listed document outside the groups asked for");
    }

    private static String documentCount(long count) {
        return count == 1 ? "1 document" : number(count) + " documents";
    }

    private static String number(long value) {
        return String.format(Locale.ENGLISH, "%,d", value);
    }
}
