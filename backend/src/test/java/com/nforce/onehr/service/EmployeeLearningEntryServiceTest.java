package com.nforce.onehr.service;

import com.nforce.onehr.dto.learning.EmployeeLearningEntryRequest;
import com.nforce.onehr.entity.EmployeeLearningEntry;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.EmployeeLearningEntryRepository;
import com.nforce.onehr.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class EmployeeLearningEntryServiceTest {

    @Mock private EmployeeLearningEntryRepository repository;
    @Mock private UserRepository userRepository;
    @InjectMocks private EmployeeLearningEntryService service;

    private EmployeeLearningEntry entry;

    @BeforeEach
    void setUp() {
        UUID me = UUID.randomUUID();
        entry = EmployeeLearningEntry.builder().id(UUID.randomUUID()).employeeUserId(me).title("Course")
                .status("Planned").skillsDeveloped("Java,SQL").build();
        when(userRepository.findByEmail("me@x.com")).thenReturn(Optional.of(User.builder().id(me).build()));
        when(repository.findById(entry.getId())).thenReturn(Optional.of(entry));
        when(repository.save(any())).thenAnswer(i -> i.getArgument(0));
    }

    private EmployeeLearningEntryRequest edit(List<String> skills) {
        EmployeeLearningEntryRequest r = new EmployeeLearningEntryRequest();
        r.setTitle("Course, part 2");
        r.setStatus("In Progress");
        r.setSkillsDeveloped(skills);
        return r;
    }

    @Test
    void update_keepsSkillsDevelopedWhenTheFormDoesNotSendThem() {
        service.update("me@x.com", entry.getId(), edit(null));
        assertEquals("Course, part 2", entry.getTitle());
        assertEquals("Java,SQL", entry.getSkillsDeveloped());
    }

    @Test
    void update_changesOrClearsThemWhenSent() {
        service.update("me@x.com", entry.getId(), edit(List.of("Kafka")));
        assertEquals("Kafka", entry.getSkillsDeveloped());
        service.update("me@x.com", entry.getId(), edit(List.of()));
        assertNull(entry.getSkillsDeveloped());
    }
}
