package com.weiver.global.s3.service;

import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.ListObjectVersionsRequest;

import java.util.ArrayList;
import java.util.List;

@Service
public class S3WithdrawalEraser {
    private final S3Client client;
    private final String privateBucket;
    private final String publicBucket;

    public S3WithdrawalEraser(S3Client client,
                              @Value("${spring.cloud.aws.s3.bucket.private}") String privateBucket,
                              @Value("${spring.cloud.aws.s3.bucket.public}") String publicBucket) {
        this.client = client;
        this.privateBucket = privateBucket;
        this.publicBucket = publicBucket;
    }

    public void erase(String bucket, String key) {
        if ((!privateBucket.equals(bucket) && !publicBucket.equals(bucket)) || !StringUtils.hasText(key)) {
            throw new BusinessException(ErrorCode.FAIL_DELETE_FILE);
        }
        var request = ListObjectVersionsRequest.builder().bucket(bucket).prefix(key).build();
        List<String> versions = new ArrayList<>();
        List<String> markers = new ArrayList<>();
        for (var page : client.listObjectVersionsPaginator(request)) {
            page.versions().stream().filter(v -> key.equals(v.key())).forEach(v -> versions.add(v.versionId()));
            page.deleteMarkers().stream().filter(v -> key.equals(v.key())).forEach(v -> markers.add(v.versionId()));
        }
        for (String version : versions) {
            deleteVersion(bucket, key, version);
        }
        for (String marker : markers) {
            deleteVersion(bucket, key, marker);
        }
    }

    private void deleteVersion(String bucket, String key, String version) {
        client.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(key).versionId(version).build());
    }
}
