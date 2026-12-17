package com.raikiservice.raf.correction.web;

import com.raikiservice.raf.auth.security.UserPrincipal;
import com.raikiservice.raf.correction.service.CorrectionService;
import com.raikiservice.raf.correction.service.CorrectionService.Config;
import com.raikiservice.raf.correction.service.CorrectionService.Overview;
import com.raikiservice.raf.correction.service.CorrectionService.QuizSetting;
import com.raikiservice.raf.correction.service.CorrectionService.SubjectSetting;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Corrections montrees au joueur. Protege par la regle {@code /api/admin/**}. */
@RestController
@RequestMapping("/api/admin/corrections")
@RequiredArgsConstructor
@Tag(name = "Administration - Jeu")
public class AdminCorrectionController {

    private final CorrectionService correctionService;

    @GetMapping
    @Operation(summary = "Corrections : reglages globaux, sujets d'entrainement et quiz solo")
    public Overview get() {
        return correctionService.overview();
    }

    @PutMapping
    @Operation(summary = "Reglages globaux des corrections")
    public Config update(@AuthenticationPrincipal UserPrincipal admin, @Valid @RequestBody ConfigDto request) {
        return correctionService.update(admin.getId(), new Config(request.practiceShowAnswer(),
                request.practiceShowExplanation(), request.soloAnswerFeedback()));
    }

    @PutMapping("/subjects/{categoryId}")
    @Operation(summary = "Bonne reponse et explication d'un sujet d'entrainement (vide = globale)")
    public SubjectSetting updateSubject(@AuthenticationPrincipal UserPrincipal admin, @PathVariable Long categoryId,
            @RequestBody SubjectDto request) {
        return correctionService.setSubject(admin.getId(), categoryId, request.showAnswer(),
                request.showExplanation());
    }

    @PutMapping("/quizzes/{quizId}")
    @Operation(summary = "Juste / faux apres chaque question d'un quiz solo (vide = globale)")
    public QuizSetting updateQuiz(@AuthenticationPrincipal UserPrincipal admin, @PathVariable Long quizId,
            @RequestBody QuizDto request) {
        return correctionService.setQuiz(admin.getId(), quizId, request.answerFeedback());
    }

    public record ConfigDto(@NotNull Boolean practiceShowAnswer, @NotNull Boolean practiceShowExplanation,
            @NotNull Boolean soloAnswerFeedback) {
    }

    public record SubjectDto(Boolean showAnswer, Boolean showExplanation) {
    }

    public record QuizDto(Boolean answerFeedback) {
    }
}
