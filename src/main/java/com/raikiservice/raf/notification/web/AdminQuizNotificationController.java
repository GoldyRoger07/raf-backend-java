package com.raikiservice.raf.notification.web;

import com.raikiservice.raf.auth.security.UserPrincipal;
import com.raikiservice.raf.notification.service.QuizOpeningNotifier;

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
 * Annonce automatique d'un nouveau quiz aux joueurs : envoi, canaux et textes, pour les
 * quiz solo et de groupe. ADMIN et SUPER_ADMIN (regle de /api/admin/**) ; chaque
 * modification est tracee au journal d'audit.
 */
@RestController
@RequestMapping("/api/admin/quiz-notifications")
@RequiredArgsConstructor
@Tag(name = "Administration - Annonce des nouveaux quiz")
public class AdminQuizNotificationController {

    private final QuizOpeningNotifier quizOpeningNotifier;

    @GetMapping
    @Operation(summary = "Reglages de l'annonce d'un nouveau quiz (solo, groupe)")
    public QuizOpeningNotifier.ConfigView get() {
        return quizOpeningNotifier.view();
    }

    @PutMapping
    @Operation(summary = "Modifier l'annonce d'un nouveau quiz (trace au journal d'audit)")
    public QuizOpeningNotifier.ConfigView update(@AuthenticationPrincipal UserPrincipal admin,
            @RequestBody QuizOpeningNotifier.Config config) {
        return quizOpeningNotifier.update(admin.getId(), config);
    }
}
