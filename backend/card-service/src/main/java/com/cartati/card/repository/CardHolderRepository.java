package com.cartati.card.repository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.cartati.card.domain.CardHolder;

public interface CardHolderRepository extends JpaRepository<CardHolder, UUID> {

    boolean existsByUserId(UUID userId);

    /** user_id is UNIQUE: a user is the holder of at most one cardholder record. */
    Optional<CardHolder> findByUserId(UUID userId);

    long countByCreatedAtGreaterThanEqual(Instant from);

    /**
     * The agent's search (CFL-155). All patterns are LIKE patterns, already lower case, with '!' as the
     * escape character.
     *
     * @param name  matched against "first last" and "last first"
     * @param phone matched against the phone number
     * @param pan   matched against the masked number of any of the holder's cards ("%1234"), or a pattern that
     *              matches nothing when the query is not 4 digits
     */
    @Query("""
            SELECT h FROM CardHolder h
            WHERE LOWER(CONCAT(COALESCE(h.firstName, ''), ' ', COALESCE(h.lastName, ''))) LIKE :name ESCAPE '!'
               OR LOWER(CONCAT(COALESCE(h.lastName, ''), ' ', COALESCE(h.firstName, ''))) LIKE :name ESCAPE '!'
               OR h.phoneNumber LIKE :phone ESCAPE '!'
               OR EXISTS (SELECT 1 FROM Card c WHERE c.holderId = h.id AND c.panMasked LIKE :pan ESCAPE '!')
            """)
    Page<CardHolder> search(@Param("name") String name, @Param("phone") String phone, @Param("pan") String pan,
                            Pageable pageable);
}
