package com.nforce.onehr.service;

import com.nforce.onehr.entity.SalaryComponent;
import com.nforce.onehr.entity.SalaryComponentType;
import com.nforce.onehr.repository.PayslipLineItemRepository;
import com.nforce.onehr.repository.SalaryComponentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * TX-02 - the amounts on a run paid outside the annual salary (ad-hoc earnings, bonuses and any component flagged "paid outside the
 * annual salary"), per employee and component. The Pay Register and the cost report show them as their own columns.
 */
@Service
@RequiredArgsConstructor
public class OutsideAnnualPayService {

    private final PayslipLineItemRepository lineItemRepository;
    private final SalaryComponentRepository componentRepository;

    /** employee id -> component name -> amount, for payments outside the annual salary on the run. */
    @Transactional(readOnly = true)
    public Map<UUID, Map<String, BigDecimal>> byEmployee(UUID runId) {
        Map<UUID, SalaryComponent> catalog = componentRepository.findAll().stream().collect(Collectors.toMap(SalaryComponent::getId, Function.identity()));
        Map<UUID, Map<String, BigDecimal>> out = new HashMap<>();
        for (Object[] row : lineItemRepository.findRowsByPayrollRunId(runId)) {
            String type = (String) row[3];
            SalaryComponent c = row[1] == null ? null : catalog.get((UUID) row[1]);
            if (!isOutside(type, c)) continue;
            out.computeIfAbsent((UUID) row[0], k -> new HashMap<>()).merge((String) row[2], (BigDecimal) row[4], BigDecimal::add);
        }
        return out;
    }

    static boolean isOutside(String lineType, SalaryComponent c) {
        return SalaryComponentType.AD_HOC_EARNING.equals(lineType) || (c != null && c.isPaidOutsideAnnual()
                && (SalaryComponentType.EARNING.equals(lineType) || SalaryComponentType.REIMBURSEMENT.equals(lineType)));
    }
}
