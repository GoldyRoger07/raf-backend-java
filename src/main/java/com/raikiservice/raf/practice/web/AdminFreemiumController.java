package com.raikiservice.raf.practice.web;

import java.util.List;

import com.raikiservice.raf.auth.security.UserPrincipal;
import com.raikiservice.raf.practice.service.FreemiumService;
import com.raikiservice.raf.practice.service.FreemiumService.Config;
import com.raikiservice.raf.practice.service.FreemiumService.QuizChoice;
import com.raikiservice.raf.practice.service.FreemiumService.Stats;
import com.raikiservice.raf.practice.service.FreemiumService.SubjectSetting;
import com.raikiservice.raf.practice.service.PracticeService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Freemium : l'entrainement gratuit relie aux quiz solo payants. Protege par la regle
 * {@code /api/admin/**} ; chaque reglage change est trace.
 */
@RestController
@RequestMapping("/api/admin/freemium")
@RequiredArgsConstructor
@Tag(name = "Administration - Jeu")
public class AdminFreemiumController {

    private final FreemiumService freemiumService;

    @GetMapping
    @Operation(summary = "Freemium : interrupteur, rappel apres N entrainements, entrainements par jour, "
            + "questions par entrainement")
    public Config get() {
        return freemiumService.config();
    }

    @PutMapping
    @Operation(summary = "Regler le freemium")
    public Config update(@AuthenticationPrincipal UserPrincipal admin, @Valid @RequestBody ConfigDto request) {
        return freemiumService.setConfig(admin.getId(),
                new Config(request.enabled(), request.reminderAfter(), request.dailyLimit(),
                        request.questions()));
    }

    @GetMapping("/subjects")
    @Operation(summary = "Sujets d'entrainement : limite propre, questions par partie et quiz solo relie")
    public List<SubjectSetting> subjects() {
        return freemiumService.subjects();
    }

    @GetMapping("/quizzes")
    @Operation(summary = "Quiz solo qu'on peut relier a un sujet d'entrainement")
    public List<QuizChoice> quizzes() {
        return freemiumService.quizChoices();
    }

    @PutMapping("/subjects/{categoryId}")
    @Operation(summary = "Limite propre et questions par partie (vide = globale), quiz solo relie "
            + "(vide = aucun) d'un sujet")
    public SubjectSetting updateSubject(@AuthenticationPrincipal UserPrincipal admin, @PathVariable Long categoryId,
            @Valid @RequestBody SubjectDto request) {
        return freemiumService.setSubject(admin.getId(), categoryId, request.dailyLimit(), request.questions(),
                request.quizId());
    }

    @GetMapping("/stats")
    @Operation(summary = "Freemium : joueurs gratuits, conversion globale et par sujet, effet des rappels")
    public Stats stats(@RequestParam(defaultValue = "30") int days) {
        return freemiumService.stats(days);
    }

    public record ConfigDto(
            @NotNull Boolean enabled,
            @NotNull @Min(1) @Max(FreemiumService.MAX_REMINDER_AFTER) Integer reminderAfter,
            @NotNull @Min(1) @Max(PracticeService.MAX_DAILY_LIMIT) Integer dailyLimit,
            @NotNull @Min(PracticeService.MIN_QUESTIONS) @Max(PracticeService.MAX_QUESTIONS) Integer questions) {
    }

    public record SubjectDto(@Min(1) @Max(PracticeService.MAX_DAILY_LIMIT) Integer dailyLimit,
            @Min(PracticeService.MIN_QUESTIONS) @Max(PracticeService.MAX_QUESTIONS) Integer questions,
            Long quizId) {
    }
}
