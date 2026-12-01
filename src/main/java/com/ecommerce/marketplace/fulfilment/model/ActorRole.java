package com.ecommerce.marketplace.fulfilment.model;

/** Who made a status change; resolved from the security context and ownership, never from the request. */
public enum ActorRole { CUSTOMER, SELLER, WAREHOUSE_STAFF, DELIVERY_PARTNER, ADMIN, SYSTEM }
