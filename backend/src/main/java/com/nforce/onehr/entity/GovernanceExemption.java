package com.nforce.onehr.entity;

import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.NoArgsConstructor;

/** An Account Owner lets one Super Admin exercise one fenced permission up to {@code maxScope}. */
@Entity
@Table(name = "governance_exemptions")
@NoArgsConstructor
public class GovernanceExemption extends GovernanceGrant {
}
