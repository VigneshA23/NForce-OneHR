package com.nforce.onehr.repository;

import com.nforce.onehr.entity.LocationOptionalHolidaySettings;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface LocationOptionalHolidaySettingsRepository extends JpaRepository<LocationOptionalHolidaySettings, UUID> {
}
