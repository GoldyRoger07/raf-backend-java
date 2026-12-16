package com.raikiservice.raf.invite.web;

import com.raikiservice.raf.auth.security.UserPrincipal;
import com.raikiservice.raf.invite.service.InstallInviteService;
import com.raikiservice.raf.invite.service.InvitesService;
import com.raikiservice.raf.invite.service.InvitesService.OrderRequest;
import com.raikiservice.raf.invite.service.InvitesService.Overview;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Ecran « Invitations » : vue d'ensemble, ordre de priorite, ecart entre deux envois, et
 * reglages de l'invitation a installer l'app (celle du premier quiz solo garde
 * /api/admin/first-solo-invite). ADMIN et SUPER_ADMIN ; trace au journal d'audit.
 */
@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
@Tag(name = "Administration - Invitations")
public class AdminInvitesController {

    private final InvitesService invitesService;
    private final InstallInviteService installInviteService;

    @GetMapping("/invites")
    @Operation(summary = "Invitations : etat, resultats, ordre de priorite et ecart entre deux envois")
    public Overview overview() {
        return invitesService.overview();
    }

    @PutMapping("/invites")
    @Operation(summary = "Modifier l'ordre de priorite et l'ecart entre deux envois (trace au journal d'audit)")
    public Overview update(@AuthenticationPrincipal UserPrincipal admin, @RequestBody OrderRequest request) {
        return invitesService.update(admin.getId(), request);
    }

    @GetMapping("/install-invite")
    @Operation(summary = "Reglages et statistiques de l'invitation a installer l'app")
    public InstallInviteService.ConfigView installInvite() {
        return installInviteService.view();
    }

    @PutMapping("/install-invite")
    @Operation(summary = "Modifier l'invitation a installer l'app (trace au journal d'audit)")
    public InstallInviteService.ConfigView updateInstallInvite(@AuthenticationPrincipal UserPrincipal admin,
            @RequestBody InstallInviteService.Config config) {
        return installInviteService.update(admin.getId(), config);
    }
}
