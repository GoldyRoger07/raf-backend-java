package com.raikiservice.raf.game.web.dto;

import java.time.Instant;

import com.raikiservice.raf.bounty.web.dto.BountyDtos.KeyFound;
import com.raikiservice.raf.game.domain.GameSession;
import com.raikiservice.raf.game.domain.GameSessionStatus;
import com.raikiservice.raf.quiz.domain.GameMode;

/**
 * Resultat d'une partie tel que le voit le joueur : le score, jamais le detail
 * des reponses, qui n'est revele qu'a la cloture du quiz.
 *
 * <p>SOLO : {@code won} indique un sans-faute, et {@code prizeCredits} le prix
 * alors verse (HTG). Le joueur sait s'il a gagne, pas quelle reponse etait fausse.
 * {@code cashbackCredits} : credits rendus pour un quasi sans-faute, null sinon.
 * {@code keyFound} : cle de la chasse gagnee par cette partie, a la fin de celle-ci
 * seulement (null dans l'historique).
 * {@code subscriptionTeaser} : mode abonnement, sans-faute d'un joueur au plan Gratuit
 * pendant une chasse aux cles : l'app l'invite a s'abonner, sans dire si le quiz avait
 * une cle.
 */
public record GameResultResponse(
        Long sessionId,
        Long quizId,
        GameSessionStatus status,
        GameMode gameMode,
        Instant startedAt,
        Instant submittedAt,
        Integer score,
        Integer correctCount,
        Integer answeredCount,
        Integer bestScore,
        boolean won,
        Long prizeHtg,
        Integer cashbackCredits,
        KeyFound keyFound,
        boolean subscriptionTeaser) {

    public static GameResultResponse from(GameSession session, Integer bestScore) {
        return from(session, bestScore, null, false);
    }

    public static GameResultResponse from(GameSession session, Integer bestScore, KeyFound keyFound) {
        return from(session, bestScore, keyFound, false);
    }

    public static GameResultResponse from(GameSession session, Integer bestScore, KeyFound keyFound,
            boolean subscriptionTeaser) {
        return new GameResultResponse(
                session.getId(),
                session.getQuiz().getId(),
                session.getStatus(),
                session.getGameMode(),
                session.getStartedAt(),
                session.getSubmittedAt(),
                session.getScore(),
                session.getCorrectCount(),
                session.getAnsweredCount(),
                bestScore,
                session.isWon(),
                session.isWon() ? session.getPrizeHtg() : null,
                session.getCashbackCredits(),
                keyFound,
                subscriptionTeaser);
    }
}
