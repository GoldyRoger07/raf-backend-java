package com.raikiservice.raf.fraud.service;

/**
 * Durcissement d'une partie solo pour un joueur suspecte de fraude, en pourcentages.
 *
 * <p>Arrondis toujours contre le joueur : prix au credit superieur, secondes a l'entier
 * inferieur (au moins 1), questions a l'entier superieur. Un quiz gratuit reste gratuit.
 *
 * <p>{@code dailyPlays} : parties par sujet et par jour au plus ; 0 = pas de plafond
 * propre au profil. La limite du quiz s'applique aussi : la plus basse l'emporte.
 */
public record SoloAdjustment(int priceIncreasePercent, int durationDecreasePercent,
        int questionsIncreasePercent, int dailyPlays) {

    public static final int MAX_PRICE_INCREASE = 200;
    public static final int MAX_DURATION_DECREASE = 80;
    public static final int MAX_QUESTIONS_INCREASE = 100;
    public static final int DEFAULT_DAILY_PLAYS = 1;

    /** Sans plafond de parties precise : celui par defaut d'un profil (1). */
    public SoloAdjustment(int priceIncreasePercent, int durationDecreasePercent, int questionsIncreasePercent) {
        this(priceIncreasePercent, durationDecreasePercent, questionsIncreasePercent, DEFAULT_DAILY_PLAYS);
    }

    /** Valeur par valeur, la plus severe des deux. */
    public SoloAdjustment harshest(SoloAdjustment other) {
        return new SoloAdjustment(
                Math.max(priceIncreasePercent, other.priceIncreasePercent),
                Math.max(durationDecreasePercent, other.durationDecreasePercent),
                Math.max(questionsIncreasePercent, other.questionsIncreasePercent),
                stricterLimit(dailyPlays, other.dailyPlays));
    }

    public int price(int credits) {
        return ceilPercent(credits, 100 + priceIncreasePercent);
    }

    public int questionSeconds(int seconds) {
        return Math.max(1, seconds * (100 - durationDecreasePercent) / 100);
    }

    public int questions(int count) {
        return ceilPercent(count, 100 + questionsIncreasePercent);
    }

    /** Limite de parties par jour, une fois le plafond du profil applique (0 = illimite). */
    public int dailyPlays(int limit) {
        return stricterLimit(limit, dailyPlays);
    }

    /** La plus basse de deux limites de parties, 0 valant « illimite ». */
    public static int stricterLimit(int a, int b) {
        if (a <= 0) {
            return Math.max(b, 0);
        }
        if (b <= 0) {
            return a;
        }
        return Math.min(a, b);
    }

    private static int ceilPercent(int value, int percent) {
        return (int) ((value * (long) percent + 99) / 100);
    }
}
