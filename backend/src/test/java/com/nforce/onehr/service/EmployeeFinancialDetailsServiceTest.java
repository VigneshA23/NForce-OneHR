package com.nforce.onehr.service;

import com.nforce.onehr.dto.payroll.EmployeeFinancialDetailsResponse;
import com.nforce.onehr.dto.payroll.UpdateEmployeeFinancialDetailsRequest;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class EmployeeFinancialDetailsServiceTest {

    @Mock private EmployeeRepository employeeRepository;
    @Mock private UserRepository userRepository;
    @Mock private AuditService auditService;
    @Mock private AuditSnapshotSerializer auditSnapshot;

    @InjectMocks private EmployeeFinancialDetailsService service;

    private final UUID employeeId = UUID.randomUUID();
    private final UUID actorId = UUID.randomUUID();
    private final String actorEmail = "hr.admin@test.com";

    @BeforeEach
    void setUp() {
        lenient().when(auditSnapshot.toJson(any())).thenReturn("{}");
        lenient().when(employeeRepository.save(any(Employee.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    private Employee employee() {
        Employee e = new Employee();
        e.setUserId(employeeId);
        e.setEmployeeCode("NF-001");
        e.setFullName("Asha Rao");
        return e;
    }

    @Test
    void get_unknownEmployee_throwsNoSuchElement() {
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.empty());

        assertThrows(NoSuchElementException.class, () -> service.get(employeeId, actorEmail));
        verifyNoInteractions(auditService);
    }

    // AC2 — an unmasked view on Employee Finances → Bank & Statutory is a sensitive-data view: who, whose, which fields.
    @Test
    void get_recordsSensitiveView_withFieldNamesOnly() {
        Employee e = employee();
        e.setBankAccountNumber("000111222333");
        e.setBankIfsc("HDFC0001234");
        e.setPanNumber("ABCDE1234F");
        e.setUanNumber("100200300400");
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(e));
        when(userRepository.findByEmail(actorEmail)).thenReturn(Optional.of(User.builder().id(actorId).email(actorEmail).build()));
        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<java.util.Map<String, Object>> json = org.mockito.ArgumentCaptor.forClass(java.util.Map.class);

        EmployeeFinancialDetailsResponse resp = service.get(employeeId, actorEmail);

        assertEquals("000111222333", resp.getBankAccountNumber()); // the admin screen still gets the real value
        verify(auditService).log(eq(actorId), eq("USER_SENSITIVE_DATA_VIEWED"), eq(employeeId), isNull(), eq("{}"));
        verify(auditSnapshot).toJson(json.capture());
        assertEquals(List.of("bankAccountNumber", "bankIfsc", "panNumber", "uanNumber"), json.getValue().get("fields"));
        assertEquals("Employee Finances", json.getValue().get("source"));
        assertFalse(json.getValue().toString().contains("000111222333"));
        assertFalse(json.getValue().toString().contains("ABCDE1234F"));
    }

    @Test
    void get_nothingSensitiveOnRecord_writesNoEntry() {
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(employee()));

        service.get(employeeId, actorEmail);

        verifyNoInteractions(auditService);
    }

    // The bulk report: one entry per employee whose data is in it, written in one batch.
    @Test
    void listAll_recordsOneViewPerEmployeeWithSensitiveData() {
        Employee withPan = employee();
        withPan.setPanNumber("ABCDE1234F");
        Employee empty = new Employee();
        empty.setUserId(UUID.randomUUID());
        Employee withBank = new Employee();
        withBank.setUserId(UUID.randomUUID());
        withBank.setBankAccountNumber("999888777");
        when(employeeRepository.findAll()).thenReturn(List.of(withPan, empty, withBank));
        when(userRepository.findByEmail(actorEmail)).thenReturn(Optional.of(User.builder().id(actorId).email(actorEmail).build()));
        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<List<AuditService.Target>> targets = org.mockito.ArgumentCaptor.forClass(List.class);

        assertEquals(3, service.listAll(actorEmail).size());

        verify(auditService).logAll(eq(actorId), eq("USER_SENSITIVE_DATA_VIEWED"), targets.capture());
        assertEquals(List.of(withPan.getUserId(), withBank.getUserId()), targets.getValue().stream().map(AuditService.Target::targetId).toList());
        verify(auditService, never()).log(any(), any(), any(), any(), any());
    }

    @Test
    void update_setsOnlyProvidedFields() {
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(employee()));
        when(userRepository.findByEmail(actorEmail)).thenReturn(Optional.of(User.builder().id(actorId).email(actorEmail).build()));

        UpdateEmployeeFinancialDetailsRequest req = new UpdateEmployeeFinancialDetailsRequest();
        req.setPanNumber(" abcde1234f ");
        req.setUanNumber("100200300400");

        EmployeeFinancialDetailsResponse resp = service.update(employeeId, req, actorEmail);

        assertEquals("ABCDE1234F", resp.getPanNumber());
        assertEquals("100200300400", resp.getUanNumber());
        assertNull(resp.getEsiNumber());
        assertEquals("NF-001", resp.getEmployeeCode());
        verify(auditService).log(eq(actorId), eq("EMPLOYEE_FINANCIAL_DETAILS_UPDATED"), eq(employeeId), any(), any());
    }

    @Test
    void update_unknownEmployee_throwsNoSuchElement_andNeverLogs() {
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.empty());

        assertThrows(NoSuchElementException.class, () -> service.update(employeeId, new UpdateEmployeeFinancialDetailsRequest(), actorEmail));
        verifyNoInteractions(auditService);
    }

    @Test
    void listAll_returnsEveryEmployeeFromTheRepository() {
        Employee other = new Employee();
        other.setUserId(UUID.randomUUID());
        other.setEmployeeCode("NF-002");
        other.setFullName("Ravi Kumar");
        when(employeeRepository.findAll()).thenReturn(List.of(employee(), other));

        List<EmployeeFinancialDetailsResponse> result = service.listAll(actorEmail);

        assertEquals(2, result.size());
        assertEquals("NF-001", result.get(0).getEmployeeCode());
        assertEquals("NF-002", result.get(1).getEmployeeCode());
    }

    @Test
    void update_rejectsBadIfsc_andNeverLogs() {
        for (String bad : new String[]{"HDFC1234567", "HDFC012345", "HDFC01234567"}) { // 5th char not 0 / 10 chars / 12 chars
            UpdateEmployeeFinancialDetailsRequest req = new UpdateEmployeeFinancialDetailsRequest();
            req.setBankIfsc(bad);
            assertThrows(IllegalArgumentException.class, () -> service.update(employeeId, req, actorEmail));
        }
        verifyNoInteractions(auditService);
    }

    @Test
    void update_acceptsValidIfsc_uppercased() {
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(employee()));
        when(userRepository.findByEmail(actorEmail)).thenReturn(Optional.of(User.builder().id(actorId).email(actorEmail).build()));
        UpdateEmployeeFinancialDetailsRequest req = new UpdateEmployeeFinancialDetailsRequest();
        req.setBankIfsc("hdfc0001234");

        assertEquals("HDFC0001234", service.update(employeeId, req, actorEmail).getBankIfsc());
    }

    @Test
    void listMissingBank_returnsOnlyIncomplete() {
        Employee complete = new Employee();
        complete.setUserId(UUID.randomUUID());
        complete.setBankAccountNumber("123456789");
        complete.setBankName("HDFC Bank");
        complete.setBankIfsc("HDFC0001234");
        when(employeeRepository.findAll()).thenReturn(List.of(employee(), complete));

        List<com.nforce.onehr.dto.payroll.MissingBankDetailsEntry> result = service.listMissingBank();

        assertEquals(1, result.size());
        assertEquals("NF-001", result.get(0).employeeCode());
        assertEquals(List.of("bankAccountNumber", "bankName", "bankIfsc"), result.get(0).missingFields());
    }

    // The list used to return the full record: account, PAN and UAN of anyone missing just one bank field.
    @Test
    void listMissingBank_carriesNoSensitiveValues_andIsNotAudited() {
        Employee partial = employee();
        partial.setBankAccountNumber("000111222333");
        partial.setPanNumber("ABCDE1234F");
        partial.setUanNumber("100200300400");
        when(employeeRepository.findAll()).thenReturn(List.of(partial));

        List<com.nforce.onehr.dto.payroll.MissingBankDetailsEntry> result = service.listMissingBank();

        assertEquals(List.of("bankName", "bankIfsc"), result.get(0).missingFields());
        String shown = result.toString();
        assertFalse(shown.contains("000111222333"));
        assertFalse(shown.contains("ABCDE1234F"));
        assertFalse(shown.contains("100200300400"));
        verifyNoInteractions(auditService);
    }

    @Test
    void update_leavesFieldsUntouchedWhenRequestOmitsThem() {
        Employee existing = employee();
        existing.setBankName("HDFC Bank");
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(existing));
        when(userRepository.findByEmail(actorEmail)).thenReturn(Optional.of(User.builder().id(actorId).email(actorEmail).build()));

        UpdateEmployeeFinancialDetailsRequest req = new UpdateEmployeeFinancialDetailsRequest();
        req.setPanNumber("ABCDE1234F");

        EmployeeFinancialDetailsResponse resp = service.update(employeeId, req, actorEmail);

        assertEquals("HDFC Bank", resp.getBankName());
        assertEquals("ABCDE1234F", resp.getPanNumber());
    }

    // The bulk import sends only the columns in the file: a switch that is not sent is not a "No".
    @Test
    void update_leavesThePfAndEsiSwitchesAlone_unlessTheyAreSent() {
        Employee existing = employee();
        existing.setPfEnabled(true);
        existing.setEsiEnabled(true);
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(existing));
        when(userRepository.findByEmail(actorEmail)).thenReturn(Optional.of(User.builder().id(actorId).email(actorEmail).build()));

        UpdateEmployeeFinancialDetailsRequest bankOnly = new UpdateEmployeeFinancialDetailsRequest();
        bankOnly.setBankName("HDFC Bank");
        EmployeeFinancialDetailsResponse resp = service.update(employeeId, bankOnly, actorEmail);
        assertTrue(resp.isPfEnabled());
        assertTrue(resp.isEsiEnabled());

        UpdateEmployeeFinancialDetailsRequest off = new UpdateEmployeeFinancialDetailsRequest();
        off.setPfEnabled(false);
        resp = service.update(employeeId, off, actorEmail);
        assertFalse(resp.isPfEnabled()); // an explicit No still switches it off ...
        assertTrue(resp.isEsiEnabled()); // ... and only that one
    }

    @Test
    void update_setsNewStatutoryFinanceFields() {
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(employee()));
        when(userRepository.findByEmail(actorEmail)).thenReturn(Optional.of(User.builder().id(actorId).email(actorEmail).build()));

        UpdateEmployeeFinancialDetailsRequest req = new UpdateEmployeeFinancialDetailsRequest();
        req.setAccountHolderName("Asha Rao");
        req.setPfEnabled(true);
        req.setPfNumber("PF123456");
        req.setNameAsPerPf("Asha S Rao");
        req.setEsiEnabled(true);
        req.setProfessionalTaxNumber("PT987654");

        EmployeeFinancialDetailsResponse resp = service.update(employeeId, req, actorEmail);

        assertEquals("Asha Rao", resp.getAccountHolderName());
        assertTrue(resp.isPfEnabled());
        assertEquals("PF123456", resp.getPfNumber());
        assertEquals("Asha S Rao", resp.getNameAsPerPf());
        assertTrue(resp.isEsiEnabled());
        assertEquals("PT987654", resp.getProfessionalTaxNumber());
    }

    @Test
    void update_auditSnapshotMasksPanAndBankAccountNumber() {
        Employee existing = employee();
        existing.setPanNumber("OLDPAN1234");
        existing.setBankAccountNumber("000111222333");
        when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(existing));
        when(userRepository.findByEmail(actorEmail)).thenReturn(Optional.of(User.builder().id(actorId).email(actorEmail).build()));

        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<java.util.Map<String, Object>> captor = org.mockito.ArgumentCaptor.forClass(java.util.Map.class);

        service.update(employeeId, new UpdateEmployeeFinancialDetailsRequest(), actorEmail);

        verify(auditSnapshot, times(2)).toJson(captor.capture());
        java.util.Map<String, Object> before = captor.getAllValues().get(0);
        assertEquals("XXXX-1234", before.get("panNumber"));
        assertEquals("XXXX-2333", before.get("bankAccountNumber"));
    }
}
