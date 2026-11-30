/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import com.donatodev.bcm_backend.entity.InviteToken;

public interface InviteTokenRepository extends JpaRepository<InviteToken, UUID> {
    Optional<InviteToken> findByToken(String token);

    /**
     * The organization's invitations still waiting: not accepted, not expired.
     * An invitation belongs to the organization of the responsabile profile it
     * is for (the token itself carries no organization).
     */
    @Query("""
            select t from InviteToken t
            where t.used = false and t.expiryDate > :now
              and t.managerId in (select m.id from Managers m where m.organization.id = :orgId)
            order by t.expiryDate
            """)
    List<InviteToken> findPendingForOrganization(@Param("orgId") UUID orgId, @Param("now") LocalDateTime now);

    /** One invitation, only if it belongs to the organization: another's is "not found". */
    @Query("""
            select t from InviteToken t
            where t.id = :id
              and t.managerId in (select m.id from Managers m where m.organization.id = :orgId)
            """)
    Optional<InviteToken> findByIdInOrganization(@Param("id") UUID id, @Param("orgId") UUID orgId);
}
