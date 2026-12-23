package com.nforce.onehr.security;

import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.service.ExitAccessService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.LocalDateTime;

/**
 * US-E13: once an employee has exited they may reach only payslips, tax forms and their exit documents - every other
 * API answers 403 - and not at all after the ex-employee access window closes. Registered in {@code SecurityConfig}
 * right after the JWT filter (not a bean, so the servlet container does not also run it outside the security chain).
 */
public class ExEmployeeAccessFilter extends OncePerRequestFilter {

    private static final String SESSION_REASON_HEADER = "X-Session-Reason";

    private final EmployeeRepository employeeRepository;
    private final ExitAccessService accessService;

    public ExEmployeeAccessFilter(EmployeeRepository employeeRepository, ExitAccessService accessService) {
        this.employeeRepository = employeeRepository;
        this.accessService = accessService;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof AppUserPrincipal principal) {
            LocalDateTime exitedAt = employeeRepository.findExitedAt(principal.getUserId());
            if (exitedAt != null) {
                if (accessService.accessExpired(exitedAt)) {
                    response.setHeader(SESSION_REASON_HEADER, "EX_EMPLOYEE_ACCESS_EXPIRED");
                    response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                    return;
                }
                if (!ExitAccessService.allowedForExEmployee(request.getMethod(), request.getRequestURI())) {
                    response.setHeader(SESSION_REASON_HEADER, "EX_EMPLOYEE_RESTRICTED");
                    response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                    return;
                }
            }
        }
        chain.doFilter(request, response);
    }
}
