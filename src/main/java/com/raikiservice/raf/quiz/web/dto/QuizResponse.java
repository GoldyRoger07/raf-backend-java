package com.raikiservice.raf.quiz.web.dto;

import java.time.Instant;
import java.util.List;

import com.raikiservice.raf.fraud.service.SoloAdjustment;
import com.raikiservice.raf.quiz.domain.GameMode;
import com.raikiservice.raf.quiz.domain.PlayMode;
import com.raikiservice.raf.quiz.domain.Quiz;
import com.raikiservice.raf.quiz.domain.QuizReward;
import com.raikiservice.raf.quiz.domain.QuizStatus;
import com.raikiservice.raf.quiz.domain.QuizTopic;
import com.raikiservice.raf.quiz.domain.TopicMode;

/**
 * Vue d'un quiz. Construite dans la transaction : toutes les relations sont paresseuses.
 *
 * <p>En SOLO, {@code ticketPriceCredits} est le prix d'une partie et
 * {@code soloPrizeHtg} le prix d'un sans-faute ; les champs propres au
 * groupe (seuil, recompenses, sujets soumis au vote) sont sans objet.
 */
public record QuizResponse(
        Long id,
        String title,
        String slug,
        String description,
        String themeLabel,
        String bannerUrl,
        /** Pour que le back-office garde la banniere en modifiant le quiz. */
        Long bannerMediaId,
        QuizStatus status,
        GameMode gameMode,
        TopicMode topicMode,
        Long selectedCategoryId,
        String selectedCategoryName,
        int ticketPriceCredits,
        long ticketPriceHtg,
        /** Ticket ou partie offerts (prix a 0). */
        boolean free,
        /** Quiz de test : visible du staff et des comptes de test seulement. */
        boolean test,
        /** Masque aux joueurs : hors des listes, ferme aux nouvelles entrees. */
        boolean hidden,
        int minPlayers,
        Integer maxTicketsTotal,
        Integer maxTicketsPerPlayer,
        PlayMode playMode,
        int questionDurationSeconds,
        int questionsPerGame,
        int pointsPerCorrect,
        Long soloPrizeHtg,
        /** Solo : fermeture automatique au premier sans-faute. */
        boolean closeOnPerfect,
        /** Solo : minutes pendant lesquelles le quiz est cache a un joueur apres son sans-faute ; null = desactive. */
        Integer perfectCooldownMinutes,
        /** Solo : part des questions faciles / moyennes / difficiles d'une partie ; null = tirage libre. */
        DifficultyMixDto difficultyMix,
        int minScoreThreshold,
        int closingCountdownMinutes,
        int startDelayMinutes,
        Instant voteOpensAt,
        Instant voteClosesAt,
        boolean voteOpen,
        Instant thresholdReachedAt,
        Instant scheduledStartAt,
        Instant startedAt,
        Instant endsAt,
        Instant finishedAt,
        String cancellationReason,
        long playersRegistered,
        long ticketsSold,
        long poolSize,
        List<RewardView> rewards,
        List<TopicView> topics,
        /**
         * Solo : anti-fraude pour tous les joueurs de ce quiz. Back-office seulement : null (donc absent
         * du JSON) dans l'app joueur, voir {@link #forPlayers()}.
         */
        Boolean antiFraud,
        /**
         * SOLO, back-office seulement : date ou le disjoncteur de rentabilite l'a masque,
         * null s'il ne l'a pas fait (ou si un admin l'a demasque depuis).
         */
        Instant breakerTrippedAt,
        /** SOLO, reglage du quiz : null = taux global, 0 = aucun cashback, sinon taux propre. */
        Integer soloCashbackPercent,
        /**
         * SOLO : % du prix d'entree rendu en credits pour une seule erreur, tel qu'il s'applique
         * (reglages globaux compris) ; null sans cashback. Affiche au joueur.
         */
        Integer cashbackPercent,
        /**
         * SOLO, back-office seulement : reglage du quiz pour les parties par jour ; null = valeur
         * globale, 0 = illimite, sinon limite propre.
         */
        Integer soloDailyPlaysSetting,
        /**
         * SOLO : parties par sujet et par jour telles qu'elles s'appliquent au joueur (valeur
         * globale et profil fraudeur compris) ; 0 = illimite, null hors solo.
         */
        Integer soloDailyPlays) {

    /** Montant par joueur de la tranche, en HTG. */
    public record RewardView(int rankFrom, int rankTo, long amountHtg,
            String label) {
    }

    public record TopicView(Long id, Long categoryId, String label, String imageUrl,
            int voteCount) {
    }

    public static QuizResponse from(Quiz quiz, List<QuizReward> rewards, List<QuizTopic> topics,
            long playersRegistered, long ticketsSold, long poolSize, long htgRate, Integer cashbackPercent,
            Integer soloDailyPlays) {

        return new QuizResponse(
                quiz.getId(),
                quiz.getTitle(),
                quiz.getSlug(),
                quiz.getDescription(),
                quiz.getThemeLabel(),
                quiz.getBanner() == null ? null : quiz.getBanner().getUrl(),
                quiz.getBanner() == null ? null : quiz.getBanner().getId(),
                quiz.getStatus(),
                quiz.getGameMode(),
                quiz.getTopicMode(),
                quiz.getSelectedCategory() == null ? null : quiz.getSelectedCategory().getId(),
                quiz.getSelectedCategory() == null ? null : quiz.getSelectedCategory().getName(),
                quiz.getTicketPriceCredits(),
                quiz.getTicketPriceCredits() * htgRate,
                quiz.isFree(),
                quiz.isTest(),
                quiz.isHidden(),
                quiz.getMinPlayers(),
                quiz.getMaxTicketsTotal(),
                quiz.getMaxTicketsPerPlayer(),
                quiz.getPlayMode(),
                quiz.getQuestionDurationSeconds(),
                quiz.getQuestionsPerGame(),
                quiz.getPointsPerCorrect(),
                quiz.getSoloPrizeHtg(),
                quiz.isCloseOnPerfect(),
                quiz.getPerfectCooldownMinutes(),
                DifficultyMixDto.from(quiz.getDifficultyMix()),
                quiz.getMinScoreThreshold(),
                quiz.getClosingCountdownMinutes(),
                quiz.getStartDelayMinutes(),
                quiz.getVoteOpensAt(),
                quiz.getVoteClosesAt(),
                quiz.isVoteOpen(Instant.now()),
                quiz.getThresholdReachedAt(),
                quiz.getScheduledStartAt(),
                quiz.getStartedAt(),
                quiz.getEndsAt(),
                quiz.getFinishedAt(),
                quiz.getCancellationReason(),
                playersRegistered,
                ticketsSold,
                poolSize,
                rewards.stream()
                        .map(reward -> new RewardView(reward.getRankFrom(), reward.getRankTo(),
                                reward.getAmountHtg(),
                                reward.getLabel()))
                        .toList(),
                topics.stream()
                        .map(topic -> new TopicView(topic.getId(), topic.getCategory().getId(),
                                topic.getLabel(),
                                topic.getMedia() == null ? null : topic.getMedia().getUrl(),
                                topic.getVoteCount()))
                        .toList(),
                quiz.getGameMode() == GameMode.SOLO ? quiz.isAntiFraud() : null,
                quiz.getBreakerTrippedAt(),
                quiz.getSoloCashbackPercent(),
                cashbackPercent,
                quiz.getGameMode() == GameMode.SOLO ? quiz.getSoloDailyPlays() : null,
                soloDailyPlays);
    }

    /**
     * Vue de l'app joueur : sans le reglage anti-fraude, qui ne doit pas se voir. Les
     * nulls etant omis du JSON, le champ disparait.
     */
    public QuizResponse forPlayers() {
        if (antiFraud == null && breakerTrippedAt == null && soloCashbackPercent == null
                && soloDailyPlaysSetting == null) {
            return this;
        }
        return new QuizResponse(id, title, slug, description, themeLabel, bannerUrl, bannerMediaId, status,
                gameMode, topicMode, selectedCategoryId, selectedCategoryName, ticketPriceCredits, ticketPriceHtg,
                free, test, hidden, minPlayers, maxTicketsTotal, maxTicketsPerPlayer, playMode,
                questionDurationSeconds, questionsPerGame, pointsPerCorrect, soloPrizeHtg, closeOnPerfect,
                perfectCooldownMinutes, difficultyMix, minScoreThreshold, closingCountdownMinutes,
                startDelayMinutes, voteOpensAt, voteClosesAt, voteOpen, thresholdReachedAt, scheduledStartAt,
                startedAt, endsAt, finishedAt, cancellationReason, playersRegistered, ticketsSold, poolSize,
                rewards, topics, null, null, null, cashbackPercent, null, soloDailyPlays);
    }

    /**
     * Le quiz tel qu'un joueur suspecte de fraude le joue en solo : prix, secondes par
     * question, nombre de questions et parties par jour de son profil (FraudProfileService). Ce sont les
     * valeurs encaissees et jouees ; le gain du sans-faute ne change pas. Pas de cashback.
     */
    public QuizResponse adjustedFor(SoloAdjustment adjustment) {
        if (gameMode != GameMode.SOLO) {
            return this;
        }
        int price = adjustment.price(ticketPriceCredits);
        return new QuizResponse(
                id,
                title,
                slug,
                description,
                themeLabel,
                bannerUrl,
                bannerMediaId,
                status,
                gameMode,
                topicMode,
                selectedCategoryId,
                selectedCategoryName,
                price,
                ticketPriceCredits == 0 ? 0 : ticketPriceHtg / ticketPriceCredits * price,
                free,
                test,
                hidden,
                minPlayers,
                maxTicketsTotal,
                maxTicketsPerPlayer,
                playMode,
                adjustment.questionSeconds(questionDurationSeconds),
                adjustment.questions(questionsPerGame),
                pointsPerCorrect,
                soloPrizeHtg,
                closeOnPerfect,
                perfectCooldownMinutes,
                difficultyMix,
                minScoreThreshold,
                closingCountdownMinutes,
                startDelayMinutes,
                voteOpensAt,
                voteClosesAt,
                voteOpen,
                thresholdReachedAt,
                scheduledStartAt,
                startedAt,
                endsAt,
                finishedAt,
                cancellationReason,
                playersRegistered,
                ticketsSold,
                poolSize,
                rewards,
                topics,
                antiFraud,
                breakerTrippedAt,
                soloCashbackPercent,
                // Joueur sous profil fraudeur : pas de cashback, donc pas de badge.
                null,
                soloDailyPlaysSetting,
                soloDailyPlays == null ? null : adjustment.dailyPlays(soloDailyPlays));
    }

    /**
     * Mode abonnement : le quiz solo tel que le joueur le joue, gratuit, sans prime de
     * sans-faute ni fermeture au premier sans-faute, avec les parties par jour de son plan
     * ({@code dailyPlays}, 0 = illimite, plafond d'un profil fraudeur deja applique).
     * A appliquer apres {@link #adjustedFor} (qui garde les questions et le temps durcis).
     */
    public QuizResponse forSubscription(int dailyPlays) {
        if (gameMode != GameMode.SOLO) {
            return this;
        }
        return new QuizResponse(
                id,
                title,
                slug,
                description,
                themeLabel,
                bannerUrl,
                bannerMediaId,
                status,
                gameMode,
                topicMode,
                selectedCategoryId,
                selectedCategoryName,
                0,
                0L,
                free,
                test,
                hidden,
                minPlayers,
                maxTicketsTotal,
                maxTicketsPerPlayer,
                playMode,
                questionDurationSeconds,
                questionsPerGame,
                pointsPerCorrect,
                null,
                false,
                perfectCooldownMinutes,
                difficultyMix,
                minScoreThreshold,
                closingCountdownMinutes,
                startDelayMinutes,
                voteOpensAt,
                voteClosesAt,
                voteOpen,
                thresholdReachedAt,
                scheduledStartAt,
                startedAt,
                endsAt,
                finishedAt,
                cancellationReason,
                playersRegistered,
                ticketsSold,
                poolSize,
                rewards,
                topics,
                antiFraud,
                breakerTrippedAt,
                soloCashbackPercent,
                // Pas de cashback en mode abonnement.
                null,
                soloDailyPlaysSetting,
                dailyPlays);
    }
}
