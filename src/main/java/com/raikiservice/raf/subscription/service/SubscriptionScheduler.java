package com.raikiservice.raf.subscription.service;

import java.time.Instant;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Echeances des abonnements, toutes les 5 minutes : rappels avant l'echeance, puis
 * renouvellements ou retours au plan Gratuit. Chaque joueur dans sa propre transaction :
 * un echec n'empeche pas les autres. Mode abonnement coupe : rien n'est fait (les
 * echeances seront traitees a la reouverture, sans prelevement au-dela de 7 jours).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SubscriptionScheduler {

    private final SubscriptionService subscriptionService;

    @Scheduled(fixedDelay = 300_000L, initialDelay = 60_000L)
    public void run() {
        if (!subscriptionService.enabled()) {
            return;
        }
        Instant now = Instant.now();
        for (Long userId : subscriptionService.reminderUserIds(now)) {
            try {
                subscriptionService.remind(userId);
            } catch (RuntimeException e) {
                log.error("Rappel d'abonnement du joueur {} impossible", userId, e);
            }
        }
        for (Long userId : subscriptionService.dueUserIds(now)) {
            try {
                subscriptionService.processEnd(userId);
            } catch (RuntimeException e) {
                log.error("Echeance d'abonnement du joueur {} impossible", userId, e);
            }
        }
    }
}
