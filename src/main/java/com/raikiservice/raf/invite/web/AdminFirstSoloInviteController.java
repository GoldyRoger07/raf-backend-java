package com.raikiservice.raf.invite.web;

import com.raikiservice.raf.auth.security.UserPrincipal;
import com.raikiservice.raf.invite.service.FirstSoloInviteService;
import com.raikiservice.raf.invite.service.FirstSoloInviteService.Config;
import com.raikiservice.raf.invite.service.FirstSoloInviteService.ConfigView;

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
 * Invitation au premier quiz solo : reglages et statistiques. ADMIN et SUPER_ADMIN
 * (regle de /api/admin/**) ; chaque modification est tracee au journal d'audit.
 */
@RestController
@RequestMapping("/api/admin/first-solo-invite")
@RequiredArgsConstructor
@Tag(name = "Administration - Invitation au premier quiz solo")
public class AdminFirstSoloInviteController {

    private final FirstSoloInviteService inviteService;

    @GetMapping
    @Operation(summary = "Reglages, quiz possibles et statistiques de l'invitation")
    public ConfigView get() {
        return inviteService.view();
    }

    @PutMapping
    @Operation(summary = "Modifier l'invitation au premier quiz solo (trace au journal d'audit)")
    public ConfigView update(@AuthenticationPrincipal UserPrincipal admin, @RequestBody Config config) {
        return inviteService.update(admin.getId(), config);
    }
}
