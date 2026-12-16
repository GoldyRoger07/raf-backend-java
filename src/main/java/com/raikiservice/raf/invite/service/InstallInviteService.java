package com.raikiservice.raf.invite.service;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.raikiservice.raf.auth.domain.User;
import com.raikiservice.raf.auth.domain.UserStatus;
import com.raikiservice.raf.auth.repository.UserRepository;
import com.raikiservice.raf.common.error.ApiException;
import com.raikiservice.raf.common.error.ErrorCode;
import com.raikiservice.raf.common.settings.SettingKeys;
import com.raikiservice.raf.common.settings.SettingsService;
import com.raikiservice.raf.notification.domain.NotificationChannel;
import com.raikiservice.raf.notification.domain.NotificationType;
import com.raikiservice.raf.notification.service.NotificationPreferenceService;
import com.raikiservice.raf.quiz.service.QuizAccess;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Invitation a installer l'app, reglable au back-office (ADMIN, SUPER_ADMIN), dans le meme
 * ecran que l'invitation au premier quiz solo.
 *
 * <p><strong>Qui est invite.</strong> Un joueur actif (hors equipe et comptes de test),
 * email verifie, qui a termine au moins une partie (solo, groupe ou entrainement) et dont
 * l'app n'a jamais ete ouverte installee, sur aucun appareil ({@link AppInstallService}).
 * Tout s'arrete des que l'app est ouverte installee.
 *
 * <p><strong>Fenetre dans l'app.</strong> Le bouton ouvre la fenetre d'installation de
 * Chrome quand il la propose, sinon la page des etapes (/installer). Elle revient apres un
 * delai compte depuis sa fermeture, jusqu'a un nombre maximum d'affichages (0 = sans
 * limite). L'app ne l'affiche pas sur un appareil ou elle tourne deja installee.
 *
 * <p><strong>Email et push</strong> : premier envoi quelques heures apres la premiere
 * partie terminee, puis relances espacees jusqu'a un maximum ({@link InstallInviteScheduler}),
 * en respectant l'ecart entre deux invitations ({@link InviteSettings}). Le lien mene a
 * /installer.
 *
 * <p>Interrupteur general coupe par defaut : rien n'est affiche ni envoye.
 */
@Service
@RequiredArgsConstructor
public class InstallInviteService {

    public static final InviteKind KIND = InviteKind.INSTALL;

    public static final int POPUP_DELAY_DEFAULT = 86_400;
    public static final int POPUP_DELAY_MIN = FirstSoloInviteService.POPUP_DELAY_MIN;
    public static final int POPUP_DELAY_MAX = FirstSoloInviteService.POPUP_DELAY_MAX;
    public static final int POPUP_MAX_DEFAULT = 3;
    public static final int POPUP_MAX_MAX = FirstSoloInviteService.POPUP_MAX_MAX;
    public static final int FIRST_SEND_HOURS_DEFAULT = 24;
    public static final int FIRST_SEND_HOURS_MAX = FirstSoloInviteService.FIRST_SEND_HOURS_MAX;
    public static final int RESEND_DAYS_DEFAULT = 4;
    public static final int RESEND_DAYS_MIN = FirstSoloInviteService.RESEND_DAYS_MIN;
    public static final int RESEND_DAYS_MAX = FirstSoloInviteService.RESEND_DAYS_MAX;
    public static final int MAX_SENDS_DEFAULT = 2;
    public static final int MAX_SENDS_MIN = FirstSoloInviteService.MAX_SENDS_MIN;
    public static final int MAX_SENDS_MAX = FirstSoloInviteService.MAX_SENDS_MAX;

    public static final int TITLE_MAX = FirstSoloInviteService.TITLE_MAX;
    public static final int BODY_MAX = FirstSoloInviteService.BODY_MAX;
    public static final int BUTTON_MAX = FirstSoloInviteService.BUTTON_MAX;
    public static final int EMAIL_BODY_MAX = FirstSoloInviteService.EMAIL_BODY_MAX;

    /** Joueur ecarte (plus concerne au moment de l'envoi) : reexamine le lendemain. */
    private static final Duration SKIP_INELIGIBLE = Duration.ofDays(1);

    public static final List<String> VARIABLES = List.of("prenom");

    public static final Texts DEFAULT_TEXTS = new Texts(
            "Installe RAF sur ton téléphone",
            "Ouvre RAF en un geste, en plein écran, et reçois les alertes des nouveaux quiz.",
            "Installer",
            "{prenom}, installe RAF",
            "Garde RAF sur ton écran d'accueil : un geste pour jouer, et les alertes des nouveaux quiz.",
            "Installe RAF sur ton téléphone",
            "Ajoute RAF à ton écran d'accueil : l'app s'ouvre en un geste, en plein écran, et tu reçois les "
                    + "alertes des nouveaux quiz. C'est gratuit, léger et sans passer par le Play Store.");

    private static final Pattern VARIABLE = Pattern.compile("\\{([^{}]*)}");
    private static final String PREFIX = SettingKeys.APP_INSTALL_INVITE + ".";

    private final SettingsService settingsService;
    private final JdbcTemplate jdbc;
    private final UserRepository userRepository;
    private final QuizAccess quizAccess;
    private final AppInstallService appInstallService;
    private final InviteSettings inviteSettings;
    private final NotificationPreferenceService preferenceService;

    /** Clic menant a l'installation. */
    public enum Channel {
        POPUP, EMAIL, PUSH
    }

    /** Titres et textes ; un champ vide reprend le texte par defaut. */
    public record Texts(String popupTitle, String popupBody, String popupButton, String pushTitle,
            String pushBody, String emailSubject, String emailBody) {
    }

    public record Config(boolean enabled, boolean popupEnabled, int popupDelaySeconds, int popupMax,
            boolean emailEnabled, boolean pushEnabled, int firstSendHours, int resendDays, int maxSends,
            Texts texts) {
    }

    /**
     * @param invited joueurs qui ont recu au moins une invitation (fenetre ou envoi)
     * @param installedAfter joueurs invites qui ont ouvert l'app installee apres leur invitation
     * @param installedPlayers joueurs (hors test) dont l'app a deja ete ouverte installee
     */
    public record Stats(long invited, long popupsShown, long emailsSent, long pushesSent, long popupClicks,
            long emailClicks, long pushClicks, long installedAfter, double conversionPercent,
            long installedPlayers) {
    }

    public record Bounds(int popupDelayMin, int popupDelayMax, int popupMaxMax, int firstSendHoursMax,
            int resendDaysMin, int resendDaysMax, int maxSendsMin, int maxSendsMax, int titleMax, int bodyMax,
            int buttonMax, int emailBodyMax) {
    }

    /** Ecran du back-office : reglages, textes par defaut, joueurs en attente, statistiques. */
    public record ConfigView(Config config, Texts defaults, List<String> variables, Bounds bounds,
            long waitingPlayers, Stats stats) {
    }

    /**
     * Invitation du joueur pour l'app ; textes personnalises tels quels (null = texte par
     * defaut, traduit par l'app).
     *
     * @param waitSeconds 0 : a afficher maintenant ; sinon delai avant le prochain affichage
     */
    public record PlayerInvite(long waitSeconds, String firstName, String title, String body, String button) {
    }

    /** Envoi prepare par {@link #prepareSend}, remis par la tache planifiee. */
    public record Outgoing(Long userId, String email, String firstName, boolean sendEmail, boolean sendPush,
            String pushTitle, String pushBody, String emailSubject, String emailBody) {
    }

    // =================================================================================
    // Reglages
    // =================================================================================

    @Transactional(readOnly = true)
    public boolean enabled() {
        return flag("enabled", false);
    }

    @Transactional(readOnly = true)
    public Config config() {
        Texts texts = new Texts(text("popup.title"), text("popup.body"), text("popup.button"),
                text("push.title"), text("push.body"), text("email.subject"), text("email.body"));
        return new Config(flag("enabled", false), flag("popup.enabled", true),
                number("popup.delay_seconds", POPUP_DELAY_DEFAULT, POPUP_DELAY_MIN, POPUP_DELAY_MAX),
                number("popup.max", POPUP_MAX_DEFAULT, 0, POPUP_MAX_MAX), flag("email.enabled", true),
                flag("push.enabled", true),
                number("send.first_after_hours", FIRST_SEND_HOURS_DEFAULT, 0, FIRST_SEND_HOURS_MAX),
                number("send.every_days", RESEND_DAYS_DEFAULT, RESEND_DAYS_MIN, RESEND_DAYS_MAX),
                number("send.max", MAX_SENDS_DEFAULT, MAX_SENDS_MIN, MAX_SENDS_MAX), texts);
    }

    @Transactional(readOnly = true)
    public ConfigView view() {
        long waiting = count("SELECT COUNT(*) FROM users u LEFT JOIN player_invites i "
                + "ON i.user_id = u.id AND i.kind = 'INSTALL' WHERE i.first_invited_at IS NULL AND " + CANDIDATE,
                Timestamp.from(Instant.now()));
        return new ConfigView(config(), DEFAULT_TEXTS, VARIABLES,
                new Bounds(POPUP_DELAY_MIN, POPUP_DELAY_MAX, POPUP_MAX_MAX, FIRST_SEND_HOURS_MAX, RESEND_DAYS_MIN,
                        RESEND_DAYS_MAX, MAX_SENDS_MIN, MAX_SENDS_MAX, TITLE_MAX, BODY_MAX, BUTTON_MAX,
                        EMAIL_BODY_MAX),
                waiting, stats());
    }

    /** Chaque valeur changee est enregistree et tracee au journal d'audit (SettingsService). */
    @Transactional
    public ConfigView update(Long adminId, Config config) {
        if (config == null || config.texts() == null) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Reglages incomplets.");
        }
        range("Le delai de reapparition", config.popupDelaySeconds(), POPUP_DELAY_MIN, POPUP_DELAY_MAX, " secondes");
        range("Le nombre d'affichages", config.popupMax(), 0, POPUP_MAX_MAX, "");
        range("Le premier envoi", config.firstSendHours(), 0, FIRST_SEND_HOURS_MAX, " heures");
        range("L'intervalle des relances", config.resendDays(), RESEND_DAYS_MIN, RESEND_DAYS_MAX, " jours");
        range("Le nombre d'envois", config.maxSends(), MAX_SENDS_MIN, MAX_SENDS_MAX, "");
        Texts t = config.texts();
        checkText("Le titre de la fenetre", t.popupTitle(), TITLE_MAX);
        checkText("Le texte de la fenetre", t.popupBody(), BODY_MAX);
        checkText("Le bouton de la fenetre", t.popupButton(), BUTTON_MAX);
        checkText("Le titre du push", t.pushTitle(), TITLE_MAX);
        checkText("Le texte du push", t.pushBody(), BODY_MAX);
        checkText("L'objet de l'email", t.emailSubject(), TITLE_MAX);
        checkText("Le texte de l'email", t.emailBody(), EMAIL_BODY_MAX);

        put(adminId, "enabled", String.valueOf(config.enabled()));
        put(adminId, "popup.enabled", String.valueOf(config.popupEnabled()));
        put(adminId, "popup.delay_seconds", String.valueOf(config.popupDelaySeconds()));
        put(adminId, "popup.max", String.valueOf(config.popupMax()));
        put(adminId, "email.enabled", String.valueOf(config.emailEnabled()));
        put(adminId, "push.enabled", String.valueOf(config.pushEnabled()));
        put(adminId, "send.first_after_hours", String.valueOf(config.firstSendHours()));
        put(adminId, "send.every_days", String.valueOf(config.resendDays()));
        put(adminId, "send.max", String.valueOf(config.maxSends()));
        put(adminId, "popup.title", clean(t.popupTitle()));
        put(adminId, "popup.body", clean(t.popupBody()));
        put(adminId, "popup.button", clean(t.popupButton()));
        put(adminId, "push.title", clean(t.pushTitle()));
        put(adminId, "push.body", clean(t.pushBody()));
        put(adminId, "email.subject", clean(t.emailSubject()));
        put(adminId, "email.body", clean(t.emailBody()));
        return view();
    }

    // =================================================================================
    // Joueur : la fenetre dans l'app
    // =================================================================================

    /** Invitation a afficher (maintenant ou plus tard), ou vide si le joueur n'est pas concerne. */
    @Transactional(readOnly = true)
    public Optional<PlayerInvite> forPlayer(Long userId) {
        Config config = config();
        if (!config.enabled() || !config.popupEnabled()) {
            return Optional.empty();
        }
        User user = userRepository.findById(userId).orElse(null);
        if (!eligible(user)) {
            return Optional.empty();
        }
        Row row = row(userId);
        if (row != null && config.popupMax() > 0 && row.popupsShown() >= config.popupMax()) {
            return Optional.empty();
        }
        long wait = 0;
        if (row != null && row.popupsShown() > 0) {
            Instant since = latest(row.lastPopupAt(), row.lastDismissedAt());
            if (since != null) {
                wait = Math.max(0, Duration.between(Instant.now(),
                        since.plusSeconds(config.popupDelaySeconds())).toSeconds());
            }
        }
        Texts texts = config.texts();
        return Optional.of(new PlayerInvite(wait, user.getFirstName(), blankToNull(texts.popupTitle()),
                blankToNull(texts.popupBody()), blankToNull(texts.popupButton())));
    }

    @Transactional
    public void popupShown(Long userId) {
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.update("INSERT INTO player_invites (kind, user_id, first_invited_at, popups_shown, last_popup_at) "
                + "VALUES ('INSTALL', ?, ?, 1, ?) ON DUPLICATE KEY UPDATE popups_shown = popups_shown + 1, "
                + "last_popup_at = VALUES(last_popup_at), "
                + "first_invited_at = COALESCE(first_invited_at, VALUES(first_invited_at))", userId, now, now);
    }

    @Transactional
    public void popupDismissed(Long userId) {
        jdbc.update("UPDATE player_invites SET last_dismissed_at = ? WHERE kind = 'INSTALL' AND user_id = ?",
                Timestamp.from(Instant.now()), userId);
    }

    /** Le joueur a suivi l'invitation (bouton de la fenetre, lien de l'email ou du push). */
    @Transactional
    public void clicked(Long userId, Channel channel) {
        if (channel == null) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Canal manquant.");
        }
        String column = switch (channel) {
            case POPUP -> "popup_clicks";
            case EMAIL -> "email_clicks";
            case PUSH -> "push_clicks";
        };
        jdbc.update("UPDATE player_invites SET " + column + " = " + column + " + 1 "
                + "WHERE kind = 'INSTALL' AND user_id = ?", userId);
    }

    // =================================================================================
    // Email et push (InstallInviteScheduler)
    // =================================================================================

    /**
     * Joueurs dont le prochain envoi est du : premiere partie terminee depuis assez
     * longtemps, app jamais installee, sous le nombre d'envois, derniere relance assez
     * ancienne.
     */
    @Transactional(readOnly = true)
    public List<Long> dueUserIds(int limit) {
        Config config = config();
        if (!config.enabled() || (!config.emailEnabled() && !config.pushEnabled())) {
            return List.of();
        }
        Instant now = Instant.now();
        Timestamp playedBefore = Timestamp.from(now.minus(Duration.ofHours(config.firstSendHours())));
        return jdbc.queryForList("SELECT u.id FROM users u LEFT JOIN player_invites i "
                + "ON i.user_id = u.id AND i.kind = 'INSTALL' "
                + "WHERE " + CANDIDATE + " AND (EXISTS (SELECT 1 FROM game_sessions g WHERE g.user_id = u.id "
                + "  AND g.status = 'SUBMITTED' AND g.submitted_at <= ?) "
                + "  OR EXISTS (SELECT 1 FROM practice_sessions p WHERE p.user_id = u.id AND p.finished_at <= ?)) "
                + "AND (i.user_id IS NULL OR ((i.skipped_until IS NULL OR i.skipped_until <= ?) "
                + "  AND i.sends < ? AND (i.sends = 0 OR i.last_sent_at <= ?))) "
                + "ORDER BY u.id LIMIT ?", Long.class,
                Timestamp.from(now), playedBefore, playedBefore, Timestamp.from(now), config.maxSends(),
                Timestamp.from(now.minus(Duration.ofDays(config.resendDays()))), limit);
    }

    /**
     * Verifie le joueur et compte l'envoi ; vide si rien ne doit partir (joueur plus
     * concerne, autre invitation recue trop recemment, canaux coupes par le joueur).
     */
    @Transactional
    public Optional<Outgoing> prepareSend(Long userId) {
        Config config = config();
        if (!config.enabled() || (!config.emailEnabled() && !config.pushEnabled())) {
            return Optional.empty();
        }
        User user = userRepository.findById(userId).orElse(null);
        Instant now = Instant.now();
        if (!eligible(user)) {
            skip(userId, now.plus(SKIP_INELIGIBLE));
            return Optional.empty();
        }
        Optional<Instant> spaced = inviteSettings.spacedUntil(userId, KIND);
        if (spaced.isPresent()) {
            skip(userId, spaced.get());
            return Optional.empty();
        }
        Timestamp at = Timestamp.from(now);
        jdbc.update("INSERT INTO player_invites (kind, user_id, first_invited_at, sends, last_sent_at) "
                + "VALUES ('INSTALL', ?, ?, 1, ?) ON DUPLICATE KEY UPDATE sends = sends + 1, "
                + "last_sent_at = VALUES(last_sent_at), skipped_until = NULL, "
                + "first_invited_at = COALESCE(first_invited_at, VALUES(first_invited_at))", userId, at, at);

        Set<NotificationChannel> allowed = preferenceService.enabledChannels(userId, NotificationType.INSTALL_INVITE);
        boolean email = config.emailEnabled() && allowed.contains(NotificationChannel.EMAIL);
        boolean push = config.pushEnabled() && allowed.contains(NotificationChannel.PUSH);
        if (!email && !push) {
            return Optional.empty();
        }
        Map<String, String> values = Map.of("prenom", user.getFirstName() == null ? "" : user.getFirstName());
        Texts t = config.texts();
        return Optional.of(new Outgoing(userId, user.getEmail(), user.getFirstName(), email, push,
                FirstSoloInviteService.render(or(t.pushTitle(), DEFAULT_TEXTS.pushTitle()), values),
                FirstSoloInviteService.render(or(t.pushBody(), DEFAULT_TEXTS.pushBody()), values),
                FirstSoloInviteService.render(or(t.emailSubject(), DEFAULT_TEXTS.emailSubject()), values),
                FirstSoloInviteService.render(or(t.emailBody(), DEFAULT_TEXTS.emailBody()), values)));
    }

    @Transactional
    public void recordDelivered(Long userId, boolean emailSent, boolean pushSent) {
        jdbc.update("UPDATE player_invites SET emails_sent = emails_sent + ?, pushes_sent = pushes_sent + ? "
                + "WHERE kind = 'INSTALL' AND user_id = ?", emailSent ? 1 : 0, pushSent ? 1 : 0, userId);
    }

    // =================================================================================
    // Statistiques
    // =================================================================================

    @Transactional(readOnly = true)
    public Stats stats() {
        long installed = count("SELECT COUNT(*) FROM app_installs a JOIN users u ON u.id = a.user_id "
                + "AND u.is_test = FALSE");
        return jdbc.queryForObject("SELECT COUNT(*), COALESCE(SUM(i.popups_shown), 0), "
                + "COALESCE(SUM(i.emails_sent), 0), COALESCE(SUM(i.pushes_sent), 0), "
                + "COALESCE(SUM(i.popup_clicks), 0), COALESCE(SUM(i.email_clicks), 0), "
                + "COALESCE(SUM(i.push_clicks), 0), "
                + "COALESCE(SUM(CASE WHEN a.first_installed_at >= i.first_invited_at THEN 1 ELSE 0 END), 0) "
                + "FROM player_invites i JOIN users u ON u.id = i.user_id AND u.is_test = FALSE "
                + "LEFT JOIN app_installs a ON a.user_id = i.user_id "
                + "WHERE i.kind = 'INSTALL' AND i.first_invited_at IS NOT NULL",
                (rs, n) -> {
                    long invited = rs.getLong(1);
                    long after = rs.getLong(8);
                    return new Stats(invited, rs.getLong(2), rs.getLong(3), rs.getLong(4), rs.getLong(5),
                            rs.getLong(6), rs.getLong(7), after,
                            invited == 0 ? 0 : Math.round(after * 1000.0 / invited) / 10.0, installed);
                });
    }

    // =================================================================================
    // Regles
    // =================================================================================

    /** Joueur actif hors equipe et test, email verifie, une partie terminee, app jamais installee. */
    private boolean eligible(User user) {
        if (user == null || user.getStatus() != UserStatus.ACTIVE || user.isTest() || !user.isEmailVerified()
                || quizAccess.isStaff(user.getId()) || appInstallService.isInstalled(user.getId())) {
            return false;
        }
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM game_sessions "
                + "WHERE user_id = ? AND status = 'SUBMITTED') OR EXISTS (SELECT 1 FROM practice_sessions "
                + "WHERE user_id = ? AND finished_at IS NOT NULL)", Boolean.class, user.getId(), user.getId()));
    }

    /**
     * Joueur concerne (alias u : users) : actif, hors test et equipe, email verifie, app
     * jamais installee. Parametre : maintenant. La partie terminee est verifiee a part.
     */
    private static final String CANDIDATE = "u.status = 'ACTIVE' AND u.is_test = FALSE "
            + "AND u.email_verified_at IS NOT NULL AND u.email_verified_at <= ? "
            + "AND NOT EXISTS (SELECT 1 FROM user_roles ur JOIN roles r ON r.id = ur.role_id "
            + "  WHERE ur.user_id = u.id AND r.name IN ('MODERATOR', 'ADMIN', 'SUPER_ADMIN')) "
            + "AND NOT EXISTS (SELECT 1 FROM app_installs a WHERE a.user_id = u.id)";

    private record Row(int popupsShown, Instant lastPopupAt, Instant lastDismissedAt) {
    }

    private Row row(Long userId) {
        return jdbc.query("SELECT popups_shown, last_popup_at, last_dismissed_at FROM player_invites "
                + "WHERE kind = 'INSTALL' AND user_id = ?", (rs, n) -> new Row(rs.getInt(1),
                        instant(rs.getTimestamp(2)), instant(rs.getTimestamp(3))), userId)
                .stream().findFirst().orElse(null);
    }

    private void skip(Long userId, Instant until) {
        jdbc.update("INSERT INTO player_invites (kind, user_id, skipped_until) VALUES ('INSTALL', ?, ?) "
                + "ON DUPLICATE KEY UPDATE skipped_until = VALUES(skipped_until)", userId, Timestamp.from(until));
    }

    // --- Aides -------------------------------------------------------------------

    private boolean flag(String suffix, boolean defaultValue) {
        return Boolean.parseBoolean(settingsService.getString(PREFIX + suffix, String.valueOf(defaultValue)));
    }

    private int number(String suffix, int defaultValue, int min, int max) {
        long value = settingsService.getLong(PREFIX + suffix, defaultValue);
        return value < min || value > max ? defaultValue : (int) value;
    }

    private String text(String suffix) {
        return settingsService.getString(PREFIX + suffix, "");
    }

    private void put(Long adminId, String suffix, String value) {
        if (!value.equals(settingsService.getString(PREFIX + suffix, null))) {
            settingsService.update(adminId, PREFIX + suffix, value);
        }
    }

    private static void range(String label, int value, int min, int max, String unit) {
        if (value < min || value > max) {
            throw invalid(label + " doit etre entre " + min + " et " + max + unit + ".");
        }
    }

    private static void checkText(String label, String value, int max) {
        if (value == null) {
            return;
        }
        if (value.trim().length() > max) {
            throw invalid(label + " depasse " + max + " caracteres.");
        }
        Matcher matcher = VARIABLE.matcher(value);
        while (matcher.find()) {
            if (!VARIABLES.contains(matcher.group(1).trim().toLowerCase())) {
                throw invalid(label + " : variable {" + matcher.group(1) + "} inconnue. Variable possible : {"
                        + String.join("}, {", VARIABLES) + "}.");
            }
        }
    }

    private static ApiException invalid(String message) {
        return new ApiException(ErrorCode.SETTING_INVALID, message);
    }

    private long count(String sql, Object... args) {
        Long value = jdbc.queryForObject(sql, Long.class, args);
        return value == null ? 0 : value;
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }

    private static String or(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    private static Instant latest(Instant a, Instant b) {
        if (a == null) {
            return b;
        }
        return b == null || a.isAfter(b) ? a : b;
    }
}
