package com.villagov.property;

import com.villagov.property.PropertyDtos.AvailabilityResponse;
import com.villagov.property.PropertyDtos.AvailablePropertiesResponse;
import com.villagov.property.PropertyDtos.CreatePropertyRequest;
import com.villagov.property.PropertyDtos.PropertyResponse;
import com.villagov.property.PropertyDtos.UpdatePropertyRequest;
import jakarta.validation.Valid;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/properties")
public class PropertyController {

    private final PropertyService propertyService;

    public PropertyController(PropertyService propertyService) {
        this.propertyService = propertyService;
    }

    @GetMapping
    public List<PropertyResponse> list(
            @RequestParam(defaultValue = "false") boolean activeOnly,
            @RequestParam(required = false) UUID businessId) {
        return propertyService.list(activeOnly, businessId);
    }

    @GetMapping("/available")
    public AvailablePropertiesResponse available(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate checkIn,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate checkOut,
            @RequestParam(required = false) UUID businessId) {
        return propertyService.findAvailable(checkIn, checkOut, businessId);
    }

    @GetMapping("/{id}")
    public PropertyResponse getById(@PathVariable UUID id) {
        return propertyService.getOrThrow(id);
    }

    @PostMapping
    public ResponseEntity<PropertyResponse> create(@Valid @RequestBody CreatePropertyRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(propertyService.create(request));
    }

    @PatchMapping("/{id}")
    public PropertyResponse update(
            @PathVariable UUID id, @Valid @RequestBody UpdatePropertyRequest request) {
        return propertyService.update(id, request);
    }

    @GetMapping("/{id}/availability")
    public AvailabilityResponse availability(
            @PathVariable UUID id,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return propertyService.getAvailability(id, from, to);
    }
}
