package com.raikiservice.raf.subscription;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import com.raikiservice.raf.auth.domain.User;
import com.raikiservice.raf.bounty.service.BountyService;
import com.raikiservice.raf.bounty.web.dto.BountyDtos.AdminDetail;
import com.raikiservice.raf.bounty.web.dto.BountyDtos.AdminKey;
import com.raikiservice.raf.bounty.web.dto.BountyDtos.CreateRequest;
import com.raikiservice.raf.bounty.web.dto.BountyDtos.KeyRequest;
import com.raikiservice.raf.bounty.web.dto.BountyDtos.PlayerKey;
import com.raikiservice.raf.common.error.ErrorCode;
import com.raikiservice.raf.game.service.GameService;
import com.raikiservice.raf.game.web.dto.AnswerQuestionDto;
import com.raikiservice.raf.game.web.dto.GameResultResponse;
import com.raikiservice.raf.game.web.dto.GameStartResponse;
import com.raikiservice.raf.game.web.dto.GameTurnResponse;
import com.raikiservice.raf.leader.service.LeaderService;
import com.raikiservice.raf.quiz.service.QuizService;
import com.raikiservice.raf.reconciliation.domain.ReconciliationTrigger;
import com.raikiservice.raf.reconciliation.service.ReconciliationService;
import com.raikiservice.raf.subscription.service.SubscriptionService;
import com.raikiservice.raf.subscription.service.SubscriptionService.Config;
import com.raikiservice.raf.subscription.service.SubscriptionService.PlayerStatus;
import com.raikiservice.raf.subscription.service.SubscriptionService.Quote;
import com.raikiservice.raf.support.IntegrationTest;
import com.raikiservice.raf.support.TestData;
import com.raikiservice.raf.wallet.domain.BalanceType;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Abonnements : mode coupe, souscription, montee au prorata, descente a l'echeance,
 * renouvellement, codes promo, offre du staff, solo gratuit limite par le plan, chasse aux
 * cles reservee aux abonnes, indices supplementaires, commission du leader.
 */
class SubscriptionTest extends IntegrationTest {

    private static final String IP = "127.0.0.1";
    private static final String UA = "junit";

    @Autowired private SubscriptionService subscriptions;
    @Autowired private GameService gameService;
    @Autowired private QuizService quizService;
    @Autowired private BountyService bounties;
    @Autowired private LeaderService leaderService;
    @Autowired private ReconciliationService reconciliation;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private com.raikiservice.raf.game.service.SoloLeaderboardService soloLeaderboard;
    @Autowired private com.raikiservice.raf.quiz.repository.QuizRepository quizRepository;
    @Autowired private com.raikiservice.raf.wallet.service.WalletService walletService;

    @AfterEach
    void reset() {
        jdbc.update("UPDATE bounties SET status = 'CANCELLED' WHERE status = 'RUNNING'");
        jdbc.update("DELETE FROM app_settings WHERE setting_key LIKE 'app.subscription.%'");
    }

    @Test
    void nothingChangesWhileTheModeIsOff() {
        Long quizId = data.soloQuiz(data.categoryWithQuestions(30), 3);
        User player = funded(1000);

        assertThat(subscriptions.publicPlans().enabled()).isFalse();
        assertApiError(ErrorCode.CONFLICT, () -> subscriptions.subscribe(player.getId(), "CHASSEUR", null));

        GameResultResponse result = play(player, quizId, 3);
        assertThat(result.won()).isTrue();
        assertThat(result.prizeHtg()).isEqualTo(TestData.SOLO_PRIZE);
        assertThat(quizService.view(quizId).forPlayers().ticketPriceCredits()).isEqualTo(TestData.SOLO_ENTRY);
    }

    @Test
    void subscribingDebitsCreditsAndPaysTheLeader() {
        enable();
        User leader = data.player();
        leaderService.promote(null, leader.getId(), BigDecimal.ONE);
        User player = funded(1000);
        leaderService.addPlayer(null, leader.getId(), player.getId());
        long price = price("CHASSEUR");

        PlayerStatus status = subscriptions.subscribe(player.getId(), "CHASSEUR", null);

        assertThat(status.current().plan().code()).isEqualTo("CHASSEUR");
        assertThat(status.current().autoRenew()).isTrue();
        assertThat(status.current().periodEnd()).isAfter(Instant.now().plus(Duration.ofDays(29)));
        assertThat(data.balance(player.getId(), BalanceType.CREDIT)).isEqualTo(1000 - price);
        // Le solde renvoye a l'app tient compte du paiement (« Tes credits apres »).
        assertThat(status.creditBalance()).isEqualTo(1000 - price);
        // Commission globale des abonnements (10 % par defaut), pas celle du profil du leader (1 %).
        long expected = price * walletService.htgRate() / 10;
        assertThat(data.balance(leader.getId(), BalanceType.WINNINGS)).isEqualTo(expected);
        assertApiError(ErrorCode.CONFLICT, () -> subscriptions.subscribe(player.getId(), "CHASSEUR", null));
        assertThat(reconciliation.run(ReconciliationTrigger.MANUAL, null).findings())
                .noneMatch(f -> player.getId().equals(f.userId()) || leader.getId().equals(f.userId()));
    }

    @Test
    void upgradeIsProratedAndDowngradeWaitsForTheEndOfThePeriod() {
        enable();
        User player = funded(1000);
        subscriptions.subscribe(player.getId(), "CHASSEUR", null);
        long afterFirst = data.balance(player.getId(), BalanceType.CREDIT);
        long diff = price("LEGENDE") - price("CHASSEUR");
        // A mi-periode : la moitie de la difference.
        shiftPeriod(player, Duration.ofDays(15));

        Quote quote = subscriptions.quote(player.getId(), "LEGENDE", null);
        assertThat(quote.action()).isEqualTo("UPGRADE");
        assertThat(quote.costCredits()).isBetween(diff / 2, diff / 2 + 1);

        subscriptions.subscribe(player.getId(), "LEGENDE", null);
        assertThat(subscriptions.currentPlan(player.getId()).code()).isEqualTo("LEGENDE");
        assertThat(data.balance(player.getId(), BalanceType.CREDIT)).isEqualTo(afterFirst - quote.costCredits());

        // Descente : rien n'est preleve, elle prend effet a l'echeance (et se renouvelle au nouveau prix).
        long before = data.balance(player.getId(), BalanceType.CREDIT);
        PlayerStatus scheduled = subscriptions.subscribe(player.getId(), "CHASSEUR", null);
        assertThat(scheduled.current().plan().code()).isEqualTo("LEGENDE");
        assertThat(scheduled.current().nextPlan().code()).isEqualTo("CHASSEUR");
        assertThat(data.balance(player.getId(), BalanceType.CREDIT)).isEqualTo(before);

        expire(player);
        subscriptions.processEnd(player.getId());
        assertThat(subscriptions.currentPlan(player.getId()).code()).isEqualTo("CHASSEUR");
        assertThat(data.balance(player.getId(), BalanceType.CREDIT)).isEqualTo(before - price("CHASSEUR"));
        // Une seule fois par echeance.
        subscriptions.processEnd(player.getId());
        assertThat(data.balance(player.getId(), BalanceType.CREDIT)).isEqualTo(before - price("CHASSEUR"));
    }

    @Test
    void withoutEnoughCreditsOrAutoRenewThePlayerGoesBackToFree() {
        enable();
        User player = funded(price("CHASSEUR"));
        subscriptions.subscribe(player.getId(), "CHASSEUR", null);
        assertThat(data.balance(player.getId(), BalanceType.CREDIT)).isZero();

        shiftPeriod(player, Duration.ofDays(SubscriptionService.PERIOD_DAYS - 1));
        assertThat(subscriptions.reminderUserIds(Instant.now())).contains(player.getId());
        subscriptions.remind(player.getId());
        assertThat(subscriptions.reminderUserIds(Instant.now())).doesNotContain(player.getId());

        expire(player);
        assertThat(subscriptions.dueUserIds(Instant.now())).contains(player.getId());
        subscriptions.processEnd(player.getId());
        assertThat(subscriptions.currentPlan(player.getId()).code()).isEqualTo("FREE");
        assertThat(subscriptions.forUser(player.getId()).events()).anyMatch(e -> e.kind().equals("RENEW_FAILED"));

        // Renouvellement coupe : fin sans prelevement meme avec des credits.
        User other = funded(1000);
        subscriptions.subscribe(other.getId(), "CHASSEUR", null);
        subscriptions.setAutoRenew(other.getId(), false);
        long before = data.balance(other.getId(), BalanceType.CREDIT);
        expire(other);
        subscriptions.processEnd(other.getId());
        assertThat(subscriptions.currentPlan(other.getId()).code()).isEqualTo("FREE");
        assertThat(data.balance(other.getId(), BalanceType.CREDIT)).isEqualTo(before);
    }

    @Test
    void promoCodesGiveADiscountOrFreeDaysOncePerPlayer() {
        enable();
        Long boss = data.superAdmin().getId();
        String discount = "MOITIE" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        String days = "JOURS" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        subscriptions.createPromo(boss, discount, "DISCOUNT", "LEGENDE", 50, null, 10, null, null);
        subscriptions.createPromo(boss, days, "DAYS", "CHASSEUR", null, 7, null, null, "Lancement");

        User player = funded(1000);
        assertApiError(ErrorCode.VALIDATION_ERROR, () -> subscriptions.quote(player.getId(), "CHASSEUR", discount));
        Quote quote = subscriptions.quote(player.getId(), "LEGENDE", discount);
        assertThat(quote.discountPercent()).isEqualTo(50);
        assertThat(quote.costCredits()).isEqualTo((price("LEGENDE") + 1) / 2);
        subscriptions.subscribe(player.getId(), "LEGENDE", discount);
        assertThat(data.balance(player.getId(), BalanceType.CREDIT)).isEqualTo(1000 - quote.costCredits());

        User friend = data.player();
        PlayerStatus gifted = subscriptions.redeemDays(friend.getId(), days);
        assertThat(gifted.current().plan().code()).isEqualTo("CHASSEUR");
        assertThat(gifted.current().autoRenew()).isFalse();
        assertThat(gifted.current().periodEnd()).isBefore(Instant.now().plus(Duration.ofDays(8)));
        assertApiError(ErrorCode.CONFLICT, () -> subscriptions.redeemDays(friend.getId(), days));
        assertApiError(ErrorCode.VALIDATION_ERROR, () -> subscriptions.redeemDays(friend.getId(), "INCONNU"));
        assertThat(subscriptions.redemptions(subscriptions.promos().stream()
                .filter(p -> p.code().equals(days)).findFirst().orElseThrow().id())).hasSize(1);
    }

    @Test
    void aSuperAdminCanGiftASubscription() {
        enable();
        User player = data.player();
        subscriptions.gift(data.superAdmin().getId(), player.getId(), "LEGENDE", 10, "Gagnant du concours");

        assertThat(subscriptions.currentPlan(player.getId()).code()).isEqualTo("LEGENDE");
        assertThat(subscriptions.forUser(player.getId()).events())
                .anyMatch(e -> e.kind().equals("GIFT") && "Gagnant du concours".equals(e.reason()));
        assertThat(subscriptions.subscribers("LEGENDE", null, null, null, 0, 200).items())
                .anyMatch(s -> s.userId().equals(player.getId()) && s.source().equals("GIFT"));
        // Meme plan : prolonge.
        Instant end = subscriptions.current(player.getId()).periodEnd();
        subscriptions.gift(null, player.getId(), "LEGENDE", 5, "Geste commercial");
        assertThat(subscriptions.current(player.getId()).periodEnd()).isAfter(end.plus(Duration.ofDays(4)));
    }

    @Test
    void inSubscriptionModeSoloIsFreeAndLimitedByThePlan() {
        enable();
        Long subject = data.categoryWithQuestions(40);
        Long quizId = data.soloQuiz(subject, 3);
        User player = data.player();

        var view = quizService.view(quizId).forPlayers().forSubscription(1);
        assertThat(view.ticketPriceCredits()).isZero();
        assertThat(view.soloPrizeHtg()).isNull();

        GameResultResponse result = play(player, quizId, 3);
        assertThat(result.won()).isFalse();
        assertThat(result.prizeHtg()).isNull();
        // Le sans-faute compte au classement, sans montant (classe au temps).
        var board = soloLeaderboard.leaderboard(quizRepository.findById(quizId).orElseThrow(), player.getId());
        assertThat(board.subscriptionMode()).isTrue();
        assertThat(board.perfects()).isEqualTo(1);
        assertThat(board.me().perfects()).isEqualTo(1);
        // Gratuit : une partie par sujet et par jour.
        assertApiError(ErrorCode.SOLO_ALREADY_PLAYED_TODAY, () -> gameService.start(player.getId(), quizId, IP, UA));

        subscriptions.gift(null, player.getId(), "CHASSEUR", 30, "test");
        int chasseur = subscriptions.plan("CHASSEUR").dailyPlays();
        for (int i = 1; i < chasseur; i++) {
            play(player, quizId, 1);
        }
        assertApiError(ErrorCode.SOLO_ALREADY_PLAYED_TODAY, () -> gameService.start(player.getId(), quizId, IP, UA));
        // Aucun debit ni gain : pas meme de portefeuille.
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM wallet_transactions t JOIN wallets w ON w.id = t.wallet_id "
                + "WHERE w.user_id = ?", Integer.class, player.getId())).isZero();
    }

    @Test
    void onlySubscribersCollectKeysAndExpiredKeysArePaused() {
        enable();
        Long quizA = data.soloQuiz(data.categoryWithQuestions(30), 3);
        Long quizB = data.soloQuiz(data.categoryWithQuestions(30), 3);
        Long bountyId = runningBounty(quizA, quizB);

        User free = data.player();
        GameResultResponse freePerfect = play(free, quizA, 3);
        assertThat(freePerfect.keyFound()).isNull();
        assertThat(freePerfect.subscriptionTeaser()).isTrue();

        User hunter = data.player();
        subscriptions.gift(null, hunter.getId(), "CHASSEUR", 30, "test");
        GameResultResponse first = play(hunter, quizA, 3);
        assertThat(first.keyFound()).isNotNull();
        assertThat(first.subscriptionTeaser()).isFalse();

        // Le 2e indice est visible pour un abonne, compte comme cache pour un gratuit.
        PlayerKey forHunter = bounties.hunt(hunter.getId()).bounty().keys().get(0);
        PlayerKey forFree = bounties.hunt(free.getId()).bounty().keys().get(0);
        assertThat(forHunter.hint2()).isEqualTo("Deuxieme indice");
        assertThat(forHunter.hint3()).isNull();
        assertThat(forHunter.lockedHints()).isEqualTo(1);
        assertThat(forFree.hint2()).isNull();
        assertThat(forFree.lockedHints()).isEqualTo(2);
        assertThat(bounties.hunt(free.getId()).leaderboard())
                .anyMatch(e -> "CHASSEUR".equals(e.plan()));

        // Abonnement expire : la derniere cle ne se collecte plus.
        expire(hunter);
        GameResultResponse paused = play(hunter, quizB, 3);
        assertThat(paused.keyFound()).isNull();
        assertThat(bounties.get(bountyId).status()).isEqualTo("RUNNING");

        // Reabonne : il collecte et gagne.
        subscriptions.gift(null, hunter.getId(), "LEGENDE", 30, "test");
        GameResultResponse last = play(hunter, quizB, 3);
        assertThat(last.keyFound()).isNotNull();
        assertThat(last.keyFound().wonBounty()).isTrue();
    }

    @Test
    void configIsValidated() {
        Long boss = data.superAdmin().getId();
        assertApiError(ErrorCode.SETTING_INVALID,
                () -> subscriptions.setConfig(boss, new Config(true, new BigDecimal("101"), 3)));
        assertApiError(ErrorCode.SETTING_INVALID,
                () -> subscriptions.setConfig(boss, new Config(true, BigDecimal.TEN, 0)));
        assertApiError(ErrorCode.VALIDATION_ERROR,
                () -> subscriptions.updatePlan(boss, "FREE", "Gratuit", 0, 0, true));
        Config saved = subscriptions.setConfig(boss, new Config(false, new BigDecimal("12.5"), 5));
        assertThat(saved.leaderPercent()).isEqualByComparingTo("12.5");
        assertThat(saved.reminderDays()).isEqualTo(5);
    }

    // --- Outils -------------------------------------------------------------------

    private void enable() {
        subscriptions.setConfig(null, new Config(true, BigDecimal.TEN, 3));
    }

    private long price(String plan) {
        return subscriptions.credits(subscriptions.plan(plan));
    }

    private User funded(long credits) {
        User player = data.player();
        data.credit(player.getId(), BalanceType.CREDIT, credits);
        return player;
    }

    /** Fait comme si la periode avait commence {@code ago} plus tot. */
    private void shiftPeriod(User player, Duration ago) {
        jdbc.update("UPDATE user_subscriptions SET period_start = ?, period_end = ? WHERE user_id = ?",
                Timestamp.from(Instant.now().minus(ago)),
                Timestamp.from(Instant.now().minus(ago).plus(Duration.ofDays(SubscriptionService.PERIOD_DAYS))),
                player.getId());
    }

    private void expire(User player) {
        jdbc.update("UPDATE user_subscriptions SET period_start = ?, period_end = ? WHERE user_id = ?",
                Timestamp.from(Instant.now().minus(Duration.ofDays(31))),
                Timestamp.from(Instant.now().minus(Duration.ofMinutes(1))), player.getId());
    }

    private Long runningBounty(Long quizA, Long quizB) {
        Long boss = data.superAdmin().getId();
        AdminDetail draft = bounties.create(boss, new CreateRequest("Prime", 5_000L, true, 2));
        AdminKey a = draft.keys().get(0);
        AdminKey b = draft.keys().get(1);
        bounties.updateKey(boss, draft.id(), a.id(),
                new KeyRequest(a.name(), a.color(), "Premier indice", quizA, "Deuxieme indice", "Troisieme indice"));
        bounties.updateKey(boss, draft.id(), b.id(), new KeyRequest(b.name(), b.color(), null, quizB));
        bounties.start(boss, draft.id());
        return draft.id();
    }

    private GameResultResponse play(User player, Long quizId, int correct) {
        GameStartResponse game = gameService.start(player.getId(), quizId, IP, UA);
        GameStartResponse.CurrentQuestion current = game.current();
        GameTurnResponse turn = null;
        for (int i = 0; current != null; i++) {
            Long questionId = current.question().id();
            Long choiceId = i < correct ? data.correctChoice(questionId) : data.wrongChoice(questionId);
            turn = gameService.answer(player.getId(), game.sessionId(), new AnswerQuestionDto(questionId, choiceId));
            current = turn.next();
        }
        return turn.result();
    }
}
