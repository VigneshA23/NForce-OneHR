package com.nforce.onehr.security;

import com.nforce.onehr.entity.Role;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.UserRepository;
import com.nforce.onehr.service.AccountOwnerService;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** The first Account Owner comes only from the server environment, only into an empty seat, only for a Super Admin. */
class AccountOwnerBootstrapRunnerTest {

    private final UserRepository users = mock(UserRepository.class);
    private final AccountOwnerService owners = mock(AccountOwnerService.class);
    private final AccountOwnerBootstrapRunner runner = new AccountOwnerBootstrapRunner(users, owners);

    private User user(String email, boolean active, String... roles) {
        Set<Role> rs = new HashSet<>();
        for (String r : roles) rs.add(Role.builder().code(r).build());
        User u = User.builder().id(UUID.randomUUID()).email(email).active(active).roles(rs).build();
        when(users.findByEmail(email)).thenReturn(Optional.of(u));
        return u;
    }

    private void configure(String email) {
        ReflectionTestUtils.setField(runner, "bootstrapEmail", email);
    }

    @Test
    void unset_doesNothing() {
        configure("");
        assertFalse(runner.bootstrap());
        verifyNoInteractions(owners);
    }

    @Test
    void anOwnerAlreadyExists_doesNothing() {
        configure("sa@x.com");
        user("sa@x.com", true, "SUPER_ADMIN");
        when(owners.ownersConfigured()).thenReturn(true);
        assertFalse(runner.bootstrap());
        verify(owners, never()).bootstrap(any());
    }

    @Test
    void notASuperAdmin_orInactive_doesNothing() {
        configure("hr@x.com");
        user("hr@x.com", true, "HR_ADMIN");
        assertFalse(runner.bootstrap());
        configure("gone@x.com");
        user("gone@x.com", false, "SUPER_ADMIN");
        assertFalse(runner.bootstrap());
        verify(owners, never()).bootstrap(any());
    }

    @Test
    void anActiveSuperAdmin_becomesTheFirstOwner() {
        configure("sa@x.com");
        User sa = user("sa@x.com", true, "SUPER_ADMIN");
        when(owners.bootstrap(sa)).thenReturn(true);
        assertTrue(runner.bootstrap());
        verify(owners).bootstrap(sa);
    }
}
