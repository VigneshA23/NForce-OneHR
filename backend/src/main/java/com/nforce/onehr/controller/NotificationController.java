package com.nforce.onehr.controller;

import com.nforce.onehr.dto.NotificationDto;
import com.nforce.onehr.dto.NotificationPreferencesDto;
import com.nforce.onehr.repository.UserRepository;
import com.nforce.onehr.service.NotificationPreferenceService;
import com.nforce.onehr.service.NotificationService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/notifications")
@RequiredArgsConstructor
public class NotificationController {

    private final NotificationService notificationService;
    private final NotificationPreferenceService preferenceService;
    private final UserRepository userRepository;

    @GetMapping
    public ResponseEntity<Page<NotificationDto>> list(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String priority,
            @RequestParam(required = false) Boolean read,
            @RequestParam(defaultValue = "false") boolean oldestFirst,
            Authentication auth) {
        UUID userId = resolveUserId(auth.getName());
        return ResponseEntity.ok(notificationService.search(userId, search, category, priority, read, oldestFirst, page, size));
    }

    /** The caller's own notification switches (User preferences). */
    @GetMapping("/preferences")
    public ResponseEntity<NotificationPreferencesDto> preferences(Authentication auth) {
        return ResponseEntity.ok(preferenceService.get(resolveUserId(auth.getName())));
    }

    @PutMapping("/preferences")
    public ResponseEntity<NotificationPreferencesDto> savePreferences(@Valid @RequestBody NotificationPreferencesDto req, Authentication auth) {
        NotificationPreferencesDto saved = preferenceService.save(resolveUserId(auth.getName()), req);
        preferenceService.refresh();
        return ResponseEntity.ok(saved);
    }

    @GetMapping("/unread")
    public ResponseEntity<Page<NotificationDto>> unread(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            Authentication auth) {
        UUID userId = resolveUserId(auth.getName());
        return ResponseEntity.ok(notificationService.getUnreadNotifications(userId, page, size));
    }

    @GetMapping("/unread-count")
    public ResponseEntity<Map<String, Long>> unreadCount(Authentication auth) {
        UUID userId = resolveUserId(auth.getName());
        return ResponseEntity.ok(Map.of("count", notificationService.getUnreadCount(userId)));
    }

    @PatchMapping("/{id}/read")
    public ResponseEntity<Void> markRead(@PathVariable Long id, Authentication auth) {
        UUID userId = resolveUserId(auth.getName());
        notificationService.markRead(id, userId);
        return ResponseEntity.noContent().build();
    }

    @PatchMapping("/read-all")
    public ResponseEntity<Void> markAllRead(Authentication auth) {
        UUID userId = resolveUserId(auth.getName());
        notificationService.markAllRead(userId);
        return ResponseEntity.noContent().build();
    }

    private UUID resolveUserId(String email) {
        return userRepository.findByEmail(email)
                .orElseThrow(() -> new IllegalStateException("User not found"))
                .getId();
    }
}
