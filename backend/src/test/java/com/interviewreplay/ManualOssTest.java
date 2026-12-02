package com.interviewreplay;

import com.aliyun.oss.ClientBuilderConfiguration;
import com.aliyun.oss.OSS;
import com.aliyun.oss.OSSClientBuilder;
import com.aliyun.oss.OSSException;
import com.aliyun.oss.common.auth.DefaultCredentialProvider;
import com.aliyun.oss.common.comm.SignVersion;
import com.interviewreplay.config.OssProperties;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.context.annotation.Configuration;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@Tag("manual-oss")
@SpringJUnitConfig(classes = ManualOssTest.Config.class,
        initializers = ConfigDataApplicationContextInitializer.class)
class ManualOssTest {
    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(OssProperties.class)
    static class Config {}

    @Autowired
    private OssProperties properties;

    @Test
    void uploadsReadsWithSignatureAndDeletesPrivateObject() {
        for (String value : new String[]{properties.getEndpoint(), properties.getRegion(),
                properties.getBucketName(), properties.getAccessKeyId(), properties.getAccessKeySecret()}) {
            assertTrue(value != null && !value.isBlank(), "Missing OSS configuration");
        }
        var config = new ClientBuilderConfiguration();
        config.setSignatureVersion(SignVersion.V4);
        config.setConnectionTimeout(10_000);
        config.setSocketTimeout(20_000);
        var credentials = new DefaultCredentialProvider(properties.getAccessKeyId(), properties.getAccessKeySecret());
        OSS oss = OSSClientBuilder.create().endpoint(properties.getEndpoint()).region(properties.getRegion())
                .credentialsProvider(credentials).clientConfiguration(config).build();
        String bucket = properties.getBucketName();
        String key = "self-check/" + UUID.randomUUID() + ".txt";
        byte[] content = "InterviewReplay OSS connectivity check".getBytes(StandardCharsets.UTF_8);
        var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        String stage = "upload";
        try {
            try {
                oss.putObject(bucket, key, new ByteArrayInputStream(content));
                stage = "signed GET";
                var signed = oss.generatePresignedUrl(bucket, key, Date.from(Instant.now().plusSeconds(120)));
                URI uri = signed.toURI();
                var response = get(http, uri);
                assertEquals(200, response.statusCode(), "Signed GET status");
                assertArrayEquals(content, response.body());
                stage = "anonymous GET";
                URI unsigned = new URI(uri.getScheme(), uri.getAuthority(), uri.getPath(), null, null);
                assertEquals(403, get(http, unsigned).statusCode(), "Unsigned GET must be denied");
            } finally {
                try {
                    oss.deleteObject(bucket, key);
                } catch (RuntimeException ex) {
                    stage = "delete " + key;
                    throw ex;
                }
            }
            stage = "verify deletion";
            assertFalse(oss.doesObjectExist(bucket, key), "Probe still exists after deletion");
        } catch (Exception ex) {
            // SDK messages and HTTP exceptions can contain credentials or the signed query string.
            String reason = ex instanceof OSSException service ? service.getErrorCode() : ex.getClass().getSimpleName();
            fail("OSS self-check failed during " + stage + " (" + reason + ")");
        } finally {
            oss.shutdown();
        }
    }

    private static HttpResponse<byte[]> get(HttpClient client, URI uri) throws Exception {
        var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(20)).GET().build();
        return client.send(request, HttpResponse.BodyHandlers.ofByteArray());
    }
}
