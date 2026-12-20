package com.cartati.issuer.authorization.repository;

import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import com.cartati.issuer.authorization.domain.AccountClosure;

/** Closed prepaid accounts (CFL-123), keyed by the account: inserted, never updated nor deleted. */
public interface AccountClosureRepository extends JpaRepository<AccountClosure, UUID> {
}
