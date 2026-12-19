package com.cartati.card.domain;

/**
 * Identification level of a prepaid card's holder (cahier §4: "plafond selon le niveau d'identification").
 * It decides the card's maximum balance (cartati.card.prepaid in application.yml).
 * <ul>
 *   <li>ANONYMOUS: holder not identified, low ceiling.</li>
 *   <li>VERIFIED: identity checked by the agent, higher ceiling.</li>
 * </ul>
 */
public enum KycLevel {
    ANONYMOUS, VERIFIED
}
