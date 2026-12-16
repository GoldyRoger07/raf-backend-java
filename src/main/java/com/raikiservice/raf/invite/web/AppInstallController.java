package com.raikiservice.raf.invite.web;

import com.raikiservice.raf.auth.security.UserPrincipal;
import com.raikiservice.raf.invite.service.AppInstallService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** L'app signale qu'elle tourne installee (ecran d'accueil ou application). */
@RestController
@RequestMapping("/api/me/app-install")
@RequiredArgsConstructor
@Tag(name = "Installation de l'app")
public class AppInstallController {

    private final AppInstallService appInstallService;

    public record InstalledRequest(String platform) {
    }

    @PostMapping
    @Operation(summary = "L'app est ouverte installee (android, ios, desktop, native-android, native-ios)")
    public ResponseEntity<Void> installed(@AuthenticationPrincipal UserPrincipal principal,
            @RequestBody(required = false) InstalledRequest request) {
        appInstallService.installed(principal.getId(), request == null ? null : request.platform());
        return ResponseEntity.noContent().build();
    }
}
