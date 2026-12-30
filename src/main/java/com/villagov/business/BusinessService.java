package com.villagov.business;

import com.villagov.auth.TenantContext;
import com.villagov.business.BusinessDtos.BusinessResponse;
import com.villagov.business.BusinessDtos.CreateBusinessRequest;
import com.villagov.business.BusinessDtos.UpdateBusinessRequest;
import com.villagov.common.ApiException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class BusinessService {

    private final BusinessRepository repository;
    private final Clock clock;

    public BusinessService(BusinessRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    public List<BusinessResponse> list() {
        return repository.findAll(TenantContext.requireTenantId());
    }

    public BusinessResponse getById(UUID tenantId, UUID businessId) {
        return repository.findById(tenantId, businessId)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND, "BUSINESS_NOT_FOUND", "Business not found: " + businessId));
    }

    public void requireBelongsToTenant(UUID tenantId, UUID businessId) {
        getById(tenantId, businessId);
    }

    @Transactional
    public BusinessResponse create(CreateBusinessRequest req) {
        UUID tenantId = TenantContext.requireTenantId();
        return repository.insert(
                UUID.randomUUID(),
                tenantId,
                req.name().trim(),
                trimOrNull(req.whatsappPhone()),
                trimOrNull(req.ibanInfo()),
                trimOrNull(req.accountHolder()),
                clock.instant());
    }

    @Transactional
    public BusinessResponse createDefaultForTenant(
            UUID tenantId,
            String name,
            String whatsappPhone,
            String ibanInfo,
            String accountHolder,
            Instant now) {
        return repository.insert(
                UUID.randomUUID(), tenantId, name, whatsappPhone, ibanInfo, accountHolder, now);
    }

    @Transactional
    public BusinessResponse update(UUID businessId, UpdateBusinessRequest req) {
        UUID tenantId = TenantContext.requireTenantId();
        BusinessResponse existing = getById(tenantId, businessId);
        String name = (req.name() != null && !req.name().isBlank()) ? req.name().trim() : existing.name();
        String wa = req.whatsappPhone() != null ? trimOrNull(req.whatsappPhone()) : existing.whatsappPhone();
        String iban = req.ibanInfo() != null ? trimOrNull(req.ibanInfo()) : existing.ibanInfo();
        String holder = req.accountHolder() != null ? trimOrNull(req.accountHolder()) : existing.accountHolder();
        return repository.update(tenantId, businessId, name, wa, iban, holder);
    }

    @Transactional
    public void syncSingleBusinessFromTenantUpdate(
            UUID tenantId, String name, String whatsappPhone, String ibanInfo, String accountHolder) {
        List<BusinessResponse> businesses = repository.findAll(tenantId);
        if (businesses.size() == 1) {
            repository.update(
                    tenantId, businesses.get(0).id(), name, whatsappPhone, ibanInfo, accountHolder);
        }
    }

    public UUID resolveBusinessIdForNewProperty(UUID tenantId, UUID requestedBusinessId) {
        if (requestedBusinessId != null) {
            requireBelongsToTenant(tenantId, requestedBusinessId);
            return requestedBusinessId;
        }
        List<BusinessResponse> businesses = repository.findAll(tenantId);
        if (businesses.size() == 1) {
            return businesses.get(0).id();
        }
        throw new ApiException(
                HttpStatus.UNPROCESSABLE_ENTITY,
                "BUSINESS_ID_REQUIRED",
                "businessId is required when an account has multiple businesses.");
    }

    private static String trimOrNull(String val) {
        return (val == null || val.isBlank()) ? null : val.trim();
    }
}
