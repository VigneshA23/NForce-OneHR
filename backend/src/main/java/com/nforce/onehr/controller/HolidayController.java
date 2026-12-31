package com.nforce.onehr.controller;

import com.nforce.onehr.dto.CreateHolidayRequest;
import com.nforce.onehr.dto.HolidayResponse;
import com.nforce.onehr.dto.OptionalHolidayDtos;
import com.nforce.onehr.service.HolidayService;
import com.nforce.onehr.service.OptionalHolidayService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/holidays")
@RequiredArgsConstructor
public class HolidayController {

    private final HolidayService holidayService;
    private final OptionalHolidayService optionalHolidayService;

    @GetMapping("/my-location")
    public List<HolidayResponse> getHolidaysForMyLocation(Authentication authentication) {
        return holidayService.getHolidaysForMyLocation(authentication.getName());
    }

    /** LV-14: the caller's optional holidays this year and next, and how much of their allowance is used. */
    @GetMapping("/optional/mine")
    public OptionalHolidayDtos.Options myOptionalHolidays(Authentication authentication) {
        return optionalHolidayService.mine(authentication.getName());
    }

    /** LV-14: each location's optional-holiday allowance and whether taking one needs approval. */
    @GetMapping("/optional/settings")
    @PreAuthorize("hasAuthority('holidays:VIEW:ALL')")
    public List<OptionalHolidayDtos.Settings> optionalSettings() {
        return optionalHolidayService.listSettings();
    }

    @PutMapping("/optional/settings/{locationId}")
    @PreAuthorize("hasAuthority('holidays:EDIT:ALL')")
    public OptionalHolidayDtos.Settings updateOptionalSettings(@PathVariable UUID locationId,
                                                               @Valid @RequestBody OptionalHolidayDtos.SettingsRequest req,
                                                               Authentication authentication) {
        return optionalHolidayService.updateSettings(locationId, req, authentication.getName());
    }

    @GetMapping
    @PreAuthorize("hasAuthority('holidays:VIEW:ALL')")
    public List<HolidayResponse> getHolidays(@RequestParam(required = false) UUID locationId) {
        return locationId != null
                ? holidayService.getHolidaysByLocation(locationId)
                : holidayService.listAllHolidays();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('holidays:CREATE:ALL')")
    public HolidayResponse createHoliday(@Valid @RequestBody CreateHolidayRequest req, Authentication authentication) {
        return holidayService.createHoliday(req, authentication.getName());
    }

    @PatchMapping("/{id}")
    @PreAuthorize("hasAuthority('holidays:EDIT:ALL')")
    public HolidayResponse updateHoliday(@PathVariable UUID id, @Valid @RequestBody CreateHolidayRequest req,
                                         Authentication authentication) {
        return holidayService.updateHoliday(id, req, authentication.getName());
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('holidays:DELETE:ALL')")
    public void deleteHoliday(@PathVariable UUID id, Authentication authentication) {
        holidayService.deleteHoliday(id, authentication.getName());
    }
}
