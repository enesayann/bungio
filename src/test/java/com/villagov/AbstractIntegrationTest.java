package com.villagov;

import com.villagov.auth.AuthPrincipal;
import com.villagov.auth.JwtService;
import com.villagov.auth.UserRole;
import com.villagov.outbox.WebhookSimulatorClient;
import com.villagov.payment.MockBankGateway;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = "villagov.payment.bank-gateway-enabled=true")
@Testcontainers
public abstract class AbstractIntegrationTest {

    public static final UUID DEFAULT_TEST_TENANT_ID =
            UUID.fromString("00000000-0000-0000-0000-000000000001");
    public static final UUID DEFAULT_TEST_OPERATOR_ID =
            UUID.fromString("00000000-0000-0000-0000-000000000002");

    private final class TestAuthInterceptor implements ClientHttpRequestInterceptor {
        @Override
        public ClientHttpResponse intercept(
                HttpRequest request, byte[] body, ClientHttpRequestExecution execution) throws IOException {
            List<String> anon = request.getHeaders().remove("X-Test-Anonymous");
            if ((anon == null || anon.isEmpty())
                    && !request.getHeaders().containsKey(HttpHeaders.AUTHORIZATION)) {
                String token = jwtService
                        .issue(new AuthPrincipal(
                                DEFAULT_TEST_OPERATOR_ID,
                                DEFAULT_TEST_TENANT_ID,
                                "default-operator@villagov.test",
                                "Test Operator",
                                UserRole.OPERATOR,
                                1))
                        .token();
                request.getHeaders().setBearerAuth(token);
            }
            return execution.execute(request, body);
        }
    }

    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("villagov_test")
            .withUsername("villagov")
            .withPassword("villagov_test_pw");

    @SuppressWarnings("resource")
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine")
            .withExposedPorts(6379);

    static {
        POSTGRES.start();
        REDIS.start();
    }

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
        registry.add("villagov.workers.enabled", () -> "false");
        registry.add("villagov.rate-limit.enabled", () -> "false");
        registry.add("villagov.seed.enabled", () -> "false");
    }

    @Autowired
    protected TestRestTemplate rest;

    @Autowired
    protected JdbcClient jdbc;

    @Autowired
    protected JwtService jwtService;

    @Autowired
    protected MockBankGateway mockBankGateway;

    @Autowired
    protected WebhookSimulatorClient webhookSimulator;

    @BeforeEach
    void resetInMemorySimulatorsAndEnsureAuthInterceptor() {
        mockBankGateway.clear();
        webhookSimulator.clear();

        jdbc.sql("""
                INSERT INTO users (id, tenant_id, email, password_hash, full_name, role, active)
                VALUES (:id, :tid, 'default-operator@villagov.test', '$2a$10$7EqJtq98hPqEX7fNZaFWoOHiZ8v8jH8M6qL7y.6p/7W6Z2g1W9K2e', 'Test Operator', 'OPERATOR', TRUE)
                ON CONFLICT (id) DO NOTHING
                """)
                .param("id", DEFAULT_TEST_OPERATOR_ID)
                .param("tid", DEFAULT_TEST_TENANT_ID)
                .update();

        var interceptors = new java.util.ArrayList<>(rest.getRestTemplate().getInterceptors());
        if (interceptors.stream().noneMatch(TestAuthInterceptor.class::isInstance)) {
            interceptors.add(new TestAuthInterceptor());
            rest.getRestTemplate().setInterceptors(interceptors);
        }
    }
}
