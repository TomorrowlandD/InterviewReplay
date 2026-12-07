package com.interviewreplay.integration.storage;

import com.aliyun.oss.ClientBuilderConfiguration;
import com.aliyun.oss.HttpMethod;
import com.aliyun.oss.OSS;
import com.aliyun.oss.OSSClientBuilder;
import com.aliyun.oss.OSSException;
import com.aliyun.oss.common.auth.DefaultCredentialProvider;
import com.aliyun.oss.common.comm.SignVersion;
import com.aliyun.oss.model.AbortMultipartUploadRequest;
import com.aliyun.oss.model.CompleteMultipartUploadRequest;
import com.aliyun.oss.model.GeneratePresignedUrlRequest;
import com.aliyun.oss.model.InitiateMultipartUploadRequest;
import com.aliyun.oss.model.ListPartsRequest;
import com.aliyun.oss.model.ObjectMetadata;
import com.aliyun.oss.model.PartETag;
import com.aliyun.oss.model.PartListing;
import com.aliyun.oss.model.PartSummary;
import com.interviewreplay.config.OssProperties;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.stream.Collectors;

@Service
public class AliyunOssStorageService implements AudioStorageService {
    private final OssProperties properties;
    private OSS client;

    @Autowired
    public AliyunOssStorageService(OssProperties properties) {
        this(properties, null);
    }

    AliyunOssStorageService(OssProperties properties, OSS client) {
        this.properties = properties;
        this.client = client;
    }

    private synchronized OSS client() {
        if (client == null) {
            var config = new ClientBuilderConfiguration();
            config.setSignatureVersion(SignVersion.V4);
            var credentials = new DefaultCredentialProvider(properties.getAccessKeyId(), properties.getAccessKeySecret());
            client = OSSClientBuilder.create().endpoint(properties.getEndpoint()).region(properties.getRegion())
                    .credentialsProvider(credentials).clientConfiguration(config).build();
        }
        return client;
    }

    @Override
    public void upload(String objectKey, InputStream inputStream, long contentLength, String contentType) {
        var metadata = new ObjectMetadata();
        metadata.setContentLength(contentLength);
        metadata.setContentType(contentType);
        client().putObject(properties.getBucketName(), objectKey, inputStream, metadata);
    }

    @Override
    public Path downloadToTempFile(String objectKey, String suffix) {
        try {
            Path file = Files.createTempFile("interview-download-", suffix);
            boolean complete = false;
            try {
                try (var object = client().getObject(properties.getBucketName(), objectKey);
                     var output = Files.newOutputStream(file)) {
                    object.getObjectContent().transferTo(output);
                }
                complete = true;
                return file;
            } finally {
                if (!complete) {
                    Files.deleteIfExists(file);
                }
            }
        } catch (IOException ex) {
            throw new UncheckedIOException("OSS 临时文件下载失败", ex);
        }
    }

    @Override
    public PresignedUrlResult generatePresignedUrl(String objectKey, Duration ttl) {
        Duration lifetime = ttl == null ? properties.getSignedUrlTtl() : ttl;
        if (lifetime == null) {
            lifetime = Duration.ofMinutes(30);
        }
        if (lifetime.isNegative() || lifetime.isZero()) {
            throw new IllegalArgumentException("签名有效期必须大于零");
        }
        Instant expires = Instant.now().plus(lifetime).truncatedTo(ChronoUnit.SECONDS);
        var url = client().generatePresignedUrl(properties.getBucketName(), objectKey, Date.from(expires));
        return new PresignedUrlResult(url.toExternalForm(), expires.atOffset(ZoneOffset.UTC));
    }

    @Override
    public void deleteIfExists(String objectKey) {
        try {
            client().deleteObject(properties.getBucketName(), objectKey);
        } catch (OSSException ex) {
            if (!"NoSuchKey".equals(ex.getErrorCode())) {
                throw ex;
            }
        }
    }

    @Override
    public String initiateMultipartUpload(String objectKey, String contentType) {
        var request = new InitiateMultipartUploadRequest(properties.getBucketName(), objectKey);
        if (contentType != null && !contentType.isBlank()) {
            var metadata = new ObjectMetadata();
            metadata.setContentType(contentType);
            request.setObjectMetadata(metadata);
        }
        return client().initiateMultipartUpload(request).getUploadId();
    }

    @Override
    public PresignedUrlResult generatePresignedPartUploadUrl(
            String objectKey, String uploadId, int partNumber, Duration ttl) {
        if (partNumber <= 0) {
            throw new IllegalArgumentException("分片编号必须大于零");
        }
        Duration lifetime = ttl == null ? properties.getPartSignedUrlTtl() : ttl;
        if (lifetime == null) {
            lifetime = Duration.ofMinutes(15);
        }
        if (lifetime.isNegative() || lifetime.isZero()) {
            throw new IllegalArgumentException("签名有效期必须大于零");
        }
        Instant expires = Instant.now().plus(lifetime).truncatedTo(ChronoUnit.SECONDS);
        var request = new GeneratePresignedUrlRequest(properties.getBucketName(), objectKey, HttpMethod.PUT);
        request.setExpiration(Date.from(expires));
        request.addQueryParameter("uploadId", uploadId);
        request.addQueryParameter("partNumber", String.valueOf(partNumber));
        var url = client().generatePresignedUrl(request);
        return new PresignedUrlResult(url.toExternalForm(), expires.atOffset(ZoneOffset.UTC));
    }

    @Override
    public List<UploadedPartInfo> listUploadedParts(String objectKey, String uploadId) {
        List<UploadedPartInfo> parts = new ArrayList<>();
        var request = new ListPartsRequest(properties.getBucketName(), objectKey, uploadId);
        PartListing listing;
        do {
            listing = client().listParts(request);
            if (listing.getParts() != null) {
                for (PartSummary part : listing.getParts()) {
                    parts.add(new UploadedPartInfo(part.getPartNumber(), part.getSize(), part.getETag()));
                }
            }
            if (listing.isTruncated()) {
                Integer nextMarker = listing.getNextPartNumberMarker();
                if (nextMarker == null || nextMarker.equals(request.getPartNumberMarker())) {
                    break;
                }
                request.setPartNumberMarker(nextMarker);
            }
        } while (listing.isTruncated());
        return parts;
    }

    @Override
    public void completeMultipartUpload(String objectKey, String uploadId, List<UploadedPartInfo> parts) {
        List<PartETag> partETags = parts.stream()
                .sorted(Comparator.comparingInt(UploadedPartInfo::partNumber))
                .map(part -> new PartETag(part.partNumber(), part.eTag()))
                .collect(Collectors.toCollection(ArrayList::new));
        var request = new CompleteMultipartUploadRequest(
                properties.getBucketName(), objectKey, uploadId, partETags);
        client().completeMultipartUpload(request);
    }

    @Override
    public void abortMultipartUpload(String objectKey, String uploadId) {
        try {
            client().abortMultipartUpload(
                    new AbortMultipartUploadRequest(properties.getBucketName(), objectKey, uploadId));
        } catch (OSSException ex) {
            if (!"NoSuchUpload".equals(ex.getErrorCode())) {
                throw ex;
            }
        }
    }

    @Override
    public boolean doesObjectExist(String objectKey) {
        return client().doesObjectExist(properties.getBucketName(), objectKey);
    }

    @Override
    public void copyObject(String sourceKey, String destinationKey) {
        client().copyObject(properties.getBucketName(), sourceKey, properties.getBucketName(), destinationKey);
    }

    @PreDestroy
    synchronized void close() {
        if (client != null) {
            client.shutdown();
        }
    }
}
