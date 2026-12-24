package com.nforce.onehr.repository;

import com.nforce.onehr.entity.Notification;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.jpa.domain.Specification;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** The Notifications page filters. Always scoped to one user; an absent filter adds no condition. */
public final class NotificationSpecifications {

    private static final char ESCAPE = '\\';

    private NotificationSpecifications() { }

    public static Specification<Notification> ofUser(UUID userId) {
        return (root, query, cb) -> cb.equal(root.get("userId"), userId);
    }

    public static Specification<Notification> read(boolean read) {
        return (root, query, cb) -> cb.equal(root.get("read"), read);
    }

    public static Specification<Notification> priority(String priority) {
        return (root, query, cb) -> cb.equal(root.get("priority"), priority);
    }

    public static Specification<Notification> textContains(String text) {
        String like = "%" + escape(text.toLowerCase(Locale.ROOT)) + "%";
        return (root, query, cb) -> cb.or(
                cb.like(cb.lower(root.get("title")), like, ESCAPE),
                cb.like(cb.lower(root.get("message")), like, ESCAPE));
    }

    public static Specification<Notification> typeStartsWithAny(List<String> prefixes) {
        return (root, query, cb) -> cb.or(prefixes.stream()
                .map(p -> cb.like(root.<String>get("type"), escape(p) + "%", ESCAPE)).toArray(Predicate[]::new));
    }

    private static String escape(String s) {
        return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
