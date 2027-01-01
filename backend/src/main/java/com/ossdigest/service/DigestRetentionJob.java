package com.ossdigest.service;

import com.ossdigest.repository.DigestDeliveryRepository;
import com.ossdigest.repository.RepoEventRepository;
import com.ossdigest.repository.RepoSummaryRepository;
import com.ossdigest.repository.SubscriptionSummaryRepository;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

@Component
public class DigestRetentionJob {

    private static final Logger log = LoggerFactory.getLogger(DigestRetentionJob.class);
    private static final Duration EVENT_RETENTION = Duration.ofDays(90);
    private static final Duration SUMMARY_RETENTION = Duration.ofDays(365);
    private static final Duration DELIVERY_RETENTION = Duration.ofDays(365);

    private final RepoEventRepository repoEventRepository;
    private final RepoSummaryRepository repoSummaryRepository;
    private final SubscriptionSummaryRepository subscriptionSummaryRepository;
    private final DigestDeliveryRepository deliveryRepository;

    public DigestRetentionJob(
            RepoEventRepository repoEventRepository,
            RepoSummaryRepository repoSummaryRepository,
            SubscriptionSummaryRepository subscriptionSummaryRepository,
            DigestDeliveryRepository deliveryRepository
    ) {
        this.repoEventRepository = repoEventRepository;
        this.repoSummaryRepository = repoSummaryRepository;
        this.subscriptionSummaryRepository = subscriptionSummaryRepository;
        this.deliveryRepository = deliveryRepository;
    }

    @Scheduled(cron = "${app.retention.cron:0 30 3 * * *}")
    @SchedulerLock(name = "digestRetentionJob", lockAtLeastFor = "1m", lockAtMostFor = "10m")
    @Transactional
    public void run() {
        MDC.put("jobRunId", "retention-" + UUID.randomUUID().toString().substring(0, 8));
        try {
            Instant now = Instant.now();
            long events = repoEventRepository.deleteByPublishedAtBefore(now.minus(EVENT_RETENTION));
            long sharedSummaries = repoSummaryRepository.deleteByPeriodStartBefore(now.minus(SUMMARY_RETENTION));
            long customSummaries = subscriptionSummaryRepository.deleteByPeriodStartBefore(now.minus(SUMMARY_RETENTION));
            long deliveries = deliveryRepository.deleteBySentAtBefore(now.minus(DELIVERY_RETENTION));
            log.info("Retention cleanup finished: events={}, repoSummaries={}, subscriptionSummaries={}, deliveries={}",
                    events, sharedSummaries, customSummaries, deliveries);
        } finally {
            MDC.remove("jobRunId");
        }
    }
}
