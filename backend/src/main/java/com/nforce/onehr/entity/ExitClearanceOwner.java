package com.nforce.onehr.entity;

import jakarta.persistence.*;
import lombok.*;

import java.util.UUID;

/** A person who owns a department's clearance tasks (IT, ADMIN, FINANCE, ...). */
@Entity
@Table(name = "exit_clearance_owners")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class ExitClearanceOwner {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false, length = 40)
    private String department;

    @Column(name = "user_id", nullable = false)
    private UUID userId;
}
