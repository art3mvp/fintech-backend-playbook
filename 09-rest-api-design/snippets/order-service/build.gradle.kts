// Dependencies needed by the snippets in this directory. Versions: pick the current Spring Boot 3.5.x patch
// and the current Resilience4j 2.x from Maven Central; the numbers below were current when written.
plugins {
    java
    id("org.springframework.boot") version "3.5.16"
    id("io.spring.dependency-management") version "1.1.7"
}

group = "com.acme.invest"

java {
    toolchain { languageVersion = JavaLanguageVersion.of(21) }
}

repositories { mavenCentral() }

val resilience4jVersion = "2.3.0"

dependencies {
    implementation("org.springframework.boot:spring-boot-starter-web")              // Spring MVC, RestClient, Jackson
    implementation("org.springframework.boot:spring-boot-starter-validation")       // Bean Validation (Hibernate Validator)
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.boot:spring-boot-starter-oauth2-resource-server")  // JWT validation
    implementation("org.springframework.boot:spring-boot-starter-jdbc")             // JdbcClient
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.flywaydb:flyway-core")
    implementation("org.flywaydb:flyway-database-postgresql")
    runtimeOnly("org.postgresql:postgresql")

    implementation("io.github.resilience4j:resilience4j-spring-boot3:$resilience4jVersion")
    implementation("org.springframework.boot:spring-boot-starter-aop")              // only needed for the annotations

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.security:spring-security-test")         // jwt() request post-processor
    testImplementation("org.springframework.boot:spring-boot-starter-webflux")      // WebTestClient (test only)
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    testImplementation("org.testcontainers:junit-jupiter")
    testImplementation("org.testcontainers:postgresql")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test { useJUnitPlatform() }
