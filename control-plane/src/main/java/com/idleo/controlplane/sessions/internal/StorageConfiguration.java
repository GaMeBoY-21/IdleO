package com.idleo.controlplane.sessions.internal;

import com.idleo.controlplane.OutsideService;
import com.idleo.controlplane.OutsideServices;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.sts.StsClient;
import tools.jackson.databind.json.JsonMapper;

/** Object storage wiring (ADR 0016): the grant issuer for the configured provider, and S3 clients. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(StorageProperties.class)
class StorageConfiguration {

    /**
     * Grants are minted while a StartSession is being delivered, so storage that hangs must fail fast; the
     * command stays queued and is tried again.
     */
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);

    private static final Duration READ_TIMEOUT = Duration.ofSeconds(10);

    /** With its one retry: some calls are made while a database connection is held. */
    private static final Duration WHOLE_CALL = Duration.ofSeconds(15);

    /** Fewer than the database connections, for the same reason (ADR 0065). */
    private static final int AT_ONCE = 5;

    /** Object storage, and what mints its temporary credentials: two services, since R2's are two. */
    @Bean
    OutsideService objectStorage(OutsideServices outside) {
        return outside.service("storage", AT_ONCE);
    }

    @Bean
    OutsideService storageCredentials(OutsideServices outside) {
        return outside.service("storage-credentials", AT_ONCE);
    }

    private static SdkHttpClient http(OutsideService service) {
        return new GuardedHttpClient(
                UrlConnectionHttpClient.builder()
                        .connectionTimeout(CONNECT_TIMEOUT)
                        .socketTimeout(READ_TIMEOUT)
                        .build(),
                service);
    }

    private static ClientOverrideConfiguration limits() {
        return ClientOverrideConfiguration.builder()
                .apiCallTimeout(WHOLE_CALL)
                .retryStrategy(retries -> retries.maxAttempts(2))
                .build();
    }

    private static StaticCredentialsProvider credentials(StorageProperties properties) {
        return StaticCredentialsProvider.create(
                AwsBasicCredentials.create(properties.accessKeyId(), properties.secretAccessKey()));
    }

    /** Path-style addressing works on both MinIO and R2, and keeps the bucket out of the host name. */
    private static S3Configuration pathStyle() {
        return S3Configuration.builder().pathStyleAccessEnabled(true).build();
    }

    @Bean(destroyMethod = "close")
    S3Client sessionS3(
            StorageProperties properties,
            @Qualifier("objectStorage") OutsideService objectStorage,
            StorageFreeTier freeTier) {
        var limits = limits();
        if (freeTier.on()) {
            limits = limits.copy(it -> it.addExecutionInterceptor(freeTier));
        }
        return S3Client.builder()
                .endpointOverride(properties.endpoint())
                .region(Region.of(properties.region()))
                .credentialsProvider(credentials(properties))
                .serviceConfiguration(pathStyle())
                .overrideConfiguration(limits)
                .httpClient(http(objectStorage))
                .build();
    }

    @Bean(destroyMethod = "close")
    S3Presigner sessionS3Presigner(StorageProperties properties) {
        return S3Presigner.builder()
                .endpointOverride(properties.endpoint())
                .region(Region.of(properties.region()))
                .credentialsProvider(credentials(properties))
                .serviceConfiguration(pathStyle())
                .build();
    }

    @Bean
    SessionStorage sessionStorage(S3Client sessionS3, S3Presigner sessionS3Presigner, StorageProperties properties) {
        var storage = new SessionStorage(sessionS3, sessionS3Presigner, properties);
        if (properties.provider() == StorageProperties.Provider.MINIO) {
            storage.ensureBucketForDevelopment();
        }
        return storage;
    }

    @Bean
    GrantIssuer grantIssuer(
            StorageProperties properties,
            JsonMapper json,
            @Qualifier("storageCredentials") OutsideService storageCredentials) {
        return switch (properties.provider()) {
            case MINIO ->
                new MinioGrantIssuer(
                        StsClient.builder()
                                .endpointOverride(properties.endpoint())
                                .region(Region.of(properties.region()))
                                .credentialsProvider(credentials(properties))
                                .overrideConfiguration(limits())
                                .httpClient(http(storageCredentials))
                                .build(),
                        properties,
                        json);
            case R2 -> {
                var requests = new SimpleClientHttpRequestFactory();
                requests.setConnectTimeout(CONNECT_TIMEOUT);
                requests.setReadTimeout(READ_TIMEOUT);
                yield new R2GrantIssuer(
                        RestClient.builder().requestFactory(requests).requestInterceptor(guarded(storageCredentials)),
                        properties);
            }
        };
    }

    private static ClientHttpRequestInterceptor guarded(OutsideService service) {
        return (request, body, execution) -> {
            try {
                return service.call(() -> execution.execute(request, body), StorageConfiguration::failing);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("interrupted while calling storage");
            }
        };
    }

    private static boolean failing(ClientHttpResponse answer) {
        try {
            return answer.getStatusCode().is5xxServerError();
        } catch (IOException unread) {
            return true;
        }
    }
}
