package com.nforce.onehr.service.assignment;

import com.nforce.onehr.entity.WfhPolicy;
import com.nforce.onehr.repository.WfhPolicyRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.UUID;

/**
 * WFH-02: Work From Home policies as a target domain of the shared rule engine. This is all a new
 * domain adds: no rule storage, no matching, no re-evaluation of its own.
 */
@Component
@RequiredArgsConstructor
public class WfhPolicyAssignmentTarget implements AssignmentTargetResolver {

    private final WfhPolicyRepository policyRepository;

    @Override
    public String domain() {
        return AssignmentDomain.WFH_POLICY;
    }

    /** WFH rules are attendance rules: the same HR configuration permission as the WFH policy itself. */
    @Override
    public String permissionModule() {
        return "organization_shifts";
    }

    /** organization_shifts has no VIEW grant; who may see or change WFH assignment is CONFIGURE. */
    @Override
    public String permissionAction(String action) {
        return "CONFIGURE";
    }

    @Override
    public boolean isUsable(UUID targetId) {
        return policyRepository.existsById(targetId);
    }

    @Override
    public Optional<String> targetName(UUID targetId) {
        return policyRepository.findById(targetId).map(WfhPolicy::getName);
    }
}
