package com.ecommerce.marketplace.testsupport;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * Shared Testcontainers setup (Postgres 16 + Redis) for HTTP integration tests. Every subclass gets the same
 * Spring context, so the containers and the application start once per test run. Never touches the live database.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
public abstract class IntegrationTestBase {

    protected static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16")
        .withDatabaseName("marketplace_test").withUsername("test").withPassword("test");

    @SuppressWarnings("resource")
    protected static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    static {
        // The JVM may default to a legacy zone id (e.g. Asia/Calcutta) that Postgres 16 rejects at connect time.
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"));
        // Started before the Spring context is built; Ryuk removes them after the run.
        POSTGRES.start();
        REDIS.start();
    }

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
        // Same as the dev profile: migrations + Hibernate "update" (entities currently drift from migrations; see SELLER_PLAN.md).
        r.add("spring.jpa.hibernate.ddl-auto", () -> "update");
        r.add("spring.data.redis.url", () -> "redis://" + REDIS.getHost() + ":" + REDIS.getMappedPort(6379));
        r.add("app.kafka.enabled", () -> "false");
        r.add("app.admin.seed.enabled", () -> "false");
        // Tests run without Razorpay keys: allow mock payment orders (never enabled in dev/prod).
        r.add("app.razorpay.allow-mock", () -> "true");
    }
}
