package com.cartati.issuer.authorization.repository;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import com.cartati.issuer.authorization.domain.Deposit;

/** Cash deposits (CFL-156): inserted, never updated nor deleted. */
public interface DepositRepository extends JpaRepository<Deposit, UUID> {

    /** The deposit made with this Idempotency-Key, if any: a retried deposit gets the same answer. */
    Optional<Deposit> findByIdempotencyKey(String idempotencyKey);
}
