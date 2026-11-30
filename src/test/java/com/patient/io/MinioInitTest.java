package com.patient.io;

import io.minio.BucketExistsArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.SetBucketPolicyArgs;
import org.junit.jupiter.api.Test;

public class MinioInitTest {

    @Test
    public void initBucket() throws Exception {
        String endpoint = "http://139.224.27.132:9000";
        String accessKey = "admin";
        String secretKey = "endless@028btc";
        String bucketName = "patient-io-record";

        MinioClient client = MinioClient.builder()
                .endpoint(endpoint)
                .credentials(accessKey, secretKey)
                .build();

        boolean exists = client.bucketExists(BucketExistsArgs.builder().bucket(bucketName).build());
        if (!exists) {
            System.out.println("Bucket " + bucketName + " 不存在，正在创建...");
            client.makeBucket(MakeBucketArgs.builder().bucket(bucketName).build());
            String policy = "{\n" +
                    "  \"Version\": \"2012-10-17\",\n" +
                    "  \"Statement\": [\n" +
                    "    {\n" +
                    "      \"Effect\": \"Allow\",\n" +
                    "      \"Principal\": \"*\",\n" +
                    "      \"Action\": [\"s3:GetObject\"],\n" +
                    "      \"Resource\": [\"arn:aws:s3:::" + bucketName + "/*\"]\n" +
                    "    }\n" +
                    "  ]\n" +
                    "}";
            client.setBucketPolicy(SetBucketPolicyArgs.builder().bucket(bucketName).config(policy).build());
            System.out.println("Bucket " + bucketName + " 创建成功并配置公开读策略！");
        } else {
            System.out.println("Bucket " + bucketName + " 已经存在！");
        }
    }
}
