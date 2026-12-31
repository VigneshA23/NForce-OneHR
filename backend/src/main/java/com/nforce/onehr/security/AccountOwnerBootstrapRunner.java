package com.nforce.onehr.security;

import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.UserRepository;
import com.nforce.onehr.service.AccountOwnerService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * Sets the organisation's FIRST Account Owner (V346). There is deliberately no HTTP path for this: a Super
 * Admin can never promote themselves. Start the application once with
 * {@code ONEHR_BOOTSTRAP_ACCOUNT_OWNER_EMAIL=<an active Super Admin's email>}; when, and only when, there is NO
 * active Account Owner, that user becomes owner (slot 1) and a GOVERNANCE_OWNER_BOOTSTRAPPED event is written.
 * With any owner present it does nothing, so leaving the variable set is harmless (it is not a backdoor:
 * using it needs control of the server's environment, and it only fills an empty seat). Remove it afterwards
 * all the same. Disabled (empty) by default.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class AccountOwnerBootstrapRunner implements ApplicationRunner {

    private final UserRepository userRepository;
    private final AccountOwnerService accountOwnerService;

    @Value("${app.governance.bootstrap-owner-email:}")
    private String bootstrapEmail;

    @Override
    public void run(ApplicationArguments args) {
        bootstrap();
    }

    /** @return true when an owner was created. Package-visible so tests call it directly. */
    boolean bootstrap() {
        if (bootstrapEmail == null || bootstrapEmail.isBlank()) return false;
        if (accountOwnerService.ownersConfigured()) {
            log.info("Account Owner bootstrap requested but an Account Owner exists, nothing to do. Remove ONEHR_BOOTSTRAP_ACCOUNT_OWNER_EMAIL.");
            return false;
        }
        User user = userRepository.findByEmail(bootstrapEmail.trim()).orElse(null);
        if (user == null || !user.isActive() || user.getDeletedAt() != null) {
            log.error("Account Owner bootstrap: {} is not an active user; no Account Owner was set.", bootstrapEmail);
            return false;
        }
        // The first owner must already be a Super Admin, so bootstrapping can't hand the boundary to an
        // arbitrary account.
        if (!GovernanceFenceService.holdsSuperAdmin(user.getRoles())) {
            log.error("Account Owner bootstrap: {} is not a Super Admin; no Account Owner was set.", bootstrapEmail);
            return false;
        }
        boolean created = accountOwnerService.bootstrap(user);
        if (created) log.warn("Account Owner bootstrap: {} is now the Account Owner. Remove ONEHR_BOOTSTRAP_ACCOUNT_OWNER_EMAIL now.", user.getEmail());
        return created;
    }
}
