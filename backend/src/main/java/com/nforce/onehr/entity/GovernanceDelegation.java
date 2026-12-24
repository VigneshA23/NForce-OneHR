package com.nforce.onehr.entity;

import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.NoArgsConstructor;

/**
 * An Account Owner lets one user assign or remove a fenced permission (on roles, or by assigning roles
 * that hold it) up to {@code maxScope}. It does NOT let that user exercise the permission.
 */
@Entity
@Table(name = "governance_delegations")
@NoArgsConstructor
public class GovernanceDelegation extends GovernanceGrant {
}
