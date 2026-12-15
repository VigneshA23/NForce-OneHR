package com.nforce.onehr.repository;

import com.nforce.onehr.entity.EmployeeSkill;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

@Repository
public interface EmployeeSkillRepository extends JpaRepository<EmployeeSkill, UUID> {

    List<EmployeeSkill> findByEmployeeUserIdOrderByCreatedAtAsc(UUID employeeUserId);

    // Backs the Team Performance roster's inline skill chips — one query for the whole team
    // instead of one per direct report.
    List<EmployeeSkill> findByEmployeeUserIdInOrderByCreatedAtAsc(Collection<UUID> employeeUserIds);

    // Talent & Skills master-list admin: usage count (Settings list) and the actual rows to
    // repoint when a skill is merged into another.
    long countBySkillId(UUID skillId);

    long countByProficiencyLevelId(UUID proficiencyLevelId);

    List<EmployeeSkill> findBySkillId(UUID skillId);

    // Backs the one-time migration scan: every row not yet matched to the master list.
    List<EmployeeSkill> findBySkillIdIsNull();

    // My Skills duplicate guard: one row per employee and skill, whatever the proficiency level. Adding a skill the
    // employee already has updates that row's level instead of creating a second entry.
    java.util.Optional<EmployeeSkill> findFirstByEmployeeUserIdAndSkillIdOrderByCreatedAtAsc(UUID employeeUserId, UUID skillId);

    boolean existsByEmployeeUserIdAndSkillIdAndIdNot(UUID employeeUserId, UUID skillId, UUID id);
}
