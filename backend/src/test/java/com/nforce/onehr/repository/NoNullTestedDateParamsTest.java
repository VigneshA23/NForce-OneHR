package com.nforce.onehr.repository;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AssignableTypeFilter;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * No repository query may test a date/time parameter for null ({@code :to IS NULL OR ...}). The Postgres driver
 * sends a date without a type, so Postgres rejects such a statement ("could not determine data type of parameter")
 * as soon as a real date is passed. That is how assigning a leave plan, a penalization policy or a WFH policy with
 * an end date failed with "An unexpected error occurred". The unit tests run on H2, which accepts the query, so
 * only a check like this catches it. Use a sentinel instead (see {@code AllocationRanges.OPEN_END}).
 */
class NoNullTestedDateParamsTest {

    private static final Set<Class<?>> DATE_TYPES = Set.of(LocalDate.class, LocalDateTime.class, Instant.class,
            OffsetDateTime.class, ZonedDateTime.class, java.util.Date.class);

    /**
     * Known offenders, reported but owned elsewhere. LOP reversal search: fails on Postgres with a month filter
     * (and, through its text {@code :status IS NULL}, without one). Remove the entry when it is fixed.
     */
    private static final Set<String> KNOWN = Set.of("LopReversalRequestRepository#search(month)");

    @Test
    void noQueryTestsADateParameterForNull() throws Exception {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false) {
            @Override
            protected boolean isCandidateComponent(AnnotatedBeanDefinition beanDefinition) {
                return beanDefinition.getMetadata().isInterface();
            }
        };
        scanner.addIncludeFilter(new AssignableTypeFilter(Repository.class));
        List<String> offenders = new ArrayList<>();
        for (var candidate : scanner.findCandidateComponents("com.nforce.onehr")) {
            Class<?> repo = Class.forName(candidate.getBeanClassName());
            for (Method m : repo.getDeclaredMethods()) {
                Query q = m.getAnnotation(Query.class);
                if (q == null) continue;
                for (Parameter p : m.getParameters()) {
                    Param name = p.getAnnotation(Param.class);
                    if (name == null || !DATE_TYPES.contains(p.getType())) continue;
                    Pattern nullTest = Pattern.compile(":" + Pattern.quote(name.value()) + "\\s+IS\\s+(NOT\\s+)?NULL",
                            Pattern.CASE_INSENSITIVE);
                    String id = repo.getSimpleName() + "#" + m.getName() + "(" + name.value() + ")";
                    if (nullTest.matcher(q.value()).find() && !KNOWN.contains(id)) offenders.add(id);
                }
            }
        }
        assertEquals(List.of(), offenders, "Queries testing a date parameter for null (fails on Postgres)");
    }

    @Test
    void overlapChecks_passARealEndDate_openEndedAsTheSentinel() {
        java.util.UUID emp = java.util.UUID.randomUUID();
        LocalDate from = LocalDate.of(2026, 12, 9), to = LocalDate.of(2026, 12, 31);
        var leave = org.mockito.Mockito.mock(LeavePlanAllocationRepository.class, org.mockito.Mockito.CALLS_REAL_METHODS);
        org.mockito.Mockito.doReturn(List.of()).when(leave).findOverlappingUntil(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        leave.findOverlapping(emp, from, null, null);
        leave.findOverlapping(emp, from, to, null);
        org.mockito.Mockito.verify(leave).findOverlappingUntil(emp, from, com.nforce.onehr.service.AllocationRanges.OPEN_END, null);
        org.mockito.Mockito.verify(leave).findOverlappingUntil(emp, from, to, null);

        var penalization = org.mockito.Mockito.mock(PenalizationPolicyAllocationRepository.class, org.mockito.Mockito.CALLS_REAL_METHODS);
        org.mockito.Mockito.doReturn(List.of()).when(penalization).findOverlappingUntil(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        penalization.findOverlapping(emp, from, null, null);
        org.mockito.Mockito.verify(penalization).findOverlappingUntil(emp, from, com.nforce.onehr.service.AllocationRanges.OPEN_END, null);

        var wfh = org.mockito.Mockito.mock(WfhPolicyAllocationRepository.class, org.mockito.Mockito.CALLS_REAL_METHODS);
        org.mockito.Mockito.doReturn(List.of()).when(wfh).findOverlappingUntil(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        wfh.findOverlapping(emp, from, null, null);
        org.mockito.Mockito.verify(wfh).findOverlappingUntil(emp, from, com.nforce.onehr.service.AllocationRanges.OPEN_END, null);
    }
}
