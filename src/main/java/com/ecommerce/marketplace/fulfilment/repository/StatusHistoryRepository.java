package com.ecommerce.marketplace.fulfilment.repository;

import com.ecommerce.marketplace.fulfilment.model.StatusHistory;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface StatusHistoryRepository extends JpaRepository<StatusHistory, UUID> {
    List<StatusHistory> findByOrderIdOrderByCreatedAtAscIdAsc(UUID orderId);
}
