package com.cartati.card.repository;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.cartati.card.domain.HolderECode;

import jakarta.persistence.LockModeType;

public interface HolderECodeRepository extends JpaRepository<HolderECode, UUID> {

    /**
     * The e-code row, locked until the end of the transaction: two tries sent at the same time are checked one
     * after the other, so parallel requests cannot get past the limit of 5 wrong tries.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT e FROM HolderECode e WHERE e.holderId = :holderId")
    Optional<HolderECode> lockByHolderId(@Param("holderId") UUID holderId);
}
