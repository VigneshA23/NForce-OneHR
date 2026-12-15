package com.nforce.onehr.service.revert;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.stereotype.Component;

/**
 * {@code @PreAuthorize} gate for /api/reverts: {@code @revertAccess.allows(authentication, #module)}. The
 * authorities are recomputed per request with Account Owner fences applied, so a Super Admin without an
 * exemption from the HR_REVERSALS fence is refused here. {@link RevertService} checks again.
 */
@Component("revertAccess")
public class RevertAccess {

    public static final String AUDIT_SECURITY_VIEW = "audit_security:VIEW:ALL";

    public boolean allows(Authentication authentication, String module) {
        return module != null && RevertService.MODULES.contains(module)
                && has(authentication, RevertService.authority(module));
    }

    /** The organisation-wide revert history: audit viewers and anyone who can revert something. */
    public boolean canViewHistory(Authentication authentication) {
        if (has(authentication, AUDIT_SECURITY_VIEW)) return true;
        for (String m : RevertService.MODULES) if (has(authentication, RevertService.authority(m))) return true;
        return false;
    }

    private static boolean has(Authentication authentication, String authority) {
        if (authentication == null || !authentication.isAuthenticated()) return false;
        for (GrantedAuthority a : authentication.getAuthorities()) if (authority.equals(a.getAuthority())) return true;
        return false;
    }
}
