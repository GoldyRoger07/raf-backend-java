package com.raikiservice.raf.subscription.service;

/**
 * Un joueur vient de prendre (ou de recevoir) un plan qui donne droit a la chasse aux cles.
 * Ecoute apres le commit : un joueur qui avait deja toutes les cles, en pause, peut gagner.
 */
public record SubscriptionActivatedEvent(Long userId, String planCode) {
}
