package com.raikiservice.raf.invite.service;

import java.util.ArrayList;
import java.util.List;

import com.raikiservice.raf.common.error.ApiException;
import com.raikiservice.raf.common.error.ErrorCode;
import com.raikiservice.raf.invite.service.FirstSoloInviteService.PlayerInvite;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Vue d'ensemble des invitations (ecran « Invitations » du back-office) et invitations du
 * joueur pour l'app, avec l'ordre de priorite : l'app n'ouvre qu'une fenetre a la fois, la
 * premiere invitation due dans cet ordre.
 */
@Service
@RequiredArgsConstructor
public class InvitesService {

    private final InviteSettings inviteSettings;
    private final FirstSoloInviteService firstSolo;
    private final InstallInviteService install;

    /**
     * Une invitation dans la liste du back-office.
     *
     * @param invited joueurs qui ont recu au moins une invitation
     * @param converted joueurs qui ont fait ce qui etait demande apres leur invitation
     */
    public record Summary(InviteKind kind, String label, boolean enabled, long invited, long converted,
            double conversionPercent, long waitingPlayers) {
    }

    public record Overview(List<InviteKind> order, int gapHours, int gapHoursMax, List<Summary> invites) {
    }

    public record OrderRequest(List<InviteKind> order, int gapHours) {
    }

    /** Ce que l'app peut afficher ; null quand le joueur n'est pas concerne. */
    public record PlayerInvites(List<InviteKind> order, PlayerInvite firstSolo,
            InstallInviteService.PlayerInvite install) {
    }

    @Transactional(readOnly = true)
    public Overview overview() {
        List<Summary> summaries = new ArrayList<>();
        for (InviteKind kind : inviteSettings.order()) {
            summaries.add(switch (kind) {
                case FIRST_SOLO -> {
                    FirstSoloInviteService.ConfigView v = firstSolo.view();
                    yield new Summary(kind, kind.label(), v.config().enabled(), v.stats().invited(),
                            v.stats().playedAfter(), v.stats().conversionPercent(), v.waitingPlayers());
                }
                case INSTALL -> {
                    InstallInviteService.ConfigView v = install.view();
                    yield new Summary(kind, kind.label(), v.config().enabled(), v.stats().invited(),
                            v.stats().installedAfter(), v.stats().conversionPercent(), v.waitingPlayers());
                }
            });
        }
        return new Overview(inviteSettings.order(), inviteSettings.gapHours(), InviteSettings.GAP_HOURS_MAX,
                summaries);
    }

    @Transactional
    public Overview update(Long adminId, OrderRequest request) {
        if (request == null) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Reglages incomplets.");
        }
        inviteSettings.update(adminId, request.order(), request.gapHours());
        return overview();
    }

    @Transactional(readOnly = true)
    public PlayerInvites forPlayer(Long userId) {
        return new PlayerInvites(inviteSettings.order(), firstSolo.forPlayer(userId).orElse(null),
                install.forPlayer(userId).orElse(null));
    }
}
