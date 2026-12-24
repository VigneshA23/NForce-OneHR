package com.nforce.onehr.service;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** Every notification type the app sends has a category of its own; nothing lands in "General" by accident. */
class NotificationCategoriesTest {

    @Test
    void everyTypeSentInTheCodeHasACategory() throws Exception {
        Pattern sent = Pattern.compile("notificationService\\s*\\.\\s*send\\(\\s*[^;\"]*?,\\s*\"([A-Z][A-Z0-9_]+)\"");
        Set<String> uncategorised = new TreeSet<>();
        int found = 0;
        try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                Matcher m = sent.matcher(Files.readString(file, StandardCharsets.UTF_8));
                while (m.find()) {
                    found++;
                    if (NotificationCategories.GENERAL.equals(NotificationCategories.of(m.group(1)))) uncategorised.add(m.group(1));
                }
            }
        }
        assertThat(found).isGreaterThan(30);
        assertThat(uncategorised).isEmpty();
    }

    @Test
    void everyTypeWithAPriorityHasACategory() {
        @SuppressWarnings("unchecked")
        Map<String, String> priorities = (Map<String, String>) ReflectionTestUtils.getField(NotificationService.class, "PRIORITY_BY_TYPE");
        assertThat(priorities.keySet()).allSatisfy(t -> assertThat(NotificationCategories.of(t)).isNotEqualTo(NotificationCategories.GENERAL));
    }

    @Test
    void anUnknownTypeIsGeneral() {
        assertThat(NotificationCategories.of("SOMETHING_NEW")).isEqualTo(NotificationCategories.GENERAL);
        assertThat(NotificationCategories.of(null)).isEqualTo(NotificationCategories.GENERAL);
    }
}
