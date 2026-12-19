package com.cartati.card.repository;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import com.cartati.card.domain.WalletProvision;

public interface WalletProvisionRepository extends JpaRepository<WalletProvision, UUID> {

    List<WalletProvision> findByCardIdAndStatus(UUID cardId, String status);
}
