package com.nforce.onehr.ai.knowledge;

import com.nforce.onehr.ai.contract.AudienceBucket;
import com.nforce.onehr.ai.contract.KnowledgeDocument;
import com.nforce.onehr.ai.contract.PageReference;
import com.nforce.onehr.ai.contract.ShellRole;
import com.nforce.onehr.ai.navigation.PageRegistry;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Checks the authored knowledge the way a re-index would, but in the ordinary build and for free.
 *
 * <p>Until December 2026 nothing did: a page could ship with no knowledge at all, and the assistant had
 * been answering from three-month-old descriptions of modules that had since been rebuilt.
 */
class KnowledgeBaseIntegrityTest {

    private static final Map<ShellRole, Set<AudienceBucket>> BUCKETS = Map.of(
            ShellRole.EMPLOYEE, Set.of(AudienceBucket.EMPLOYEE),
            ShellRole.MANAGER, Set.of(AudienceBucket.EMPLOYEE, AudienceBucket.MANAGER),
            ShellRole.HR_ADMIN, Set.of(AudienceBucket.EMPLOYEE, AudienceBucket.HR),
            ShellRole.SUPER_ADMIN, Set.of(AudienceBucket.EMPLOYEE, AudienceBucket.ADMIN));

    /** In HR Admin's registry list, but Super Admin only until the permission is granted (V275, V306). */
    private static final Set<String> NOT_HR_BY_DEFAULT = Set.of("payroll-runs", "payroll-setup",
            "statutory-compliance", "payroll-reports", "payroll-lop-reversal", "finances");

    /** Permission strings, endpoints, class names, ticket ids: never something to say to a user. */
    private static final Pattern INTERNALS = Pattern.compile(
            "\\b[a-z_]+:[A-Z]+:(?:OWN|TEAM|ALL)\\b|/api/\\S+|\\b\\w+(?:Service|Controller|Repository)\\b|ONEHR-\\d+");

    private static PageRegistry registry;
    private static List<KnowledgeDocument> documents;

    @BeforeAll
    static void load() {
        registry = new PageRegistry();
        ReflectionTestUtils.invokeMethod(registry, "load");
        documents = new YamlKnowledgeSource().load();
    }

    @Test
    @DisplayName("the whole base passes the validation a re-index runs")
    void passesReindexValidation() {
        assertThat(documents).hasSizeGreaterThan(100);
        new KnowledgeSchemaValidator(registry).validate(documents);
    }

    @Test
    @DisplayName("no unit is long enough to be split, which would part its steps from its rules")
    void noUnitIsSplit() {
        KnowledgeChunker chunker = new KnowledgeChunker();
        assertThat(documents.stream().filter(d -> chunker.chunk(d).size() > 1).map(KnowledgeDocument::getKnowledgeId))
                .as("split these by hand into two properly-titled units").isEmpty();
    }

    @Test
    @DisplayName("every shipped page is explained to every role that has it in the sidebar")
    void everyShippedPageIsExplained() {
        List<String> missing = new ArrayList<>();
        for (ShellRole role : ShellRole.values()) {
            for (PageReference page : registry.forRole(role)) {
                // A placeholder has nothing to explain; a ?tab= page is part of the page it belongs to.
                if (page.isPlaceholder() || page.getRoute().contains("?")) continue;
                if (role == ShellRole.HR_ADMIN && NOT_HR_BY_DEFAULT.contains(page.getPageId())) continue;
                boolean explained = documents.stream()
                        .filter(d -> page.getPageId().equals(d.getPageId()))
                        .filter(d -> !d.getKnowledgeId().startsWith("data."))
                        .anyMatch(d -> d.getAudiences().stream().anyMatch(BUCKETS.get(role)::contains));
                if (!explained) missing.add(role + "/" + page.getPageId());
            }
        }
        assertThat(missing)
                .as("a new page needs a knowledge unit with its pageId and that role's audience; "
                        + "see docs/ai-assistant/knowledge-authoring.md")
                .isEmpty();
    }

    @Test
    @DisplayName("no body mentions internals the assistant must never disclose")
    void noInternalsInBodies() {
        List<String> leaks = new ArrayList<>();
        for (KnowledgeDocument d : documents) {
            Matcher m = INTERNALS.matcher(d.getBody());
            while (m.find()) leaks.add(d.getKnowledgeId() + ": " + m.group());
        }
        assertThat(leaks).isEmpty();
    }
}
