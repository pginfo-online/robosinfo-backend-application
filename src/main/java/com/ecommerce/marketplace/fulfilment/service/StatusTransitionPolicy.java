package com.ecommerce.marketplace.fulfilment.service;

import com.ecommerce.marketplace.common.exception.BusinessRuleException;
import com.ecommerce.marketplace.common.exception.ForbiddenException;
import com.ecommerce.marketplace.fulfilment.model.ActorRole;
import com.ecommerce.marketplace.fulfilment.model.FulfilmentStatus;
import com.ecommerce.marketplace.fulfilment.model.FulfilmentType;
import org.springframework.stereotype.Component;

import java.util.*;

import static com.ecommerce.marketplace.fulfilment.model.FulfilmentStatus.*;

/**
 * The single rule book for who may move an item/shipment from one fulfilment status to another. Every status change
 * (seller, warehouse, delivery partner, customer, admin, system sync) is checked here before it is applied.
 *
 * <ul>
 *   <li>SELLER (own seller-fulfilled items): PLACED → PACKED → SHIPPED (tracking) → IN_TRANSIT → OUT_FOR_DELIVERY → DELIVERED | FAILED (reason)</li>
 *   <li>WAREHOUSE_STAFF (own warehouse): PLACED → PICKED → PACKED (scanner) → SHIPPED/dispatched (tracking) → IN_TRANSIT → … same</li>
 *   <li>DELIVERY_PARTNER (assigned only): pickup → SHIPPED → OUT_FOR_DELIVERY → DELIVERED (OTP) | FAILED</li>
 *   <li>CUSTOMER: cancel before SHIPPED. ADMIN: any structurally valid transition, reason required.</li>
 *   <li>FAILED → OUT_FOR_DELIVERY | RETURNED. DELIVERED, RETURNED and CANCELLED are final.</li>
 * </ul>
 */
@Component
public class StatusTransitionPolicy {

    public enum Requirement { TRACKING, REASON, OTP, SCAN }

    public record Allowed(FulfilmentStatus to, Set<Requirement> requires) {}

    private static final Map<FulfilmentType, Map<FulfilmentStatus, Set<FulfilmentStatus>>> FLOW = new EnumMap<>(FulfilmentType.class);
    private static final Map<ActorRole, Map<FulfilmentType, Map<FulfilmentStatus, Map<FulfilmentStatus, Set<Requirement>>>>> RULES = new EnumMap<>(ActorRole.class);

    static {
        for (FulfilmentType t : FulfilmentType.values()) {
            Map<FulfilmentStatus, Set<FulfilmentStatus>> f = new EnumMap<>(FulfilmentStatus.class);
            if (t == FulfilmentType.SELLER) {
                f.put(PLACED, EnumSet.of(PACKED, CANCELLED));
            } else {
                f.put(PLACED, EnumSet.of(PICKED, CANCELLED));
                f.put(PICKED, EnumSet.of(PACKED, CANCELLED));
            }
            f.put(PACKED, EnumSet.of(SHIPPED, CANCELLED));
            f.put(SHIPPED, EnumSet.of(IN_TRANSIT, OUT_FOR_DELIVERY));   // OUT_FOR_DELIVERY directly: delivery partner / admin
            f.put(IN_TRANSIT, EnumSet.of(OUT_FOR_DELIVERY, FAILED));
            f.put(OUT_FOR_DELIVERY, EnumSet.of(DELIVERED, FAILED));
            f.put(FAILED, EnumSet.of(OUT_FOR_DELIVERY, RETURNED));
            FLOW.put(t, f);
        }

        // Courier steps shared by the seller (own items) and warehouse staff (own warehouse) after dispatch.
        Map<FulfilmentStatus, Map<FulfilmentStatus, Set<Requirement>>> courier = new EnumMap<>(FulfilmentStatus.class);
        courier.put(SHIPPED, Map.of(IN_TRANSIT, none()));
        courier.put(IN_TRANSIT, Map.of(OUT_FOR_DELIVERY, none(), FAILED, req(Requirement.REASON)));
        courier.put(OUT_FOR_DELIVERY, Map.of(DELIVERED, none(), FAILED, req(Requirement.REASON)));
        courier.put(FAILED, Map.of(OUT_FOR_DELIVERY, none(), RETURNED, req(Requirement.REASON)));

        Map<FulfilmentStatus, Map<FulfilmentStatus, Set<Requirement>>> seller = new EnumMap<>(courier);
        seller.put(PLACED, Map.of(PACKED, none(), CANCELLED, none()));
        seller.put(PACKED, Map.of(SHIPPED, req(Requirement.TRACKING), CANCELLED, none()));
        // Warehouse-fulfilled items: the seller may withdraw one before the warehouse starts on it, and once the warehouse
        // has handed it to the courier the seller can record the courier steps too. Picking/packing stays with the scanner.
        rule(ActorRole.SELLER, FulfilmentType.SELLER, seller);
        Map<FulfilmentStatus, Map<FulfilmentStatus, Set<Requirement>>> sellerOnWarehouse = new EnumMap<>(courier);
        sellerOnWarehouse.put(PLACED, Map.of(CANCELLED, none()));
        rule(ActorRole.SELLER, FulfilmentType.WAREHOUSE, sellerOnWarehouse);

        Map<FulfilmentStatus, Map<FulfilmentStatus, Set<Requirement>>> warehouse = new EnumMap<>(courier);
        warehouse.put(PLACED, Map.of(PICKED, req(Requirement.SCAN)));
        warehouse.put(PICKED, Map.of(PACKED, req(Requirement.SCAN)));
        warehouse.put(PACKED, Map.of(SHIPPED, req(Requirement.TRACKING)));
        rule(ActorRole.WAREHOUSE_STAFF, FulfilmentType.WAREHOUSE, warehouse);

        Map<FulfilmentStatus, Map<FulfilmentStatus, Set<Requirement>>> partner = new EnumMap<>(FulfilmentStatus.class);
        partner.put(PACKED, Map.of(SHIPPED, none()));                       // pickup from the seller / warehouse
        partner.put(SHIPPED, Map.of(OUT_FOR_DELIVERY, none()));
        partner.put(OUT_FOR_DELIVERY, Map.of(DELIVERED, req(Requirement.OTP), FAILED, req(Requirement.REASON)));
        partner.put(FAILED, Map.of(OUT_FOR_DELIVERY, none()));             // re-attempt
        rule(ActorRole.DELIVERY_PARTNER, FulfilmentType.SELLER, partner);
        rule(ActorRole.DELIVERY_PARTNER, FulfilmentType.WAREHOUSE, partner);

        for (FulfilmentType t : FulfilmentType.values()) {
            Map<FulfilmentStatus, Map<FulfilmentStatus, Set<Requirement>>> customer = new EnumMap<>(FulfilmentStatus.class);
            for (FulfilmentStatus from : List.of(PLACED, PICKED, PACKED)) {
                if (FLOW.get(t).containsKey(from)) customer.put(from, Map.of(CANCELLED, none()));
            }
            rule(ActorRole.CUSTOMER, t, customer);

            Map<FulfilmentStatus, Map<FulfilmentStatus, Set<Requirement>>> admin = new EnumMap<>(FulfilmentStatus.class);
            Map<FulfilmentStatus, Map<FulfilmentStatus, Set<Requirement>>> system = new EnumMap<>(FulfilmentStatus.class);
            FLOW.get(t).forEach((from, tos) -> {
                Map<FulfilmentStatus, Set<Requirement>> a = new EnumMap<>(FulfilmentStatus.class);
                Map<FulfilmentStatus, Set<Requirement>> s = new EnumMap<>(FulfilmentStatus.class);
                tos.forEach(to -> { a.put(to, req(Requirement.REASON)); s.put(to, none()); });
                admin.put(from, a);
                system.put(from, s);
            });
            rule(ActorRole.ADMIN, t, admin);
            rule(ActorRole.SYSTEM, t, system);
        }
    }

    /**
     * Checks a transition and returns what it needs (tracking, reason, OTP, scanner). Throws 409 for a final status, a
     * structurally invalid or skipped step, and 403 when this role may not change this status at all.
     */
    public Set<Requirement> check(ActorRole role, FulfilmentType type, FulfilmentStatus from, FulfilmentStatus to) {
        if (from.isFinal()) {
            throw new BusinessRuleException("This is already " + label(from) + " and can't change any more", "STATUS_FINAL");
        }
        if (from == to) {
            throw new BusinessRuleException("This is already " + label(from), "NO_STATUS_CHANGE");
        }
        Map<FulfilmentStatus, Set<Requirement>> mine = rules(role, type).get(from);
        boolean everAllowed = rules(role, type).values().stream().anyMatch(m -> m.containsKey(to));
        if (mine == null || mine.isEmpty() || !everAllowed) {
            // this role never sets this status (or can't touch the item at this stage): wrong role
            throw new ForbiddenException("You can't mark this " + label(to) + " while it is " + label(from), "TRANSITION_NOT_ALLOWED_FOR_ROLE");
        }
        Set<Requirement> requires = mine.get(to);
        if (requires == null) {
            String next = String.join(", ", mine.keySet().stream().map(StatusTransitionPolicy::label).toList());
            throw new BusinessRuleException("Can't move from " + label(from) + " to " + label(to) + ". Next step: " + next, "INVALID_TRANSITION");
        }
        return requires;
    }

    /** What this role may do next from {@code from} (empty when nothing). */
    public List<Allowed> allowed(ActorRole role, FulfilmentType type, FulfilmentStatus from) {
        if (from.isFinal()) return List.of();
        Map<FulfilmentStatus, Set<Requirement>> mine = rules(role, type).getOrDefault(from, Map.of());
        return mine.entrySet().stream()
            .sorted(Map.Entry.comparingByKey())
            .map(e -> new Allowed(e.getKey(), e.getValue()))
            .toList();
    }

    public static String label(FulfilmentStatus s) {
        return s.name().toLowerCase(Locale.ROOT).replace('_', ' ');
    }

    private static Map<FulfilmentStatus, Map<FulfilmentStatus, Set<Requirement>>> rules(ActorRole role, FulfilmentType type) {
        return RULES.getOrDefault(role, Map.of()).getOrDefault(type, Map.of());
    }

    private static void rule(ActorRole role, FulfilmentType type, Map<FulfilmentStatus, Map<FulfilmentStatus, Set<Requirement>>> edges) {
        // never allow an edge the structural flow doesn't have (keeps every role inside the state machines)
        edges.forEach((from, tos) -> tos.keySet().forEach(to -> {
            if (!FLOW.get(type).getOrDefault(from, Set.of()).contains(to)) {
                throw new IllegalStateException("Rule " + role + " " + type + " " + from + "->" + to + " is outside the flow");
            }
        }));
        RULES.computeIfAbsent(role, r -> new EnumMap<>(FulfilmentType.class)).put(type, edges);
    }

    private static Set<Requirement> none() {
        return EnumSet.noneOf(Requirement.class);
    }

    private static Set<Requirement> req(Requirement r) {
        return EnumSet.of(r);
    }
}
