package com.raikiservice.raf.invite.web;

import com.raikiservice.raf.auth.security.UserPrincipal;
import com.raikiservice.raf.invite.service.FirstSoloInviteService;
import com.raikiservice.raf.invite.service.FirstSoloInviteService.Channel;
import com.raikiservice.raf.invite.service.FirstSoloInviteService.PlayerInvite;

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

/** Fenetre « Ton premier quiz solo t'attend » de l'app joueur. */
@RestController
@RequestMapping("/api/me/first-solo-invite")
@RequiredArgsConstructor
@Tag(name = "Invitation au premier quiz solo")
public class FirstSoloInviteController {

    private final FirstSoloInviteService inviteService;

    public record ShownRequest(Long quizId) {
    }

    public record ClickRequest(Channel channel) {
    }

    @GetMapping
    @Operation(summary = "Invitation a afficher (maintenant ou apres waitSeconds) ; 204 si le joueur n'est pas concerne")
    public ResponseEntity<PlayerInvite> get(@AuthenticationPrincipal UserPrincipal principal) {
        return inviteService.forPlayer(principal.getId()).map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @PostMapping("/shown")
    @Operation(summary = "La fenetre vient de s'afficher")
    public ResponseEntity<Void> shown(@AuthenticationPrincipal UserPrincipal principal,
            @RequestBody(required = false) ShownRequest request) {
        inviteService.popupShown(principal.getId(), request == null ? null : request.quizId());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/dismissed")
    @Operation(summary = "La fenetre a ete fermee sans jouer : le delai de reapparition commence")
    public ResponseEntity<Void> dismissed(@AuthenticationPrincipal UserPrincipal principal) {
        inviteService.popupDismissed(principal.getId());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/click")
    @Operation(summary = "Fiche du quiz ouverte depuis la fenetre, l'email ou le push")
    public ResponseEntity<Void> click(@AuthenticationPrincipal UserPrincipal principal,
            @RequestBody ClickRequest request) {
        inviteService.clicked(principal.getId(), request == null ? null : request.channel());
        return ResponseEntity.noContent().build();
    }
}
