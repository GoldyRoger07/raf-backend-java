package com.raikiservice.raf.invite.service;

import java.util.Map;
import java.util.UUID;

import com.raikiservice.raf.auth.domain.User;
import com.raikiservice.raf.common.error.ErrorCode;
import com.raikiservice.raf.common.settings.SettingKeys;
import com.raikiservice.raf.common.settings.SettingsService;
import com.raikiservice.raf.game.service.GameService;
import com.raikiservice.raf.invite.service.FirstSoloInviteService.Config;
import com.raikiservice.raf.invite.service.FirstSoloInviteService.PlayerInvite;
import com.raikiservice.raf.invite.service.FirstSoloInviteService.QuizMode;
import com.raikiservice.raf.invite.service.FirstSoloInviteService.Texts;
import com.raikiservice.raf.notification.service.NotificationInboxService;
import com.raikiservice.raf.notification.web.dto.PushSubscriptionDto;
import com.raikiservice.raf.support.IntegrationTest;
import com.raikiservice.raf.support.TestData;
import com.raikiservice.raf.wallet.domain.BalanceType;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

/** Invitation au premier quiz solo : fenetre, quiz propose, emails et push, reglages. */
class FirstSoloInviteTest extends IntegrationTest {

    private static final Texts NO_TEXTS = new Texts("", "", "", "", "", "", "");

    @Autowired private FirstSoloInviteService invites;
    @Autowired private FirstSoloInviteScheduler scheduler;
    @Autowired private GameService gameService;
    @Autowired private NotificationInboxService inboxService;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private SettingsService settingsService;

    @AfterEach
    void reset() {
        jdbc.update("DELETE FROM app_settings WHERE setting_key LIKE 'app.first_solo_invite.%'");
        jdbc.update("DELETE FROM app_settings WHERE setting_key = 'app.subscription.enabled'");
    }

    private Config config(boolean enabled, QuizMode mode, Long quizId, int popupMax) {
        return new Config(enabled, mode, quizId, true, 3_600, popupMax, true, true, 0, 3, 2, NO_TEXTS);
    }

    private Long soloQuiz() {
        return data.soloQuiz(data.categoryWithQuestions(60), 5);
    }

    @Test
    void nothingIsShownWhileTheSwitchIsOff() {
        soloQuiz();
        User player = data.player();
        assertThat(invites.enabled()).isFalse();
        assertThat(invites.forPlayer(player.getId())).isEmpty();
        assertThat(invites.dueUserIds(100_000)).isEmpty();
    }

    @Test
    void theWindowShowsAtOnceThenWaitsForTheDelayUpToTheMaximum() {
        Long quizId = soloQuiz();
        invites.update(null, config(true, QuizMode.SPECIFIC, quizId, 2));
        User player = data.player();

        PlayerInvite first = invites.forPlayer(player.getId()).orElseThrow();
        assertThat(first.waitSeconds()).isZero();
        assertThat(first.quizId()).isEqualTo(quizId);
        assertThat(first.priceCredits()).isEqualTo(TestData.SOLO_ENTRY);
        assertThat(first.title()).isNull();

        invites.popupShown(player.getId(), quizId);
        invites.popupDismissed(player.getId());
        assertThat(invites.forPlayer(player.getId()).orElseThrow().waitSeconds()).isBetween(3_500L, 3_600L);

        invites.popupShown(player.getId(), quizId);
        assertThat(invites.forPlayer(player.getId())).isEmpty();

        // Sans limite : la fenetre revient toujours.
        invites.update(null, config(true, QuizMode.SPECIFIC, quizId, 0));
        assertThat(invites.forPlayer(player.getId())).isPresent();
    }

    @Test
    void anUnavailableChosenQuizIsReplacedByAnOpenOne() {
        Long hidden = soloQuiz();
        Long open = soloQuiz();
        invites.update(null, config(true, QuizMode.SPECIFIC, hidden, 5));
        jdbc.update("UPDATE quizzes SET hidden = TRUE WHERE id = ?", hidden);
        User player = data.player();

        PlayerInvite invite = invites.forPlayer(player.getId()).orElseThrow();
        assertThat(invite.quizId()).isNotEqualTo(hidden);
        assertThat(open).isNotNull();
    }

    @Test
    void theRandomDrawIsKeptForThePlayer() {
        soloQuiz();
        soloQuiz();
        invites.update(null, config(true, QuizMode.RANDOM, null, 0));
        User player = data.player();

        Long drawn = invites.forPlayer(player.getId()).orElseThrow().quizId();
        invites.popupShown(player.getId(), drawn);
        for (int i = 0; i < 5; i++) {
            assertThat(invites.forPlayer(player.getId()).orElseThrow().quizId()).isEqualTo(drawn);
        }
    }

    @Test
    void aPlayerWhoPlayedSoloIsNoLongerInvited() {
        Long quizId = soloQuiz();
        invites.update(null, config(true, QuizMode.SPECIFIC, quizId, 0));
        User player = data.player();
        assertThat(invites.forPlayer(player.getId())).isPresent();

        data.credit(player.getId(), BalanceType.CREDIT, TestData.SOLO_ENTRY);
        gameService.start(player.getId(), quizId, "127.0.0.1", "junit", null);

        assertThat(invites.forPlayer(player.getId())).isEmpty();
        assertThat(invites.dueUserIds(100_000)).doesNotContain(player.getId());
    }

    @Test
    void emailAndPushLeadToTheQuizThenRelaunchUpToTheMaximum() {
        Long quizId = soloQuiz();
        invites.update(null, config(true, QuizMode.SPECIFIC, quizId, 0));
        User player = data.player();
        inboxService.subscribe(player.getId(), new PushSubscriptionDto("https://push.example.test/" + UUID.randomUUID(),
                new PushSubscriptionDto.Keys("cle-p256dh", "cle-auth")), "junit");

        assertThat(invites.dueUserIds(100_000)).contains(player.getId());
        scheduler.deliver(invites.prepareSend(player.getId()).orElseThrow());

        assertThat(mails.to(player.getEmail())).singleElement()
                .satisfies(mail -> assertThat(mail.html()).contains("/quiz/" + quizId + "?invitation=email"));
        assertThat(pushes.to(player.getId())).singleElement()
                .satisfies(push -> assertThat(push.payload()).contains("/quiz/" + quizId + "?invitation=push"));
        assertThat(invites.stats().emailsSent()).isPositive();

        // Relance seulement apres l'intervalle (3 jours).
        assertThat(invites.dueUserIds(100_000)).doesNotContain(player.getId());
        jdbc.update("UPDATE first_solo_invites SET last_sent_at = last_sent_at - INTERVAL 4 DAY WHERE user_id = ?",
                player.getId());
        assertThat(invites.dueUserIds(100_000)).contains(player.getId());
        scheduler.deliver(invites.prepareSend(player.getId()).orElseThrow());

        // Deux envois au plus.
        jdbc.update("UPDATE first_solo_invites SET last_sent_at = last_sent_at - INTERVAL 4 DAY WHERE user_id = ?",
                player.getId());
        assertThat(invites.dueUserIds(100_000)).doesNotContain(player.getId());

        invites.clicked(player.getId(), FirstSoloInviteService.Channel.EMAIL);
        Integer clicks = jdbc.queryForObject("SELECT email_clicks FROM first_solo_invites WHERE user_id = ?",
                Integer.class, player.getId());
        assertThat(clicks).isEqualTo(1);
    }

    @Test
    void theFirstSendWaitsTheChosenHoursAfterVerification() {
        Long quizId = soloQuiz();
        invites.update(null, new Config(true, QuizMode.SPECIFIC, quizId, true, 3_600, 0, true, true, 24, 3, 2,
                NO_TEXTS));
        User player = data.player();
        assertThat(invites.dueUserIds(100_000)).doesNotContain(player.getId());
        // La fenetre, elle, s'affiche des la verification de l'email.
        assertThat(invites.forPlayer(player.getId())).isPresent();
    }

    @Test
    void inSubscriptionModeThereIsNoPriceNorPrize() {
        Long quizId = soloQuiz();
        invites.update(null, config(true, QuizMode.SPECIFIC, quizId, 0));
        User player = data.player();
        PlayerInvite paid = invites.forPlayer(player.getId()).orElseThrow();
        assertThat(paid.subscription()).isFalse();
        assertThat(paid.prizeHtg()).isEqualTo(TestData.SOLO_PRIZE);

        settingsService.update(null, SettingKeys.APP_SUBSCRIPTION_ENABLED, "true");
        PlayerInvite invite = invites.forPlayer(player.getId()).orElseThrow();
        assertThat(invite.subscription()).isTrue();
        assertThat(invite.priceCredits()).isZero();
        assertThat(invite.prizeHtg()).isNull();
        assertThat(invites.view().subscriptionMode()).isTrue();

        // {prix} et {prime} restent vides dans l'email et le push.
        invites.update(null, new Config(true, QuizMode.SPECIFIC, quizId, true, 3_600, 0, true, true, 0, 3, 2,
                new Texts("", "", "", "", "Joue a {titre} {prix} {prime}", "", "")));
        assertThat(invites.prepareSend(player.getId()).orElseThrow().pushBody())
                .isEqualTo("Joue a " + jdbc.queryForObject("SELECT title FROM quizzes WHERE id = ?", String.class,
                        quizId));
    }

    @Test
    void settingsAreChecked() {
        assertApiError(ErrorCode.SETTING_INVALID,
                () -> invites.update(null, config(true, QuizMode.SPECIFIC, null, 5)));
        Long quizId = soloQuiz();
        assertApiError(ErrorCode.SETTING_INVALID, () -> invites.update(null, new Config(true, QuizMode.SPECIFIC,
                quizId, true, 3_600, 5, true, true, 0, 3, 2,
                new Texts("Salut {nom}", "", "", "", "", "", ""))));
        assertApiError(ErrorCode.SETTING_INVALID, () -> invites.update(null, new Config(true, QuizMode.RANDOM,
                null, true, 1, 5, true, true, 0, 3, 2, NO_TEXTS)));
    }

    @Test
    void anEmptyVariableLeavesNoStraySpace() {
        assertThat(FirstSoloInviteService.render("Lance « {titre} ». {offert}",
                Map.of("titre", "Histoire", "offert", ""))).isEqualTo("Lance « Histoire ».");
        assertThat(FirstSoloInviteService.render("Gagne {prime} !", Map.of("prime", "500 HTG")))
                .isEqualTo("Gagne 500 HTG !");
    }
}
