package com.weiver.global.s3.service;

import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;
import software.amazon.awssdk.services.s3.paginators.ListObjectVersionsIterable;

import static org.mockito.Mockito.*;

class S3WithdrawalEraserTest {
    @Test
    void erasesOnlyExactKeyVersionsAndItsDeleteMarkers() {
        var client = mock(S3Client.class);
        var request = ListObjectVersionsRequest.builder().bucket("private").prefix("uploads/file").build();
        when(client.listObjectVersionsPaginator(request)).thenReturn(new ListObjectVersionsIterable(client, request));
        when(client.listObjectVersions(any(ListObjectVersionsRequest.class))).thenReturn(ListObjectVersionsResponse.builder()
                .isTruncated(false)
                .versions(ObjectVersion.builder().key("uploads/file").versionId("null").build(),
                        ObjectVersion.builder().key("uploads/file-backup").versionId("other").build())
                .deleteMarkers(DeleteMarkerEntry.builder().key("uploads/file").versionId("marker").build())
                .build());

        new S3WithdrawalEraser(client, "private", "public").erase("private", "uploads/file");

        verify(client).deleteObject(DeleteObjectRequest.builder().bucket("private").key("uploads/file").versionId("null").build());
        verify(client).deleteObject(DeleteObjectRequest.builder().bucket("private").key("uploads/file").versionId("marker").build());
        verify(client, times(2)).deleteObject(any(DeleteObjectRequest.class));
    }
}
