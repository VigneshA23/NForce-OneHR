package com.nforce.onehr.ai.navigation;

import com.nforce.onehr.ai.SeedAuthorities;
import com.nforce.onehr.ai.contract.PageReference;
import com.nforce.onehr.ai.contract.ShellRole;
import com.nforce.onehr.security.PermissionCatalogue;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Asserts the AI page registry still matches the real sidebar.
 *
 * <p>The sidebar is {@code frontend/src/lib/access.ts#visibleNavItems}: every page in
 * {@code nav.config.ts}, minus roadmap items and {@code masters}, whose route requirement in
 * permission-catalogue.yml the user's permissions meet. The per-role {@code NAV} lists are only a
 * fallback before permissions load; comparing against them once hid eight pages from Super Admins.
 * So this test takes the page keys from nav.config.ts, the requirements from the catalogue and each
 * role's grants from the migrations. Labels follow permissions too ({@code navLabel}) and are
 * checked where that function lives: {@code frontend/src/lib/ai/registryLabels.test.ts}.
 */
class PageRegistryParityTest {

    private static final Path NAV_CONFIG = Path.of("..", "frontend", "src", "lib", "nav.config.ts");

    /** {@code item('key', 'Label', Icon, phase)} - optionally followed by a locked flag. */
    private static final Pattern ITEM = Pattern.compile(
            "item\\(\\s*'([^']+)'\\s*,\\s*'([^']+)'\\s*,\\s*\\w+\\s*,\\s*(\\d)");

    private static PageRegistry registry;
    private static Map<ShellRole, Map<String, NavItem>> navByRole;

    private record NavItem(String key, String label, int phase) {}

    @BeforeAll
    static void setUp() throws IOException {
        registry = new PageRegistry();
        ReflectionTestUtils.invokeMethod(registry, "load");
        navByRole = parseNavConfig(Files.readString(NAV_CONFIG));
    }

    @Test
    void navConfigWasActuallyParsed() {
        // Guards against a vacuous pass: if the regex stopped matching, every comparison below
        // would trivially succeed against empty sets and prove nothing.
        assertThat(navByRole).hasSize(4);
        navByRole.forEach((role, items) -> assertThat(items)
                .as("no nav items parsed for %s - the nav.config.ts parser has broken", role)
                .isNotEmpty());
        assertThat(navByRole.get(ShellRole.EMPLOYEE)).containsKey("dashboard");
        assertThat(navByRole.get(ShellRole.SUPER_ADMIN)).containsKey("access");
    }

    @Test
    void everyPageInARolesSidebarHasARegistryEntryForThatRole() {
        Map<ShellRole, Set<String>> missing = new EnumMap<>(ShellRole.class);
        for (ShellRole role : ShellRole.values()) {
            Set<String> absent = new TreeSet<>(sidebar(role));
            absent.removeIf(key -> registry.find(key, role).isPresent());
            if (!absent.isEmpty()) missing.put(role, absent);
        }
        assertThat(missing)
                .as("These pages are in the role's sidebar but not in ai-knowledge/pages/registry.yaml for it.")
                .isEmpty();
    }

    @Test
    void everyRegistryEntryIsInThatRolesSidebarOrBehindAPermission() {
        Map<ShellRole, Set<String>> phantom = new EnumMap<>(ShellRole.class);
        for (ShellRole role : ShellRole.values()) {
            Set<String> extra = new TreeSet<>();
            for (PageReference ref : registry.forRole(role)) {
                // Placeholders are described but never offered; a gated page (HR Admin and payroll) is
                // withheld by PageRegistry#reachable until the permission is granted.
                if (isNonNavPage(ref.getPageId()) || ref.isPlaceholder() || !ref.getPermissions().isEmpty()) continue;
                if (!sidebar(role).contains(ref.getPageId())) extra.add(ref.getPageId());
            }
            if (!extra.isEmpty()) phantom.put(role, extra);
        }
        assertThat(phantom).as("The assistant would offer pages these roles do not have.").isEmpty();
    }

    @Test
    void placeholderFlagMatchesPhaseTwoInNavConfig() {
        Map<String, Integer> phases = allNavItems();
        for (String pageId : registry.allPageIds()) {
            if (isNonNavPage(pageId)) continue;
            assertThat(phases).as("registry page that nav.config.ts does not have").containsKey(pageId);
            for (ShellRole role : ShellRole.values()) {
                registry.find(pageId, role).ifPresent(ref -> assertThat(ref.isPlaceholder())
                        .as("placeholder flag of %s", pageId).isEqualTo(phases.get(pageId) > 1));
            }
        }
    }

    /** What {@code visibleNavItems} shows a holder of this role's seeded permissions. */
    private static Set<String> sidebar(ShellRole role) {
        Set<String> authorities = SeedAuthorities.ofRoles(role.name());
        Map<String, List<String>> requires = new TreeMap<>();
        PermissionCatalogue.loaded().routes().forEach(r -> requires.put(r.path().substring(1), r.requires()));

        Set<String> keys = new TreeSet<>();
        allNavItems().forEach((key, phase) -> {
            if (phase > 1 || key.equals("masters")) return;
            if (key.equals("governance")) { // Account Owners only, who are Super Admins
                if (role == ShellRole.SUPER_ADMIN) keys.add(key);
                return;
            }
            // Only who answers HR service requests on /requests needs a second entry for their own.
            if (key.equals("my-requests") && !authorities.contains("helpdesk:VIEW:ALL")) return;
            List<String> any = requires.get(key);
            if (any == null || any.stream().anyMatch(authorities::contains)) keys.add(key);
        });
        return keys;
    }

    private static Map<String, Integer> allNavItems() {
        Map<String, Integer> phases = new TreeMap<>();
        navByRole.values().forEach(items -> items.values().forEach(i -> phases.put(i.key(), i.phase())));
        return phases;
    }

    @Test
    void routesFollowTheNavConfigConvention() {
        // nav.config.ts derives every nav path as `/${key}`. Encoding that here means a registry
        // route typo cannot quietly point the docs at a path the sidebar never produces.
        for (ShellRole role : ShellRole.values()) {
            for (PageReference ref : registry.forRole(role)) {
                if (isNonNavPage(ref.getPageId())) continue;
                assertThat(ref.getRoute())
                        .as("route for %s", ref.getPageId())
                        .isEqualTo("/" + ref.getPageId());
            }
        }
    }


    @Test
    void pagePermissionsMatchTheSidebarRequirements() throws IOException {
        // The registry's per-page `permissions` decide which gated pages a caller's sidebar shows
        // (PageRegistry#reachable). They mirror the route requirements in permission-catalogue.yml, which the
        // frontend sidebar and route guard now read (GET /api/me/access-catalogue); drift would offer a page
        // the sidebar hides, or hide one it shows. Only single-segment routes are sidebar pages.
        Map<String, Set<String>> frontend = new TreeMap<>();
        for (var route : PermissionCatalogue.loaded().routes()) {
            String key = route.path().substring(1);
            if (!key.contains("/") && !key.equals("masters")) frontend.put(key, new TreeSet<>(route.requires()));
        }
        assertThat(frontend).as("catalogue routes").containsKey("approvals").hasSizeGreaterThan(10);
        assertThat(frontend.get("approvals")).hasSize(8);

        Map<String, Set<String>> registered = new TreeMap<>();
        for (ShellRole role : ShellRole.values()) {
            for (PageReference ref : registry.forRole(role)) {
                if (!ref.getPermissions().isEmpty()) registered.put(ref.getPageId(), new TreeSet<>(ref.getPermissions()));
            }
        }
        assertThat(registered).isEqualTo(frontend);
    }

    private static final Set<String> NON_NAV_PAGES = Set.of(
            "profile", "notifications",
            // My Team's own tabs/report categories (ONEHR - My Team AI access): reached via
            // ?tab=/?category= on the one my-team nav item, never a sidebar entry of their own -
            // see MyTeamDataProviders and frontend/src/lib/ai/pageTargets.ts's matching entries.
            "my-team-efforts", "my-team-negligence", "my-team-penalties", "my-team-assignments",
            "my-team-reports", "my-team-reports-attendance", "my-team-reports-punctuality",
            "my-team-reports-negligence", "my-team-reports-requests");

    private boolean isNonNavPage(String pageId) {
        return NON_NAV_PAGES.contains(pageId);
    }

    /** Extracts {@code NAV} from nav.config.ts as role to (key to item). */
    private static Map<ShellRole, Map<String, NavItem>> parseNavConfig(String source) {
        // Isolate the NAV object literal so NAV_HIERARCHY, which also mentions these keys but
        // grants nothing, cannot contribute entries.
        int navStart = source.indexOf("export const NAV");
        int navEnd = source.indexOf("// ---", navStart);
        String nav = source.substring(navStart, navEnd > 0 ? navEnd : source.length());

        Map<ShellRole, String> blocks = new EnumMap<>(ShellRole.class);
        blocks.put(ShellRole.EMPLOYEE, sliceRole(nav, "Employee:"));
        blocks.put(ShellRole.MANAGER, sliceRole(nav, "Manager:"));
        blocks.put(ShellRole.HR_ADMIN, sliceRole(nav, "'HR Admin':"));
        blocks.put(ShellRole.SUPER_ADMIN, sliceRole(nav, "'Super Admin':"));

        Map<ShellRole, Map<String, NavItem>> parsed = new EnumMap<>(ShellRole.class);
        blocks.forEach((role, block) -> {
            Map<String, NavItem> items = new LinkedHashMap<>();
            Matcher m = ITEM.matcher(block);
            while (m.find()) {
                items.put(m.group(1), new NavItem(m.group(1), m.group(2), Integer.parseInt(m.group(3))));
            }
            parsed.put(role, items);
        });
        return parsed;
    }

    /** The text of one role's array, from its key up to the closing bracket of that array. */
    private static String sliceRole(String nav, String roleKey) {
        int start = nav.indexOf(roleKey);
        if (start < 0) throw new IllegalStateException("Role key not found in nav.config.ts: " + roleKey);
        int open = nav.indexOf('[', start);
        int close = nav.indexOf(']', open);
        return nav.substring(open, close);
    }
}
