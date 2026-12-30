package com.villagov.business;

import com.villagov.business.BusinessDtos.BusinessResponse;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class BusinessRepository {

    private final JdbcClient jdbc;

    public BusinessRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public BusinessResponse insert(
            UUID id,
            UUID tenantId,
            String name,
            String whatsappPhone,
            String ibanInfo,
            String accountHolder,
            Instant now) {
        jdbc.sql("""
                INSERT INTO businesses (id, tenant_id, name, whatsapp_phone, iban_info, account_holder, created_at)
                VALUES (:id, :tenantId, :name, :wa, :iban, :holder, :now)
                """)
                .param("id", id)
                .param("tenantId", tenantId)
                .param("name", name)
                .param("wa", whatsappPhone)
                .param("iban", ibanInfo)
                .param("holder", accountHolder)
                .param("now", Timestamp.from(now))
                .update();
        return new BusinessResponse(id, name, whatsappPhone, ibanInfo, accountHolder, now);
    }

    public List<BusinessResponse> findAll(UUID tenantId) {
        return jdbc.sql("""
                SELECT id, name, whatsapp_phone, iban_info, account_holder, created_at
                  FROM businesses
                 WHERE tenant_id = :tenantId
                 ORDER BY created_at ASC, name ASC
                """)
                .param("tenantId", tenantId)
                .query(this::mapRow)
                .list();
    }

    public Optional<BusinessResponse> findById(UUID tenantId, UUID id) {
        return jdbc.sql("""
                SELECT id, name, whatsapp_phone, iban_info, account_holder, created_at
                  FROM businesses
                 WHERE tenant_id = :tenantId AND id = :id
                """)
                .param("tenantId", tenantId)
                .param("id", id)
                .query(this::mapRow)
                .optional();
    }

    public int countByTenant(UUID tenantId) {
        Integer cnt = jdbc.sql("SELECT COUNT(*) FROM businesses WHERE tenant_id = :tenantId")
                .param("tenantId", tenantId)
                .query(Integer.class)
                .single();
        return cnt != null ? cnt : 0;
    }

    public BusinessResponse update(
            UUID tenantId,
            UUID id,
            String name,
            String whatsappPhone,
            String ibanInfo,
            String accountHolder) {
        jdbc.sql("""
                UPDATE businesses
                   SET name = :name,
                       whatsapp_phone = :wa,
                       iban_info = :iban,
                       account_holder = :holder
                 WHERE tenant_id = :tenantId AND id = :id
                """)
                .param("name", name)
                .param("wa", whatsappPhone)
                .param("iban", ibanInfo)
                .param("holder", accountHolder)
                .param("tenantId", tenantId)
                .param("id", id)
                .update();
        return findById(tenantId, id).orElseThrow();
    }

    private BusinessResponse mapRow(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        return new BusinessResponse(
                rs.getObject("id", UUID.class),
                rs.getString("name"),
                rs.getString("whatsapp_phone"),
                rs.getString("iban_info"),
                rs.getString("account_holder"),
                rs.getTimestamp("created_at").toInstant());
    }
}
