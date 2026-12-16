package com.raikiservice.raf.invite.service;

import java.util.List;
import java.util.UUID;

import com.raikiservice.raf.auth.domain.User;
import com.raikiservice.raf.common.error.ErrorCode;
import com.raikiservice.raf.invite.service.FirstSoloInviteService.QuizMode;
import com.raikiservice.raf.invite.service.InstallInviteService.Config;
import com.raikiservice.raf.invite.service.InstallInviteService.Texts;
import com.raikiservice.raf.notification.service.NotificationInboxService;
import com.raikiservice.raf.notification.web.dto.PushSubscriptionDto;
import com.raikiservice.raf.support.IntegrationTest;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

/** Invitation a installer l'app, et regles communes des invitations (ordre, ecart). */
class InstallInviteTest extends IntegrationTest {

    private static final Texts NO_TEXTS = new Texts("", "", "", "", "", "", "");

    @Autowired private InstallInviteService invites;
    @Autowired private InstallInviteScheduler scheduler;
    @Autowired private AppInstallService installs;
    @Autowired private InviteSettings inviteSettings;
    @Autowired private InvitesService invitesService;
    @Autowired private FirstSoloInviteService firstSolo;
    @Autowired private NotificationInboxService inboxService;
    @Autowired private JdbcTemplate jdbc;

    @AfterEach
    void reset() {
        jdbc.update("DELETE FROM app_settings WHERE setting_key LIKE 'app.install_invite.%' "
                + "OR setting_key LIKE 'app.invites.%' OR setting_key LIKE 'app.first_solo_invite.%'");
    }

    private Config config(boolean enabled, int popupMax, int firstSendHours) {
        return new Config(enabled, true, 3_600, popupMax, true, true, firstSendHours, 3, 2, NO_TEXTS);
    }

    /** Un entrainement termine : la partie qui rend le joueur concerne. */
    private void finishedPractice(Long userId, int hoursAgo) {
        Long categoryId = data.categoryWithQuestions(5);
        jdbc.update("INSERT INTO practice_sessions (user_id, category_id, question_count, started_at, finished_at) "
                + "VALUES (?, ?, 5, NOW(6) - INTERVAL ? HOUR, NOW(6) - INTERVAL ? HOUR)",
                userId, categoryId, hoursAgo, hoursAgo);
    }

    @Test
    void nothingIsShownWhileTheSwitchIsOff() {
        User player = data.player();
        finishedPractice(player.getId(), 48);
        assertThat(invites.enabled()).isFalse();
        assertThat(invites.forPlayer(player.getId())).isEmpty();
        assertThat(invites.dueUserIds(100_000)).isEmpty();
    }

    @Test
    void aPlayerIsInvitedOnlyAfterAFinishedGameAndUntilTheAppIsInstalled() {
        invites.update(null, config(true, 0, 0));
        User player = data.player();
        assertThat(invites.forPlayer(player.getId())).isEmpty();

        finishedPractice(player.getId(), 1);
        assertThat(invites.forPlayer(player.getId())).isPresent();
        assertThat(invites.dueUserIds(100_000)).contains(player.getId());

        invites.popupShown(player.getId());
        installs.installed(player.getId(), "android");
        assertThat(installs.isInstalled(player.getId())).isTrue();
        assertThat(invites.forPlayer(player.getId())).isEmpty();
        assertThat(invites.dueUserIds(100_000)).doesNotContain(player.getId());
        assertThat(invites.stats().installedAfter()).isPositive();
    }

    @Test
    void theWindowWaitsForTheDelayUpToTheMaximum() {
        invites.update(null, config(true, 2, 0));
        User player = data.player();
        finishedPractice(player.getId(), 1);

        assertThat(invites.forPlayer(player.getId()).orElseThrow().waitSeconds()).isZero();
        invites.popupShown(player.getId());
        invites.popupDismissed(player.getId());
        assertThat(invites.forPlayer(player.getId()).orElseThrow().waitSeconds()).isBetween(3_500L, 3_600L);
        invites.popupShown(player.getId());
        assertThat(invites.forPlayer(player.getId())).isEmpty();
    }

    @Test
    void theFirstSendWaitsTheChosenHoursAfterTheFirstGame() {
        invites.update(null, config(true, 0, 24));
        User player = data.player();
        finishedPractice(player.getId(), 2);
        assertThat(invites.dueUserIds(100_000)).doesNotContain(player.getId());
        assertThat(invites.forPlayer(player.getId())).isPresent();

        jdbc.update("UPDATE practice_sessions SET finished_at = finished_at - INTERVAL 1 DAY WHERE user_id = ?",
                player.getId());
        assertThat(invites.dueUserIds(100_000)).contains(player.getId());
    }

    @Test
    void emailAndPushLeadToTheInstallPage() {
        invites.update(null, config(true, 0, 0));
        User player = data.player();
        finishedPractice(player.getId(), 1);
        inboxService.subscribe(player.getId(), new PushSubscriptionDto("https://push.example.test/" + UUID.randomUUID(),
                new PushSubscriptionDto.Keys("cle-p256dh", "cle-auth")), "junit");

        scheduler.deliver(invites.prepareSend(player.getId()).orElseThrow());
        assertThat(mails.to(player.getEmail())).singleElement()
                .satisfies(mail -> assertThat(mail.html()).contains("/installer?installation=email"));
        assertThat(pushes.to(player.getId())).singleElement()
                .satisfies(push -> assertThat(push.payload()).contains("/installer?installation=push"));
        assertThat(invites.dueUserIds(100_000)).doesNotContain(player.getId());

        invites.clicked(player.getId(), InstallInviteService.Channel.EMAIL);
        assertThat(jdbc.queryForObject("SELECT email_clicks FROM player_invites WHERE kind = 'INSTALL' "
                + "AND user_id = ?", Integer.class, player.getId())).isEqualTo(1);
    }

    @Test
    void twoInvitationsAreSpacedByTheGap() {
        Long quizId = data.soloQuiz(data.categoryWithQuestions(60), 5);
        firstSolo.update(null, new FirstSoloInviteService.Config(true, QuizMode.SPECIFIC, quizId, true, 3_600, 0,
                true, true, 0, 3, 2, new FirstSoloInviteService.Texts("", "", "", "", "", "", "")));
        invites.update(null, config(true, 0, 0));
        User player = data.player();
        finishedPractice(player.getId(), 1);

        assertThat(firstSolo.prepareSend(player.getId())).isPresent();
        // L'invitation a installer attend l'ecart (24 h par defaut)...
        assertThat(invites.prepareSend(player.getId())).isEmpty();
        assertThat(invites.dueUserIds(100_000)).doesNotContain(player.getId());

        // ... et part tout de suite sans ecart.
        inviteSettings.update(null, List.of(InviteKind.FIRST_SOLO, InviteKind.INSTALL), 0);
        jdbc.update("UPDATE player_invites SET skipped_until = NULL WHERE user_id = ?", player.getId());
        assertThat(invites.prepareSend(player.getId())).isPresent();
    }

    @Test
    void theOrderIsSavedAndBothInvitationsReachThePlayer() {
        assertThat(inviteSettings.order()).containsExactly(InviteKind.FIRST_SOLO, InviteKind.INSTALL);
        invitesService.update(null, new InvitesService.OrderRequest(List.of(InviteKind.INSTALL, InviteKind.FIRST_SOLO), 12));
        assertThat(invitesService.overview().order()).containsExactly(InviteKind.INSTALL, InviteKind.FIRST_SOLO);
        assertThat(invitesService.overview().gapHours()).isEqualTo(12);
        assertThat(invitesService.overview().invites()).extracting(InvitesService.Summary::kind)
                .containsExactly(InviteKind.INSTALL, InviteKind.FIRST_SOLO);

        invites.update(null, config(true, 0, 0));
        User player = data.player();
        finishedPractice(player.getId(), 1);
        InvitesService.PlayerInvites forPlayer = invitesService.forPlayer(player.getId());
        assertThat(forPlayer.order()).first().isEqualTo(InviteKind.INSTALL);
        assertThat(forPlayer.install()).isNotNull();
        assertThat(forPlayer.firstSolo()).isNull();

        assertApiError(ErrorCode.SETTING_INVALID, () -> inviteSettings.update(null, List.of(InviteKind.INSTALL), 0));
        assertApiError(ErrorCode.SETTING_INVALID, () -> inviteSettings.update(null,
                List.of(InviteKind.INSTALL, InviteKind.FIRST_SOLO), 500));
    }

    @Test
    void settingsAreChecked() {
        assertApiError(ErrorCode.SETTING_INVALID, () -> invites.update(null,
                new Config(true, true, 3_600, 5, true, true, 0, 3, 2, new Texts("Salut {titre}", "", "", "", "", "", ""))));
        assertApiError(ErrorCode.SETTING_INVALID, () -> invites.update(null,
                new Config(true, true, 1, 5, true, true, 0, 3, 2, NO_TEXTS)));
    }
}
