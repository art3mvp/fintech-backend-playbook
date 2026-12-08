package com.acme.invest.order.adapter.archive;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.localstack.LocalStackContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.testcontainers.containers.localstack.LocalStackContainer.Service.S3;

/**
 * Trade confirmations must be archived to S3 (regulatory record keeping). The archiver itself is a
 * thin adapter, so this test talks to the AWS SDK the same way it does, against LocalStack.
 *
 * <p>LocalStack caveats you should be able to state:
 * <ul>
 *   <li>It emulates APIs, not AWS behaviour exactly (IAM enforcement, limits, consistency,
 *       Object Lock semantics). Keep a small smoke suite against a real sandbox account.</li>
 *   <li>Since March 2026 recent LocalStack images need an auth token (LOCALSTACK_AUTH_TOKEN),
 *       also in CI. Check the current licensing before building a pipeline on it.</li>
 *   <li>Spring Cloud AWS ships a spring-cloud-aws-testcontainers module with @ServiceConnection
 *       support for LocalStack; here the SDK client is built by hand to keep the snippet framework-free.</li>
 * </ul>
 */
@Testcontainers
class TradeConfirmationArchiveIT {

    @Container
    static LocalStackContainer localstack = new LocalStackContainer(DockerImageName.parse("localstack/localstack:4.4")) // pin the tag your licence covers
            .withServices(S3)
            .withEnv("LOCALSTACK_AUTH_TOKEN", System.getenv().getOrDefault("LOCALSTACK_AUTH_TOKEN", ""));

    static S3Client s3;

    @BeforeAll
    static void createBucket() {
        s3 = S3Client.builder()
                .endpointOverride(localstack.getEndpointOverride(S3))
                .region(Region.of(localstack.getRegion()))
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create(localstack.getAccessKey(), localstack.getSecretKey())))
                .forcePathStyle(true) // LocalStack serves buckets on a path, not a virtual host
                .build();
        s3.createBucket(b -> b.bucket("acme-trade-confirmations").objectLockEnabledForBucket(true));
    }

    @Test
    void archived_confirmation_can_be_read_back_byte_for_byte() {
        var key = "2026/03/02/ord-1/exec-1.json";
        var document = """
                {"orderId":"ord-1","executionId":"exec-1","quantity":"3","price":"149.95","currency":"USD"}
                """;

        s3.putObject(b -> b.bucket("acme-trade-confirmations").key(key).contentType("application/json"),
                RequestBody.fromString(document, StandardCharsets.UTF_8));

        var stored = s3.getObjectAsBytes(b -> b.bucket("acme-trade-confirmations").key(key)).asUtf8String();
        assertThat(stored).isEqualTo(document);
    }

    @Test
    void bucket_is_created_with_object_lock_for_immutability() {
        var config = s3.getObjectLockConfiguration(b -> b.bucket("acme-trade-confirmations"));

        // Only proves our IaC/bootstrapping asks for object lock; LocalStack's enforcement of
        // retention is not a guarantee of AWS behaviour.
        assertThat(config.objectLockConfiguration().objectLockEnabledAsString()).isEqualTo("Enabled");
    }
}
