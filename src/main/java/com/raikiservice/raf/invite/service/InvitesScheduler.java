package com.raikiservice.raf.invite.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Emails et push des invitations, toutes les 5 minutes, dans l'ordre de priorite choisi au
 * back-office : l'invitation prioritaire part d'abord, la suivante attend l'ecart minimum
 * entre deux invitations ({@link InviteSettings#spacedUntil}).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class InvitesScheduler {

    private final InviteSettings inviteSettings;
    private final FirstSoloInviteScheduler firstSolo;
    private final InstallInviteScheduler install;

    @Scheduled(fixedDelay = 300_000L, initialDelay = 90_000L)
    public void run() {
        for (InviteKind kind : inviteSettings.order()) {
            try {
                switch (kind) {
                    case FIRST_SOLO -> firstSolo.run();
                    case INSTALL -> install.run();
                }
            } catch (RuntimeException e) {
                log.error("Passage des invitations {} interrompu", kind, e);
            }
        }
    }
}
