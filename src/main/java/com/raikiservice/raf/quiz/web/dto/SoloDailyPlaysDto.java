package com.raikiservice.raf.quiz.web.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

/**
 * Parties par joueur, par sujet et par jour sur un quiz solo : null = valeur globale
 * (ecran App joueur), 0 = illimite, 1 a 100 = limite propre au quiz.
 */
public record SoloDailyPlaysDto(
        @Min(value = 0, message = "Le nombre de parties ne peut pas etre negatif.")
        @Max(value = 100, message = "Au plus 100 parties par jour, ou illimite.")
        Integer plays) {
}
