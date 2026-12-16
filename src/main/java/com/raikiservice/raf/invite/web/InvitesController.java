package com.raikiservice.raf.invite.web;

import com.raikiservice.raf.auth.security.UserPrincipal;
import com.raikiservice.raf.invite.service.InstallInviteService;
import com.raikiservice.raf.invite.service.InstallInviteService.Channel;
import com.raikiservice.raf.invite.service.InvitesService;
import com.raikiservice.raf.invite.service.InvitesService.PlayerInvites;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Fenetres d'invitation de l'app joueur : toutes les invitations et leur ordre en une
 * demande, et le suivi de l'invitation a installer l'app.
 */
@RestController
@RequestMapping("/api/me")
@RequiredArgsConstructor
@Tag(name = "Invitations")
public class InvitesController {

    private final InvitesService invitesService;
    private final InstallInviteService installInviteService;

    public record ClickRequest(Channel channel) {
    }

    @GetMapping("/invites")
    @Operation(summary = "Invitations a afficher et ordre de priorite (une fenetre a la fois)")
    public PlayerInvites invites(@AuthenticationPrincipal UserPrincipal principal) {
        return invitesService.forPlayer(principal.getId());
    }

    @PostMapping("/install-invite/shown")
    @Operation(summary = "La fenetre d'installation vient de s'afficher")
    public ResponseEntity<Void> shown(@AuthenticationPrincipal UserPrincipal principal) {
        installInviteService.popupShown(principal.getId());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/install-invite/dismissed")
    @Operation(summary = "La fenetre d'installation a ete fermee : le delai de reapparition commence")
    public ResponseEntity<Void> dismissed(@AuthenticationPrincipal UserPrincipal principal) {
        installInviteService.popupDismissed(principal.getId());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/install-invite/click")
    @Operation(summary = "Invitation a installer suivie depuis la fenetre, l'email ou le push")
    public ResponseEntity<Void> click(@AuthenticationPrincipal UserPrincipal principal,
            @RequestBody ClickRequest request) {
        installInviteService.clicked(principal.getId(), request == null ? null : request.channel());
        return ResponseEntity.noContent().build();
    }
}
