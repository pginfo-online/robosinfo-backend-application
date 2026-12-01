package com.ecommerce.marketplace.identity.repository;

import com.ecommerce.marketplace.identity.model.User;
import com.ecommerce.marketplace.identity.model.UserStatus;
import com.ecommerce.marketplace.identity.model.UserType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface UserRepository extends JpaRepository<User, UUID> {

    Optional<User> findByPhone(String phone);

    Optional<User> findByEmail(String email);

    boolean existsByPhone(String phone);

    boolean existsByEmail(String email);

    long countByStatus(UserStatus status);

    long countByUserType(UserType userType);

    long countByCreatedAtBetween(Instant from, Instant to);

    @Query("""
        SELECT u FROM User u
        WHERE (:status IS NULL OR u.status = :status)
          AND (:userType IS NULL OR u.userType = :userType)
          AND (:search IS NULL OR LOWER(COALESCE(u.name, '')) LIKE LOWER(CONCAT('%', CAST(:search AS string), '%'))
               OR LOWER(COALESCE(u.email, '')) LIKE LOWER(CONCAT('%', CAST(:search AS string), '%'))
               OR u.phone LIKE CONCAT('%', CAST(:search AS string), '%'))
        """)
    Page<User> searchUsers(
        @Param("status") UserStatus status,
        @Param("userType") UserType userType,
        @Param("search") String search,
        Pageable pageable
    );

    @Query("SELECT DISTINCT u FROM User u JOIN u.roles r WHERE r.role IN :roles")
    Page<User> findByRolesIn(@Param("roles") Collection<String> roles, Pageable pageable);

    @Query("SELECT DISTINCT u FROM User u JOIN u.roles r WHERE r.role IN :roles")
    List<User> findAllByRolesIn(@Param("roles") Collection<String> roles);
}
