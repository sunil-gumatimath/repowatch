package com.ossdigest.repository;

import com.ossdigest.model.DigestDelivery;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface DigestDeliveryRepository extends JpaRepository<DigestDelivery, Long> {
    boolean existsByUserIdAndChannelAndPeriodStartAndStatusIn(
            Long userId,
            DigestDelivery.Channel channel,
            Instant periodStart,
            Collection<DigestDelivery.Status> statuses
    );

    Optional<DigestDelivery> findFirstByUserIdAndChannelAndPeriodStartOrderBySentAtDesc(
            Long userId,
            DigestDelivery.Channel channel,
            Instant periodStart
    );

    long countByUserIdAndChannelAndPeriodStart(
            Long userId,
            DigestDelivery.Channel channel,
            Instant periodStart
    );

    List<DigestDelivery> findByStatusAndSentAtAfter(DigestDelivery.Status status, Instant sentAtAfter);

    long deleteBySentAtBefore(Instant cutoff);
}
