package com.interviewreplay.integration.storage;

import com.aliyun.oss.HttpMethod;
import com.aliyun.oss.OSS;
import com.aliyun.oss.OSSException;
import com.aliyun.oss.model.AbortMultipartUploadRequest;
import com.aliyun.oss.model.CompleteMultipartUploadRequest;
import com.aliyun.oss.model.GeneratePresignedUrlRequest;
import com.aliyun.oss.model.InitiateMultipartUploadRequest;
import com.aliyun.oss.model.InitiateMultipartUploadResult;
import com.aliyun.oss.model.ListPartsRequest;
import com.aliyun.oss.model.OSSObject;
import com.aliyun.oss.model.ObjectMetadata;
import com.aliyun.oss.model.PartETag;
import com.aliyun.oss.model.PartListing;
import com.aliyun.oss.model.PartSummary;
import com.interviewreplay.config.OssProperties;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class AliyunOssStorageServiceTest {
    private final OSS oss = mock(OSS.class);
    private final OssProperties properties = new OssProperties();
    private final AliyunOssStorageService storage = new AliyunOssStorageService(properties, oss);

    AliyunOssStorageServiceTest() {
        properties.setBucketName("test-bucket");
    }

    @Test
    void uploadsStreamAndMetadataAndShutsDownClient() {
        var audio = new ByteArrayInputStream(new byte[]{1, 2});
        storage.upload("audio", audio, 2, "audio/mpeg");
        var metadata = ArgumentCaptor.forClass(ObjectMetadata.class);
        verify(oss).putObject(eq("test-bucket"), eq("audio"), same(audio), metadata.capture());
        assertThat(metadata.getValue().getContentLength()).isEqualTo(2);
        assertThat(metadata.getValue().getContentType()).isEqualTo("audio/mpeg");
        storage.close();
        verify(oss).shutdown();
    }

    @Test
    void returnsDownloadedFileAndClosesOssObject() throws Exception {
        var object = mock(OSSObject.class);
        when(oss.getObject("test-bucket", "audio")).thenReturn(object);
        when(object.getObjectContent()).thenReturn(new ByteArrayInputStream(new byte[]{1, 2}));
        Path file = storage.downloadToTempFile("audio", ".wav");
        try {
            assertThat(file.toString()).endsWith(".wav");
            assertThat(Files.readAllBytes(file)).containsExactly(1, 2);
            verify(object).close();
        } finally {
            Files.deleteIfExists(file);
        }
    }

    @Test
    void cleansUpDownloadWhenStreamFails() throws Exception {
        var object = mock(OSSObject.class);
        when(oss.getObject("test-bucket", "audio")).thenReturn(object);
        when(object.getObjectContent()).thenReturn(new InputStream() {
            @Override public int read() throws IOException { throw new IOException("interrupted stream"); }
        });
        String suffix = "." + UUID.randomUUID();
        assertThatThrownBy(() -> storage.downloadToTempFile("audio", suffix)).isInstanceOf(UncheckedIOException.class);
        try (var files = Files.list(Path.of(System.getProperty("java.io.tmpdir")))) {
            assertThat(files.filter(file -> file.toString().endsWith(suffix))).isEmpty();
        }
        verify(object).close();
    }

    @Test
    void signsUsingTheSameExpiryReturnedToCaller() throws Exception {
        when(oss.generatePresignedUrl(eq("test-bucket"), eq("audio"), any(Date.class)))
                .thenReturn(URI.create("https://oss.example/audio?signed=fixture").toURL());
        verifyExpiry(null, Duration.ofMinutes(30));
        properties.setSignedUrlTtl(Duration.ofMinutes(8));
        verifyExpiry(null, Duration.ofMinutes(8));
        verifyExpiry(Duration.ofSeconds(45), Duration.ofSeconds(45));
    }

    private void verifyExpiry(Duration requested, Duration expected) {
        Instant earliest = Instant.now().minusSeconds(1).plus(expected);
        var result = storage.generatePresignedUrl("audio", requested);
        Instant expiry = result.expiresAt().toInstant();
        assertThat(expiry).isBetween(earliest, Instant.now().plus(expected));
        assertThat(result.url()).isEqualTo("https://oss.example/audio?signed=fixture");
        verify(oss).generatePresignedUrl("test-bucket", "audio", Date.from(expiry));
    }

    @Test
    void deletesIdempotentlyButPropagatesOtherFailures() {
        storage.deleteIfExists("audio");
        var missing = mock(OSSException.class);
        when(missing.getErrorCode()).thenReturn("NoSuchKey");
        doThrow(missing).when(oss).deleteObject("test-bucket", "missing");
        storage.deleteIfExists("missing");
        var denied = mock(OSSException.class);
        when(denied.getErrorCode()).thenReturn("AccessDenied");
        doThrow(denied).when(oss).deleteObject("test-bucket", "denied");
        assertThatThrownBy(() -> storage.deleteIfExists("denied")).isSameAs(denied);
        verify(oss).deleteObject("test-bucket", "audio");
    }

    @Test
    void initiatesMultipartUploadWithContentType() {
        var result = new InitiateMultipartUploadResult();
        result.setUploadId("upload-123");
        when(oss.initiateMultipartUpload(any(InitiateMultipartUploadRequest.class))).thenReturn(result);

        String uploadId = storage.initiateMultipartUpload("interviews/1/original/a.mp3", "audio/mpeg");

        assertThat(uploadId).isEqualTo("upload-123");
        var captor = ArgumentCaptor.forClass(InitiateMultipartUploadRequest.class);
        verify(oss).initiateMultipartUpload(captor.capture());
        assertThat(captor.getValue().getBucketName()).isEqualTo("test-bucket");
        assertThat(captor.getValue().getKey()).isEqualTo("interviews/1/original/a.mp3");
        assertThat(captor.getValue().getObjectMetadata().getContentType()).isEqualTo("audio/mpeg");
    }

    @Test
    void generatesPresignedPartUploadUrlWithQueryParamsAndExpiry() throws Exception {
        when(oss.generatePresignedUrl(any(GeneratePresignedUrlRequest.class)))
                .thenReturn(URI.create("https://oss.example/part?uploadId=u1&partNumber=3").toURL());

        Instant earliest = Instant.now().minusSeconds(1).plus(Duration.ofMinutes(15));
        PresignedUrlResult signed = storage.generatePresignedPartUploadUrl(
                "interviews/1/original/a.mp3", "u1", 3, null);

        assertThat(signed.url()).isEqualTo("https://oss.example/part?uploadId=u1&partNumber=3");
        assertThat(signed.expiresAt().toInstant()).isBetween(earliest, Instant.now().plus(Duration.ofMinutes(15)));

        var captor = ArgumentCaptor.forClass(GeneratePresignedUrlRequest.class);
        verify(oss).generatePresignedUrl(captor.capture());
        GeneratePresignedUrlRequest req = captor.getValue();
        assertThat(req.getBucketName()).isEqualTo("test-bucket");
        assertThat(req.getKey()).isEqualTo("interviews/1/original/a.mp3");
        assertThat(req.getMethod()).isEqualTo(HttpMethod.PUT);
        assertThat(req.getQueryParameter()).containsEntry("uploadId", "u1").containsEntry("partNumber", "3");
        assertThat(req.getExpiration()).isEqualTo(Date.from(signed.expiresAt().toInstant()));
    }

    @Test
    void listsUploadedPartsAcrossTruncatedPages() {
        PartSummary part1 = new PartSummary();
        part1.setPartNumber(1);
        part1.setSize(5242880L);
        part1.setETag("etag-1");
        PartListing page1 = new PartListing();
        page1.setParts(List.of(part1));
        page1.setTruncated(true);
        page1.setNextPartNumberMarker(1);

        PartSummary part2 = new PartSummary();
        part2.setPartNumber(2);
        part2.setSize(1024L);
        part2.setETag("etag-2");
        PartListing page2 = new PartListing();
        page2.setParts(List.of(part2));
        page2.setTruncated(false);

        when(oss.listParts(any(ListPartsRequest.class))).thenAnswer(invocation -> {
            ListPartsRequest req = invocation.getArgument(0);
            return req.getPartNumberMarker() == null ? page1 : page2;
        });

        List<UploadedPartInfo> parts = storage.listUploadedParts("interviews/1/original/a.mp3", "u1");

        assertThat(parts).containsExactly(
                new UploadedPartInfo(1, 5242880L, "etag-1"),
                new UploadedPartInfo(2, 1024L, "etag-2")
        );
        verify(oss, times(2)).listParts(any(ListPartsRequest.class));
    }

    @Test
    void completesMultipartUploadWithPartsSortedByPartNumber() {
        storage.completeMultipartUpload(
                "interviews/1/original/a.mp3",
                "u1",
                List.of(
                        new UploadedPartInfo(2, 1024L, "etag-2"),
                        new UploadedPartInfo(1, 5242880L, "etag-1")
                ));

        var captor = ArgumentCaptor.forClass(CompleteMultipartUploadRequest.class);
        verify(oss).completeMultipartUpload(captor.capture());
        CompleteMultipartUploadRequest req = captor.getValue();
        assertThat(req.getBucketName()).isEqualTo("test-bucket");
        assertThat(req.getKey()).isEqualTo("interviews/1/original/a.mp3");
        assertThat(req.getUploadId()).isEqualTo("u1");
        assertThat(req.getPartETags())
                .extracting(PartETag::getPartNumber, PartETag::getETag)
                .containsExactly(tuple(1, "etag-1"), tuple(2, "etag-2"));
        assertThatCode(() -> req.getPartETags().sort(java.util.Comparator.comparingInt(PartETag::getPartNumber)))
                .doesNotThrowAnyException();
    }

    @Test
    void abortsMultipartUploadIdempotentlyAndChecksExistence() {
        storage.abortMultipartUpload("interviews/1/original/a.mp3", "u1");

        var missing = mock(OSSException.class);
        when(missing.getErrorCode()).thenReturn("NoSuchUpload");
        doThrow(missing).when(oss).abortMultipartUpload(argThat(req -> "missing".equals(req.getUploadId())));
        storage.abortMultipartUpload("interviews/1/original/a.mp3", "missing");

        var denied = mock(OSSException.class);
        when(denied.getErrorCode()).thenReturn("AccessDenied");
        doThrow(denied).when(oss).abortMultipartUpload(argThat(req -> "denied".equals(req.getUploadId())));
        assertThatThrownBy(() -> storage.abortMultipartUpload("interviews/1/original/a.mp3", "denied"))
                .isSameAs(denied);

        when(oss.doesObjectExist("test-bucket", "interviews/1/original/a.mp3")).thenReturn(true);
        assertThat(storage.doesObjectExist("interviews/1/original/a.mp3")).isTrue();
    }

    @Test
    void copiesObjectWithinSameBucket() {
        storage.copyObject("interviews/1/normalized/src.mp3", "interviews/2/normalized/dst.mp3");
        verify(oss).copyObject(
                "test-bucket",
                "interviews/1/normalized/src.mp3",
                "test-bucket",
                "interviews/2/normalized/dst.mp3");
    }
}
