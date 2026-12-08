package com.raikiservice.raf.notification.service;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;

import com.raikiservice.raf.auth.domain.User;
import com.raikiservice.raf.notification.domain.NotificationType;
import com.raikiservice.raf.quiz.domain.Quiz;
import com.raikiservice.raf.quiz.domain.TopicMode;
import com.raikiservice.raf.wallet.domain.PaymentProvider;
import com.raikiservice.raf.wallet.domain.WithdrawalRequest;

/**
 * Textes des notifications, regroupes ici pour rester coherents et faciles a
 * relire. Les heures sont affichees a l'heure d'Haiti, les montants en gourdes.
 */
public final class NotificationMessages {

    private static final ZoneId HAITI = ZoneId.of("America/Port-au-Prince");
    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("HH'h'mm", Locale.FRENCH).withZone(HAITI);
    private static final DateTimeFormatter DAY_TIME =
            DateTimeFormatter.ofPattern("dd/MM 'a' HH'h'mm", Locale.FRENCH).withZone(HAITI);

    private NotificationMessages() {
    }

    // --- Recharge par le leader --------------------------------------------------

    /** Meme type qu'une recharge confirmee : memes preferences pour le joueur. */
    public static NotificationMessage leaderTransferReceived(String leaderName, long credits) {
        return new NotificationMessage(NotificationType.TOPUP_CONFIRMED, "Recharge recue",
                leaderName + " vous a envoye " + credits + " credit(s), deja disponibles sur votre solde.",
                Map.of("credits", credits), "/portefeuille");
    }

    // --- Quiz -------------------------------------------------------------------

    public static NotificationMessage quizScheduled(Quiz quiz) {
        return quiz(NotificationType.QUIZ_SCHEDULED, quiz, "Le quiz va commencer",
                "Assez de joueurs sont inscrits : « " + quiz.getTitle() + " » demarre le "
                        + format(DAY_TIME, quiz.getScheduledStartAt()) + ".");
    }

    public static NotificationMessage quizStarted(Quiz quiz) {
        return quiz(NotificationType.QUIZ_STARTED, quiz, "C'est parti !",
                "« " + quiz.getTitle() + " » a commence : lancez votre partie quand vous voulez.");
    }

    public static NotificationMessage quizClosing(Quiz quiz) {
        return quiz(NotificationType.QUIZ_CLOSING, quiz, "Derniere ligne droite",
                "Un joueur a depasse " + quiz.getMinScoreThreshold() + " points : « "
                        + quiz.getTitle() + " » se termine a " + format(TIME, quiz.getEndsAt())
                        + ". Jouez vos tickets avant.");
    }

    public static NotificationMessage quizCancelled(Quiz quiz, String reason) {
        return quiz(NotificationType.QUIZ_CANCELLED, quiz, "Quiz annule, tickets rembourses",
                "« " + quiz.getTitle() + " » est annule et vos tickets vous ont ete rembourses "
                        + "en credits. Motif : " + reason);
    }

    public static NotificationMessage prizeWon(Quiz quiz, int rank, long rewardHtg) {
        return new NotificationMessage(NotificationType.PRIZE_WON, "Felicitations, vous avez gagne !",
                "Vous terminez " + ordinal(rank) + " de « " + quiz.getTitle() + " » et remportez "
                        + rewardHtg + " HTG, credites sur votre solde de gains.",
                Map.of("quizId", quiz.getId(), "rank", rank, "rewardHtg", rewardHtg),
                "/quiz/" + quiz.getId() + "/classement");
    }

    /** Sans-faute en solo : meme type que les gains du classement, memes preferences. */
    public static NotificationMessage soloPrizeWon(Quiz quiz, Long sessionId, long prizeHtg) {
        return new NotificationMessage(NotificationType.PRIZE_WON, "Sans-faute, vous avez gagne !",
                "Toutes vos reponses a « " + quiz.getTitle() + " » sont justes : vous remportez "
                        + prizeHtg + " HTG, credites sur votre solde de gains.",
                Map.of("quizId", quiz.getId(), "sessionId", sessionId, "rewardHtg", prizeHtg),
                "/portefeuille");
    }

    /** Chasse aux cles : le joueur a reuni toutes les cles le premier. */
    public static NotificationMessage bountyWon(String huntName, Long bountyId, long amountHtg) {
        return new NotificationMessage(NotificationType.PRIZE_WON, "Vous avez toutes les cles !",
                "Vous remportez la prime de " + amountHtg + " HTG de « " + huntName
                        + " ». Elle sera versee sur votre solde de gains apres validation.",
                Map.of("bountyId", bountyId, "rewardHtg", amountHtg),
                "/chasse");
    }

    /** Chasse aux cles : le gagnant est refuse par l'equipe. */
    public static NotificationMessage bountyRefused(String huntName, Long bountyId) {
        return new NotificationMessage(NotificationType.ANNOUNCEMENT, "Victoire non validee",
                "Votre victoire a « " + huntName + " » n'a pas ete validee par l'equipe RAF et vos cles de cette "
                        + "chasse sont retirees. Contactez le support si vous pensez a une erreur.",
                Map.of("bountyId", bountyId, "path", "/chasse"),
                "/chasse");
    }

    /** Chasse aux cles : la prime est versee. */
    public static NotificationMessage bountyPaid(String huntName, Long bountyId, long amountHtg) {
        return new NotificationMessage(NotificationType.PRIZE_WON, "Prime versee",
                "La prime de « " + huntName + " » est versee : " + amountHtg
                        + " HTG credites sur votre solde de gains.",
                Map.of("bountyId", bountyId, "rewardHtg", amountHtg),
                "/portefeuille");
    }

    /** Ouverture d'un quiz solo, annoncee a tous les joueurs. */
    public static NotificationMessage soloQuizOpened(Quiz quiz) {
        Long prize = quiz.getSoloPrizeHtg();
        String body = prize != null && prize > 0
                ? "« " + quiz.getTitle() + " » est ouvert : faites un sans-faute et remportez "
                        + prize + " HTG."
                : "« " + quiz.getTitle() + " » est ouvert : lancez votre partie quand vous voulez.";
        return quiz(NotificationType.SOLO_QUIZ_OPENED, quiz, "Nouveau quiz solo", body);
    }

    /**
     * Freemium : apres quelques entrainements sans partie solo, une invitation au quiz solo
     * payant relie au dernier sujet travaille (ou a la liste des quiz solo s'il n'y en a pas).
     */
    public static NotificationMessage freemiumReminder(int practiced, Long quizId, String quizTitle,
            Long prizeHtg) {
        String done = "Tu as deja fait " + practiced + " entrainements gratuits.";
        if (quizId == null) {
            return new NotificationMessage(NotificationType.FREEMIUM_REMINDER, "Pret pour le vrai defi ?",
                    done + " Passe a un quiz solo : un sans-faute rapporte de vraies gourdes.",
                    Map.of(), "/solo");
        }
        String gain = prizeHtg != null && prizeHtg > 0
                ? " Un sans-faute rapporte " + prizeHtg + " HTG."
                : " Un sans-faute rapporte de vraies gourdes.";
        return new NotificationMessage(NotificationType.FREEMIUM_REMINDER, "Pret pour le vrai defi ?",
                done + " Tente « " + quizTitle + " » en solo." + gain,
                Map.of("quizId", quizId), "/quiz/" + quizId);
    }

    // --- Abonnements -------------------------------------------------------------

    private static final DateTimeFormatter DAY =
            DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.FRENCH).withZone(HAITI);

    /** Abonnement active (souscription, montee de plan, jours offerts). */
    public static NotificationMessage subscriptionActivated(String planName, Instant periodEnd) {
        return new NotificationMessage(NotificationType.SUBSCRIPTION, "Bienvenue au plan " + planName + " !",
                "Ton abonnement " + planName + " est actif jusqu'au " + format(DAY, periodEnd)
                        + ". Tu peux maintenant collecter les cles de la chasse et gagner la prime.",
                Map.of("plan", planName), "/abonnement");
    }

    /** Abonnement offert par l'equipe ou par un code promo. */
    public static NotificationMessage subscriptionGifted(String planName, int days, Instant periodEnd) {
        return new NotificationMessage(NotificationType.SUBSCRIPTION, "Abonnement offert !",
                "Tu recois " + days + " jour(s) du plan " + planName + ", actif jusqu'au " + format(DAY, periodEnd)
                        + ". Bonne chasse aux cles !",
                Map.of("plan", planName), "/abonnement");
    }

    public static NotificationMessage subscriptionRenewed(String planName, long credits, Instant periodEnd) {
        return new NotificationMessage(NotificationType.SUBSCRIPTION, "Abonnement renouvele",
                "Ton plan " + planName + " est renouvele jusqu'au " + format(DAY, periodEnd) + " ("
                        + credits + " credit(s) preleve(s)).",
                Map.of("plan", planName), "/abonnement");
    }

    /**
     * Rappel avant l'echeance. {@code renewing} : renouvellement automatique et credits
     * suffisants ; {@code missingCredits} : credits a recharger pour le renouvellement.
     */
    public static NotificationMessage subscriptionReminder(String planName, Instant periodEnd, boolean autoRenew,
            long costCredits, long missingCredits) {
        String body;
        if (autoRenew && missingCredits <= 0) {
            body = "Ton plan " + planName + " sera renouvele le " + format(DAY, periodEnd) + " : " + costCredits
                    + " credit(s) seront preleves.";
        } else if (autoRenew) {
            body = "Ton plan " + planName + " se renouvelle le " + format(DAY, periodEnd) + " mais il te manque "
                    + missingCredits + " credit(s). Recharge ton compte pour ne pas repasser au plan Gratuit.";
        } else {
            body = "Ton plan " + planName + " se termine le " + format(DAY, periodEnd)
                    + ". Active le renouvellement pour garder tes avantages et la chasse aux cles.";
        }
        return new NotificationMessage(NotificationType.SUBSCRIPTION, "Ton abonnement arrive a echeance", body,
                Map.of("plan", planName), "/abonnement");
    }

    /** Fin de l'abonnement : pas de renouvellement, ou credits insuffisants. */
    public static NotificationMessage subscriptionEnded(String planName, boolean missingCredits) {
        String body = missingCredits
                ? "Tes credits ne suffisaient pas pour renouveler le plan " + planName
                        + " : tu es repasse au plan Gratuit. Tes cles sont gardees, en pause, jusqu'a ton retour."
                : "Ton plan " + planName + " est termine : tu es repasse au plan Gratuit. Tes cles sont gardees, "
                        + "en pause, jusqu'a ton retour.";
        return new NotificationMessage(NotificationType.SUBSCRIPTION, "Abonnement termine", body,
                Map.of("plan", planName), "/abonnement");
    }

    /** Publication d'un quiz de groupe (tickets en vente), annoncee a tous les joueurs. */
    public static NotificationMessage groupQuizOpened(Quiz quiz) {
        String ticket = quiz.isFree() ? "le ticket est gratuit"
                : "le ticket coute " + quiz.getTicketPriceCredits() + " credit(s)";
        String body = quiz.getTopicMode() == TopicMode.VOTE
                ? "« " + quiz.getTitle() + " » est ouvert : " + ticket
                        + ". Prenez le votre et votez pour le sujet."
                : "« " + quiz.getTitle() + " » est ouvert : " + ticket + ". Prenez le votre !";
        return quiz(NotificationType.GROUP_QUIZ_OPENED, quiz, "Nouveau quiz de groupe", body);
    }

    public static NotificationMessage quizResults(Quiz quiz, int rank, long ranked) {
        return new NotificationMessage(NotificationType.QUIZ_RESULTS, "Les resultats sont tombes",
                "Vous terminez " + ordinal(rank) + " sur " + ranked + " a « " + quiz.getTitle()
                        + " ». Le corrige detaille est disponible.",
                Map.of("quizId", quiz.getId(), "rank", rank),
                "/quiz/" + quiz.getId() + "/classement");
    }

    // --- Portefeuille -----------------------------------------------------------

    public static NotificationMessage topUpConfirmed(Long topUpId, long credits, long amountHtg) {
        return topUpConfirmed(topUpId, credits, amountHtg, 0, 0);
    }

    /**
     * Recharge avec retenue : on dit au joueur ce qui a ete repris de sa retenue et ce
     * qui est mis de cote, pour qu'il ne croie pas avoir perdu des gourdes.
     */
    public static NotificationMessage topUpConfirmed(Long topUpId, long credits, long amountHtg,
            long retentionUsedHtg, long retentionKeptHtg) {
        StringBuilder body = new StringBuilder();
        if (credits > 0) {
            body.append("Recharge de ").append(amountHtg).append(" HTG");
            if (retentionUsedHtg > 0) {
                body.append(" + ").append(retentionUsedHtg).append(" HTG de votre retenue");
            }
            body.append(" : ").append(credits).append(" credit(s) ajoute(s) a votre solde.");
        } else {
            body.append("Recharge de ").append(amountHtg).append(" HTG recue, pas encore assez pour un credit.");
        }
        if (retentionKeptHtg > 0) {
            body.append(" ").append(retentionKeptHtg)
                    .append(" HTG sont gardes et seront ajoutes a votre prochaine recharge.");
        }
        return new NotificationMessage(NotificationType.TOPUP_CONFIRMED, "Recharge confirmee", body.toString(),
                Map.of("topUpId", topUpId), "/portefeuille");
    }

    /** Recharge avec les gains : le reste eventuel est simplement reste dans les gains. */
    public static NotificationMessage winningsConverted(Long topUpId, long credits, long amountHtg) {
        return new NotificationMessage(NotificationType.TOPUP_CONFIRMED, "Recharge avec vos gains",
                amountHtg + " HTG de vos gains convertis : " + credits + " credit(s) ajoute(s) a votre solde.",
                Map.of("topUpId", topUpId), "/portefeuille");
    }

    public static NotificationMessage withdrawalApproved(WithdrawalRequest request) {
        String body = request.getProvider() == PaymentProvider.MANUAL
                ? "Votre retrait de " + request.getNetHtg() + " HTG est pret : presentez-vous au "
                        + "guichet RAF avec votre telephone, un code vous sera envoye sur place."
                : "Votre retrait de " + request.getNetHtg() + " HTG est approuve et sera verse sur "
                        + "votre compte " + request.getProvider() + ".";
        return withdrawal(NotificationType.WITHDRAWAL_APPROVED, request, "Retrait approuve", body);
    }

    public static NotificationMessage withdrawalPaid(WithdrawalRequest request) {
        String body = request.getProvider() == PaymentProvider.MANUAL
                ? request.getNetHtg() + " HTG vous ont ete remis en especes au guichet."
                : request.getNetHtg() + " HTG ont ete verses sur votre compte "
                        + request.getProvider() + ".";
        return withdrawal(NotificationType.WITHDRAWAL_PAID, request, "Retrait verse", body);
    }

    public static NotificationMessage withdrawalPartiallyPaid(WithdrawalRequest request, long amountHtg) {
        return withdrawal(NotificationType.WITHDRAWAL_PARTIALLY_PAID, request, "Retrait verse en partie",
                amountHtg + " HTG ont ete verses sur votre compte " + request.getProvider() + ". "
                        + "Total verse : " + request.getPaidHtg() + " HTG sur " + request.getNetHtg()
                        + " HTG. Le reste vous sera envoye des que possible.");
    }

    public static NotificationMessage withdrawalClosedWithRefund(WithdrawalRequest request, String reason) {
        return withdrawal(NotificationType.WITHDRAWAL_CLOSED, request, "Retrait clos, reste rendu",
                request.getPaidHtg() + " HTG vous ont ete verses sur " + request.getNetHtg() + " HTG. Les "
                        + request.getRefundedHtg() + " HTG restants ont ete remis dans vos gains. Motif : "
                        + reason);
    }

    public static NotificationMessage withdrawalRejected(WithdrawalRequest request, String reason) {
        return withdrawal(NotificationType.WITHDRAWAL_REJECTED, request, "Retrait refuse",
                "Votre retrait de " + request.getAmountHtg() + " HTG a ete refuse et vos gains "
                        + "vous ont ete rendus. Motif : " + reason);
    }

    // --- Administration ---------------------------------------------------------

    public static NotificationMessage reconciliationAlert(Long runId, String status, int findings,
            String error) {
        String body = error != null
                ? "Le rapprochement comptable n'a pas pu aboutir : " + error
                : "Le rapprochement comptable a releve " + findings + " ecart(s). "
                        + "Chaque ecart est une erreur de code ou une modification manuelle de la "
                        + "base : a examiner avant tout autre versement.";
        return new NotificationMessage(NotificationType.ADMIN_RECONCILIATION_ALERT,
                "Alerte comptable : " + status, body, Map.of("runId", runId),
                "/admin/rapprochement/" + runId);
    }

    public static NotificationMessage withdrawalRequested(WithdrawalRequest request) {
        User player = request.getUser();
        String destination = request.getProvider() == PaymentProvider.MANUAL
                ? "en especes au guichet"
                : "sur " + request.getProvider() + " (" + request.getDestinationNumber() + ")";
        return new NotificationMessage(NotificationType.ADMIN_WITHDRAWAL_REQUESTED,
                "Nouvelle demande de retrait",
                player.getFirstName() + " " + player.getLastName() + " (" + player.getPhone()
                        + ") demande un retrait de " + request.getAmountHtg() + " HTG, soit "
                        + request.getNetHtg() + " HTG nets apres " + request.getFeeHtg()
                        + " HTG de frais, " + destination + ". Ses gains sont geles en "
                        + "attendant votre decision.",
                Map.of("withdrawalId", request.getId()),
                "/admin/retraits?statut=PENDING");
    }

    public static NotificationMessage withdrawalPayoutFailed(WithdrawalRequest request) {
        User player = request.getUser();
        return new NotificationMessage(NotificationType.ADMIN_WITHDRAWAL_PAYOUT_FAILED,
                "Envoi automatique d'un retrait echoue",
                "Le retrait de " + request.getNetHtg() + " HTG de " + player.getFirstName() + " "
                        + player.getLastName() + " sur " + request.getProvider() + " ("
                        + request.getDestinationNumber() + ") n'a pas pu etre envoye : "
                        + request.getPayoutError() + ". Les gains restent geles : relancez l'envoi, "
                        + "versez a la main ou rejetez la demande.",
                Map.of("withdrawalId", request.getId()),
                "/admin/retraits?statut=APPROVED");
    }

    public static NotificationMessage withdrawalCodesChannelChanged(User actor, boolean byEmail) {
        String who = actor.getFirstName() + " " + actor.getLastName() + " (" + actor.getEmail() + ")";
        return byEmail
                ? new NotificationMessage(NotificationType.ADMIN_WITHDRAWAL_CODES_CHANNEL,
                        "Codes de retrait envoyes par email",
                        who + " a active l'envoi des codes de retrait par email a la place du SMS. "
                                + "Un email confirme suffit desormais pour retirer. Les retraits confirmes "
                                + "par email portent le repere « code par email » : verifiez-les avec "
                                + "attention avant de les approuver.",
                        Map.of(), "/admin/retraits?statut=PENDING")
                : new NotificationMessage(NotificationType.ADMIN_WITHDRAWAL_CODES_CHANNEL,
                        "Codes de retrait de nouveau par SMS",
                        who + " a coupe l'envoi des codes de retrait par email : ils repartent par SMS "
                                + "et le telephone verifie est de nouveau exige pour retirer.",
                        Map.of(), "/admin/retraits?statut=PENDING");
    }

    /**
     * Disjoncteur de rentabilite : un quiz solo vient d'etre masque.
     *
     * @param payoutPercent prix verses sur recettes, en %, sur la fenetre mesuree
     */
    public static NotificationMessage soloBreakerTripped(Quiz quiz, long games, long perfectGames,
            long revenueHtg, long prizesHtg, long payoutPercent, int maxPayoutPercent) {
        return new NotificationMessage(NotificationType.ADMIN_SOLO_BREAKER_TRIPPED,
                "Quiz solo masque : il perd de l'argent",
                "Le quiz solo « " + quiz.getTitle() + " » a ete masque aux joueurs par le disjoncteur "
                        + "de rentabilite. Sur ses " + games + " dernieres parties : " + perfectGames
                        + " sans-faute, " + prizesHtg + " HTG de prix verses pour " + revenueHtg
                        + " HTG de recettes, soit " + payoutPercent + " % (limite " + maxPayoutPercent
                        + " %). Les parties en cours vont a leur terme, aucune nouvelle ne peut demarrer. "
                        + "Verifiez le prix, le vivier et les sans-faute (fraude, questions qui circulent), "
                        + "puis demasquez le quiz : le compte repartira de zero.",
                Map.of("quizId", quiz.getId()),
                "/admin/quiz/" + quiz.getId());
    }

    // --- Outils -------------------------------------------------------------------

    private static NotificationMessage quiz(NotificationType type, Quiz quiz, String title,
            String body) {
        return new NotificationMessage(type, title, body, Map.of("quizId", quiz.getId()),
                "/quiz/" + quiz.getId());
    }

    private static NotificationMessage withdrawal(NotificationType type, WithdrawalRequest request,
            String title, String body) {
        return new NotificationMessage(type, title, body,
                Map.of("withdrawalId", request.getId()), "/portefeuille/retraits");
    }

    private static String format(DateTimeFormatter formatter, Instant instant) {
        return instant == null ? "bientot" : formatter.format(instant);
    }

    private static String ordinal(int rank) {
        return rank == 1 ? "1re" : rank + "e";
    }
}
