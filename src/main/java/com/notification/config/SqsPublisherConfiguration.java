package com.notification.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sqs.SqsClient;

import java.net.URI;

@Configuration
@EnableScheduling
@ConditionalOnExpression("'${notification.outbox.publisher.enabled:false}' == 'true' or '${notification.worker.enabled:false}' == 'true' or '${notification.worker.dlq-capture-enabled:false}' == 'true' or '${notification.dlq.replay.enabled:false}' == 'true'")
public class SqsPublisherConfiguration {

    @Bean(destroyMethod = "close")
    SqsClient sqsClient(
            @Value("${aws.region:us-east-1}") String region,
            @Value("${aws.sqs.endpoint:}") String endpoint) {
        var builder = SqsClient.builder()
                .region(Region.of(region))
                .credentialsProvider(DefaultCredentialsProvider.create());

        if (endpoint != null && !endpoint.isBlank()) {
            builder.endpointOverride(URI.create(endpoint));
        }
        return builder.build();
    }
}
