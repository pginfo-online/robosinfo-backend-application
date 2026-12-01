package com.ecommerce.marketplace.order.model;

import java.util.EnumSet;
import java.util.Set;

public enum OrderItemStatus {
    CREATED,
    CONFIRMED,
    PROCESSING,
    SHIPPED,
    DELIVERED,
    CANCELLED,
    RETURNED;

    /** Allowed item transitions. Terminal: CANCELLED, RETURNED. */
    public Set<OrderItemStatus> next() {
        return switch (this) {
            case CREATED -> EnumSet.of(CONFIRMED, PROCESSING, CANCELLED);
            case CONFIRMED -> EnumSet.of(PROCESSING, CANCELLED);
            case PROCESSING -> EnumSet.of(SHIPPED, CANCELLED);
            case SHIPPED -> EnumSet.of(DELIVERED, RETURNED);
            case DELIVERED -> EnumSet.of(RETURNED);
            case CANCELLED, RETURNED -> EnumSet.noneOf(OrderItemStatus.class);
        };
    }

    public boolean canTransitionTo(OrderItemStatus target) {
        return next().contains(target);
    }
}
