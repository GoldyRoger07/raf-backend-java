package com.raikiservice.raf.invite.service;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.raikiservice.raf.auth.domain.User;
import com.raikiservice.raf.auth.domain.UserStatus;
import com.raikiservice.raf.auth.repository.UserRepository;
import com.raikiservice.raf.auth.service.DeviceLinkService;
import com.raikiservice.raf.common.error.ApiException;
import com.raikiservice.raf.common.error.ErrorCode;
import com.raikiservice.raf.common.settings.SettingKeys;
import com.raikiservice.raf.common.settings.SettingsService;
import com.raikiservice.raf.fraud.service.FraudProfileService;
import com.raikiservice.raf.game.service.FirstSoloOfferService;
import com.raikiservice.raf.notification.domain.NotificationChannel;
import com.raikiservice.raf.notification.domain.NotificationType;
import com.raikiservice.raf.notification.service.NotificationPreferenceService;
import com.raikiservice.raf.quiz.domain.Quiz;
import com.raikiservice.raf.quiz.domain.QuizStatus;
import com.raikiservice.raf.quiz.repository.QuizRepository;
import com.raikiservice.raf.quiz.service.QuizAccess;
import com.raikiservice.raf.subscription.service.SubscriptionService;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Invitation au premier quiz solo, reglable au back-office (ADMIN, SUPER_ADMIN).
 *
 * <p><strong>Qui est invite.</strong> Un joueur actif (hors equipe et comptes de test),
 * email verifie, qui n'a jamais lance de partie solo : l'entrainement et les parties de
 * groupe ne comptent pas. Sont ecartes les joueurs listes comme fraudeurs et ceux dont
 * un compte lie par appareil a deja joue en solo. Tout s'arrete a la premiere partie solo.
 *
 * <p><strong>Quiz propose.</strong> Un quiz choisi au back-office, ou un tirage au sort
 * parmi les quiz solo ouverts (en cours, hors test, ni masques par leur reglage ou le
 * disjoncteur, ni caches au joueur apres un sans-faute). Le tirage d'un joueur est garde
 * tant que le quiz reste jouable ; un quiz choisi qui ne l'est plus est remplace par un
 * tirage.
 *
 * <p><strong>Fenetre dans l'app.</strong> Affichee des que l'email est verifie, puis de
 * nouveau apres un delai compte depuis sa fermeture, jusqu'a un nombre maximum
 * d'affichages (0 = sans limite). L'app attend que les autres fenetres soient fermees.
 *
 * <p><strong>Email et push</strong> (interrupteurs separes, preferences du joueur
 * respectees) : premier envoi quelques heures apres la verification de l'email, puis
 * relances espacees jusqu'a un maximum ({@link FirstSoloInviteScheduler}), en respectant
 * l'ecart entre deux invitations ({@link InviteSettings}). Le lien mene a la fiche du quiz.
 *
 * <p>Interrupteur general coupe par defaut : rien n'est affiche ni envoye.
 */
@Service
@RequiredArgsConstructor
public class FirstSoloInviteService {

    // --- Bornes et valeurs par defaut ----------------------------------------------

    public static final int POPUP_DELAY_DEFAULT = 3_600;
    public static final int POPUP_DELAY_MIN = 5;
    /** 30 jours. */
    public static final int POPUP_DELAY_MAX = 2_592_000;
    public static final int POPUP_MAX_DEFAULT = 5;
    /** 0 = sans limite. */
    public static final int POPUP_MAX_MAX = 100;
    public static final int FIRST_SEND_HOURS_DEFAULT = 24;
    public static final int FIRST_SEND_HOURS_MAX = 720;
    public static final int RESEND_DAYS_DEFAULT = 3;
    public static final int RESEND_DAYS_MIN = 1;
    public static final int RESEND_DAYS_MAX = 60;
    public static final int MAX_SENDS_DEFAULT = 3;
    public static final int MAX_SENDS_MIN = 1;
    public static final int MAX_SENDS_MAX = 20;

    public static final int TITLE_MAX = 80;
    public static final int BODY_MAX = 300;
    public static final int BUTTON_MAX = 30;
    public static final int EMAIL_BODY_MAX = 1_000;

    /** Joueur ecarte (fraudeur, compte lie ayant joue) : reexamine le lendemain. */
    private static final Duration SKIP_INELIGIBLE = Duration.ofDays(1);
    /** Aucun quiz solo ouvert : reessaye une heure plus tard. */
    private static final Duration SKIP_NO_QUIZ = Duration.ofHours(1);

    // --- Textes --------------------------------------------------------------------

    public static final List<String> VARIABLES = List.of("titre", "prix", "prime", "prenom", "offert");

    public static final Texts DEFAULT_TEXTS = new Texts(
            "Ton premier quiz solo t'attend",
            "Lance ta première partie sur « {titre} » et teste tes connaissances. {offert}",
            "Jouer maintenant",
            "{prenom}, ton premier quiz solo t'attend",
            "« {titre} » est ouvert : lance ta première partie. {offert}",
            "Ton premier quiz solo t'attend",
            "Tu n'as pas encore joué ton premier quiz solo. « {titre} » t'attend : réponds aux questions "
                    + "et teste tes connaissances. {offert}");

    /** Valeur de {offert} quand la premiere partie solo est offerte au joueur. */
    public static final String FIRST_FREE_TEXT = "Ta première partie est offerte !";

    private static final Pattern VARIABLE = Pattern.compile("\\{([^{}]*)}");

    private static final String PREFIX = SettingKeys.APP_FIRST_SOLO_INVITE + ".";

    private final SettingsService settingsService;
    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;
    private final UserRepository userRepository;
    private final QuizRepository quizRepository;
    private final QuizAccess quizAccess;
    private final DeviceLinkService deviceLinkService;
    private final FraudProfileService fraudProfileService;
    private final FirstSoloOfferService firstSoloOfferService;
    private final SubscriptionService subscriptionService;
    private final NotificationPreferenceService preferenceService;
    private final InviteSettings inviteSettings;

    /** Quiz propose : un quiz choisi au back-office, ou un tirage parmi les quiz solo ouverts. */
    public enum QuizMode {
        RANDOM, SPECIFIC
    }

    /** Clic menant a la fiche du quiz. */
    public enum Channel {
        POPUP, EMAIL, PUSH
    }

    /** Titres et textes ; un champ vide reprend le texte par defaut. */
    public record Texts(String popupTitle, String popupBody, String popupButton, String pushTitle,
            String pushBody, String emailSubject, String emailBody) {
    }

    public record Config(boolean enabled, QuizMode quizMode, Long quizId, boolean popupEnabled,
            int popupDelaySeconds, int popupMax, boolean emailEnabled, boolean pushEnabled, int firstSendHours,
            int resendDays, int maxSends, Texts texts) {
    }

    /** Quiz solo qu'on peut choisir ; playable : propose aujourd'hui aux joueurs. */
    public record QuizChoice(Long id, String title, String status, boolean playable) {
    }

    /**
     * @param invited joueurs qui ont recu au moins une invitation (fenetre ou envoi)
     * @param playedAfter joueurs invites qui ont lance une partie solo apres leur invitation
     */
    public record Stats(long invited, long popupsShown, long emailsSent, long pushesSent, long popupClicks,
            long emailClicks, long pushClicks, long playedAfter, double conversionPercent) {
    }

    /** Valeurs min / max des reglages, pour le back-office. */
    public record Bounds(int popupDelayMin, int popupDelayMax, int popupMaxMax, int firstSendHoursMax,
            int resendDaysMin, int resendDaysMax, int maxSendsMin, int maxSendsMax, int titleMax, int bodyMax,
            int buttonMax, int emailBodyMax) {
    }

    /**
     * Ecran du back-office : reglages, textes par defaut, quiz possibles, nombre de quiz
     * ouverts pour le tirage, joueurs qui attendent leur premiere invitation, statistiques.
     *
     * @param subscriptionMode mode abonnement allume : ni prix ni prime, {prix} et {prime} restent vides
     */
    public record ConfigView(Config config, Texts defaults, List<String> variables, Bounds bounds,
            List<QuizChoice> quizzes, int openQuizzes, long waitingPlayers, Stats stats,
            boolean subscriptionMode) {
    }

    /**
     * Invitation du joueur pour l'app. Les titres et textes personnalises sont renvoyes
     * tels quels (null = texte par defaut) : l'app remplace les variables dans la langue
     * choisie par le joueur.
     *
     * @param waitSeconds 0 : a afficher maintenant ; sinon delai avant le prochain affichage
     * @param subscription mode abonnement : le solo n'a ni prix ni prime, l'app n'en parle pas
     * @param free quiz gratuit (hors mode abonnement)
     * @param prizeHtg prime d'un sans-faute, null s'il n'y en a pas
     * @param firstFree la premiere partie solo est offerte au joueur
     */
    public record PlayerInvite(long waitSeconds, Long quizId, String quizTitle, String bannerUrl,
            boolean subscription, int priceCredits, boolean free, Long prizeHtg, boolean firstFree,
            String firstName, String title, String body, String button) {
    }

    /** Envoi prepare par {@link #prepareSend}, remis par la tache planifiee. */
    public record Outgoing(Long userId, String email, String firstName, Long quizId, boolean sendEmail,
            boolean sendPush, String pushTitle, String pushBody, String emailSubject, String emailBody) {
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
        QuizMode mode = "SPECIFIC".equals(settingsService.getString(PREFIX + "quiz_mode", "RANDOM"))
                ? QuizMode.SPECIFIC : QuizMode.RANDOM;
        long quizId = settingsService.getLong(PREFIX + "quiz_id", 0);
        Texts texts = new Texts(text("popup.title"), text("popup.body"), text("popup.button"),
                text("push.title"), text("push.body"), text("email.subject"), text("email.body"));
        return new Config(flag("enabled", false), mode, quizId > 0 ? quizId : null, flag("popup.enabled", true),
                number("popup.delay_seconds", POPUP_DELAY_DEFAULT, POPUP_DELAY_MIN, POPUP_DELAY_MAX),
                number("popup.max", POPUP_MAX_DEFAULT, 0, POPUP_MAX_MAX), flag("email.enabled", true),
                flag("push.enabled", true),
                number("send.first_after_hours", FIRST_SEND_HOURS_DEFAULT, 0, FIRST_SEND_HOURS_MAX),
                number("send.every_days", RESEND_DAYS_DEFAULT, RESEND_DAYS_MIN, RESEND_DAYS_MAX),
                number("send.max", MAX_SENDS_DEFAULT, MAX_SENDS_MIN, MAX_SENDS_MAX), texts);
    }

    @Transactional(readOnly = true)
    public ConfigView view() {
        Config config = config();
        Instant now = Instant.now();
        long waiting = count("SELECT COUNT(*) FROM users u LEFT JOIN first_solo_invites i ON i.user_id = u.id "
                + "WHERE i.first_invited_at IS NULL AND " + CANDIDATE, now);
        return new ConfigView(config, DEFAULT_TEXTS, VARIABLES,
                new Bounds(POPUP_DELAY_MIN, POPUP_DELAY_MAX, POPUP_MAX_MAX, FIRST_SEND_HOURS_MAX, RESEND_DAYS_MIN,
                        RESEND_DAYS_MAX, MAX_SENDS_MIN, MAX_SENDS_MAX, TITLE_MAX, BODY_MAX, BUTTON_MAX,
                        EMAIL_BODY_MAX),
                quizChoices(), openQuizIds().size(), waiting, stats(), subscriptionService.enabled());
    }

    /** Chaque valeur changee est enregistree et tracee au journal d'audit (SettingsService). */
    @Transactional
    public ConfigView update(Long adminId, Config config) {
        if (config == null || config.quizMode() == null || config.texts() == null) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Reglages incomplets.");
        }
        if (config.quizMode() == QuizMode.SPECIFIC) {
            if (config.quizId() == null) {
                throw invalid("Choisissez le quiz a proposer, ou passez en tirage au sort.");
            }
            Quiz quiz = quizRepository.findById(config.quizId()).orElseThrow(() -> ApiException.notFound("Quiz"));
            if (!quiz.isSolo() || quiz.isTest() || quiz.getStatus() == QuizStatus.FINISHED
                    || quiz.getStatus() == QuizStatus.CANCELLED) {
                throw invalid("Seul un quiz solo en cours ou en preparation (hors test) peut etre propose.");
            }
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
        put(adminId, "quiz_mode", config.quizMode().name());
        put(adminId, "quiz_id", config.quizMode() == QuizMode.SPECIFIC ? String.valueOf(config.quizId()) : "0");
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
        Quiz quiz = quizFor(userId, config, row == null ? null : row.quizId()).orElse(null);
        if (quiz == null) {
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
        Values values = values(user, quiz);
        Texts texts = config.texts();
        return Optional.of(new PlayerInvite(wait, quiz.getId(), quiz.getTitle(), values.bannerUrl(),
                values.subscription(), values.priceCredits(), values.free(), values.prizeHtg(), values.firstFree(),
                user.getFirstName(),
                blankToNull(texts.popupTitle()), blankToNull(texts.popupBody()), blankToNull(texts.popupButton())));
    }

    /** La fenetre vient de s'afficher pour ce quiz. */
    @Transactional
    public void popupShown(Long userId, Long quizId) {
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.update("INSERT INTO first_solo_invites (user_id, quiz_id, first_invited_at, popups_shown, last_popup_at) "
                + "VALUES (?, ?, ?, 1, ?) ON DUPLICATE KEY UPDATE popups_shown = popups_shown + 1, "
                + "last_popup_at = VALUES(last_popup_at), quiz_id = COALESCE(VALUES(quiz_id), quiz_id), "
                + "first_invited_at = COALESCE(first_invited_at, VALUES(first_invited_at))",
                userId, existingQuiz(quizId), now, now);
    }

    /** La fenetre vient d'etre fermee sans jouer : le delai de reapparition part de maintenant. */
    @Transactional
    public void popupDismissed(Long userId) {
        jdbc.update("UPDATE first_solo_invites SET last_dismissed_at = ? WHERE user_id = ?",
                Timestamp.from(Instant.now()), userId);
    }

    /** Le joueur a ouvert la fiche du quiz depuis la fenetre, l'email ou le push. */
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
        jdbc.update("UPDATE first_solo_invites SET " + column + " = " + column + " + 1 WHERE user_id = ?", userId);
    }

    // =================================================================================
    // Email et push (FirstSoloInviteScheduler)
    // =================================================================================

    /**
     * Joueurs dont le prochain envoi est du : email verifie depuis assez longtemps, jamais
     * joue en solo, sous le nombre d'envois, derniere relance assez ancienne. Les comptes
     * lies et les fraudeurs sont ecartes ensuite par {@link #prepareSend}.
     */
    @Transactional(readOnly = true)
    public List<Long> dueUserIds(int limit) {
        Config config = config();
        if (!config.enabled() || (!config.emailEnabled() && !config.pushEnabled())) {
            return List.of();
        }
        Instant now = Instant.now();
        return jdbc.queryForList("SELECT u.id FROM users u LEFT JOIN first_solo_invites i ON i.user_id = u.id "
                + "WHERE " + CANDIDATE + " AND u.email_verified_at <= ? "
                + "AND (i.user_id IS NULL OR ((i.skipped_until IS NULL OR i.skipped_until <= ?) "
                + "  AND i.sends < ? AND (i.sends = 0 OR i.last_sent_at <= ?))) "
                + "ORDER BY u.id LIMIT ?", Long.class,
                Timestamp.from(now), Timestamp.from(now.minus(Duration.ofHours(config.firstSendHours()))),
                Timestamp.from(now), config.maxSends(),
                Timestamp.from(now.minus(Duration.ofDays(config.resendDays()))), limit);
    }

    /**
     * Verifie le joueur, choisit le quiz et compte l'envoi ; vide si rien ne doit partir
     * (joueur ecarte pour un temps, aucun quiz ouvert, canaux coupes par le joueur).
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
        Row row = row(userId);
        Quiz quiz = quizFor(userId, config, row == null ? null : row.quizId()).orElse(null);
        if (quiz == null) {
            skip(userId, now.plus(SKIP_NO_QUIZ));
            return Optional.empty();
        }
        // Une autre invitation (installer l'app...) vient de partir : on attend l'ecart minimum.
        Optional<Instant> spaced = inviteSettings.spacedUntil(userId, InviteKind.FIRST_SOLO);
        if (spaced.isPresent()) {
            skip(userId, spaced.get());
            return Optional.empty();
        }
        Timestamp at = Timestamp.from(now);
        jdbc.update("INSERT INTO first_solo_invites (user_id, quiz_id, first_invited_at, sends, last_sent_at) "
                + "VALUES (?, ?, ?, 1, ?) ON DUPLICATE KEY UPDATE sends = sends + 1, "
                + "last_sent_at = VALUES(last_sent_at), quiz_id = VALUES(quiz_id), skipped_until = NULL, "
                + "first_invited_at = COALESCE(first_invited_at, VALUES(first_invited_at))",
                userId, quiz.getId(), at, at);

        Set<NotificationChannel> allowed = preferenceService.enabledChannels(userId, NotificationType.FIRST_SOLO_INVITE);
        boolean email = config.emailEnabled() && allowed.contains(NotificationChannel.EMAIL);
        boolean push = config.pushEnabled() && allowed.contains(NotificationChannel.PUSH);
        if (!email && !push) {
            return Optional.empty();
        }
        Map<String, String> values = values(user, quiz).asMap(user.getFirstName());
        Texts t = config.texts();
        return Optional.of(new Outgoing(userId, user.getEmail(), user.getFirstName(), quiz.getId(), email, push,
                render(or(t.pushTitle(), DEFAULT_TEXTS.pushTitle()), values),
                render(or(t.pushBody(), DEFAULT_TEXTS.pushBody()), values),
                render(or(t.emailSubject(), DEFAULT_TEXTS.emailSubject()), values),
                render(or(t.emailBody(), DEFAULT_TEXTS.emailBody()), values)));
    }

    /** Ce qui est vraiment parti (le push n'arrive qu'aux joueurs qui l'ont accepte). */
    @Transactional
    public void recordDelivered(Long userId, boolean emailSent, boolean pushSent) {
        jdbc.update("UPDATE first_solo_invites SET emails_sent = emails_sent + ?, pushes_sent = pushes_sent + ? "
                + "WHERE user_id = ?", emailSent ? 1 : 0, pushSent ? 1 : 0, userId);
    }

    // =================================================================================
    // Statistiques
    // =================================================================================

    @Transactional(readOnly = true)
    public Stats stats() {
        return jdbc.queryForObject("SELECT COUNT(*), COALESCE(SUM(i.popups_shown), 0), "
                + "COALESCE(SUM(i.emails_sent), 0), COALESCE(SUM(i.pushes_sent), 0), "
                + "COALESCE(SUM(i.popup_clicks), 0), COALESCE(SUM(i.email_clicks), 0), "
                + "COALESCE(SUM(i.push_clicks), 0), "
                + "COALESCE(SUM(CASE WHEN EXISTS (SELECT 1 FROM game_sessions gs WHERE gs.user_id = i.user_id "
                + "  AND gs.game_mode = 'SOLO' AND gs.started_at >= i.first_invited_at) THEN 1 ELSE 0 END), 0) "
                + "FROM first_solo_invites i JOIN users u ON u.id = i.user_id AND u.is_test = FALSE "
                + "WHERE i.first_invited_at IS NOT NULL",
                (rs, n) -> {
                    long invited = rs.getLong(1);
                    long played = rs.getLong(8);
                    return new Stats(invited, rs.getLong(2), rs.getLong(3), rs.getLong(4), rs.getLong(5),
                            rs.getLong(6), rs.getLong(7), played,
                            invited == 0 ? 0 : Math.round(played * 1000.0 / invited) / 10.0);
                });
    }

    // =================================================================================
    // Regles
    // =================================================================================

    /**
     * Joueur actif hors equipe et comptes de test, email verifie, jamais joue en solo (ni
     * aucun compte lie par appareil), pas liste comme fraudeur.
     */
    private boolean eligible(User user) {
        if (user == null || user.getStatus() != UserStatus.ACTIVE || user.isTest() || !user.isEmailVerified()
                || quizAccess.isStaff(user.getId())) {
            return false;
        }
        List<Long> group = deviceLinkService.linkedGroup(user.getId());
        Boolean played = named.queryForObject("SELECT EXISTS (SELECT 1 FROM game_sessions "
                + "WHERE user_id IN (:group) AND game_mode = 'SOLO')",
                new MapSqlParameterSource("group", group), Boolean.class);
        if (Boolean.TRUE.equals(played)) {
            return false;
        }
        return fraudProfileService.adjustmentFor(user.getId()).isEmpty();
    }

    /** Quiz choisi s'il est jouable, sinon le tirage deja fait, sinon un nouveau tirage. */
    private Optional<Quiz> quizFor(Long userId, Config config, Long previous) {
        if (config.quizMode() == QuizMode.SPECIFIC && config.quizId() != null) {
            Optional<Quiz> chosen = quizRepository.findById(config.quizId()).filter(q -> playableFor(q, userId));
            if (chosen.isPresent()) {
                return chosen;
            }
        }
        if (previous != null && (config.quizMode() == QuizMode.RANDOM || !previous.equals(config.quizId()))) {
            Optional<Quiz> kept = quizRepository.findById(previous).filter(q -> playableFor(q, userId));
            if (kept.isPresent()) {
                return kept;
            }
        }
        Set<Long> hidden = quizAccess.cooldownHiddenQuizIds(userId, null);
        List<Long> pool = new ArrayList<>(openQuizIds());
        pool.removeIf(hidden::contains);
        if (pool.isEmpty()) {
            return Optional.empty();
        }
        return quizRepository.findById(pool.get(ThreadLocalRandom.current().nextInt(pool.size())));
    }

    private boolean playableFor(Quiz quiz, Long userId) {
        return playable(quiz) && quizAccess.cooldownHiddenQuizIds(userId, quiz.getId()).isEmpty();
    }

    /** Ouvert aux joueurs : solo, en cours, hors test, ni masque ni interrupteur solo coupe. */
    private boolean playable(Quiz quiz) {
        return quiz != null && quiz.isSolo() && !quiz.isTest() && quiz.getStatus() == QuizStatus.RUNNING
                && !quizAccess.hiddenFromPlayers(quiz);
    }

    /** Quiz solo ouverts, pool du tirage au sort. */
    private List<Long> openQuizIds() {
        return quizRepository.findAllById(jdbc.queryForList("SELECT id FROM quizzes WHERE game_mode = 'SOLO' "
                + "AND is_test = FALSE AND status = 'RUNNING' AND hidden = FALSE", Long.class)).stream()
                .filter(this::playable).map(Quiz::getId).sorted().toList();
    }

    private List<QuizChoice> quizChoices() {
        List<QuizChoice> choices = new ArrayList<>();
        for (Quiz quiz : quizRepository.findAllById(jdbc.queryForList("SELECT id FROM quizzes "
                + "WHERE game_mode = 'SOLO' AND is_test = FALSE AND status NOT IN ('FINISHED', 'CANCELLED')",
                Long.class))) {
            choices.add(new QuizChoice(quiz.getId(), quiz.getTitle(), quiz.getStatus().name(), playable(quiz)));
        }
        choices.sort((a, b) -> a.title().compareToIgnoreCase(b.title()));
        return choices;
    }

    /** Prix, prime et premiere partie offerte, tels que le joueur les verra sur la fiche du quiz. */
    private Values values(User user, Quiz quiz) {
        boolean subscription = subscriptionService.enabled();
        int price = subscription ? 0 : quiz.getTicketPriceCredits();
        boolean free = price == 0;
        Long prize = subscription || quiz.getSoloPrizeHtg() == null || quiz.getSoloPrizeHtg() <= 0 ? null
                : quiz.getSoloPrizeHtg();
        boolean firstFree = !free && firstSoloOfferService.eligible(user);
        String banner = quiz.getBanner() == null ? null : quiz.getBanner().getUrl();
        return new Values(quiz.getTitle(), banner, subscription, price, free, prize, firstFree);
    }

    /** En mode abonnement, {prix} et {prime} sont vides : ces notions n'existent plus en solo. */
    private record Values(String title, String bannerUrl, boolean subscription, int priceCredits, boolean free,
            Long prizeHtg, boolean firstFree) {

        Map<String, String> asMap(String firstName) {
            return Map.of("titre", title, "prenom", firstName == null ? "" : firstName,
                    "prix", subscription ? "" : free ? "gratuit"
                            : priceCredits + (priceCredits > 1 ? " crédits" : " crédit"),
                    "prime", prizeHtg == null ? "" : prizeHtg + " HTG",
                    "offert", firstFree ? FIRST_FREE_TEXT : "");
        }
    }

    /** Remplace les variables ; une variable vide ne laisse pas d'espace double. */
    static String render(String template, Map<String, String> values) {
        Matcher matcher = VARIABLE.matcher(template);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String value = values.getOrDefault(matcher.group(1).trim().toLowerCase(), matcher.group());
            matcher.appendReplacement(out, Matcher.quoteReplacement(value));
        }
        matcher.appendTail(out);
        return out.toString().replaceAll("[ \\t]{2,}", " ").trim();
    }

    // --- Lignes ------------------------------------------------------------------

    private record Row(Long quizId, int popupsShown, Instant lastPopupAt, Instant lastDismissedAt) {
    }

    private Row row(Long userId) {
        return jdbc.query("SELECT quiz_id, popups_shown, last_popup_at, last_dismissed_at FROM first_solo_invites "
                + "WHERE user_id = ?", (rs, n) -> new Row(rs.getObject(1, Long.class), rs.getInt(2),
                        instant(rs.getTimestamp(3)), instant(rs.getTimestamp(4))), userId)
                .stream().findFirst().orElse(null);
    }

    private void skip(Long userId, Instant until) {
        jdbc.update("INSERT INTO first_solo_invites (user_id, skipped_until) VALUES (?, ?) "
                + "ON DUPLICATE KEY UPDATE skipped_until = VALUES(skipped_until)", userId, Timestamp.from(until));
    }

    private Long existingQuiz(Long quizId) {
        return quizId != null && quizRepository.existsById(quizId) ? quizId : null;
    }

    /**
     * Joueur concerne par la tache des envois (alias u : users, i : first_solo_invites) :
     * actif, hors test et equipe, email verifie, jamais joue en solo. Parametre : maintenant.
     */
    private static final String CANDIDATE = "u.status = 'ACTIVE' AND u.is_test = FALSE "
            + "AND u.email_verified_at IS NOT NULL AND u.email_verified_at <= ? "
            + "AND NOT EXISTS (SELECT 1 FROM user_roles ur JOIN roles r ON r.id = ur.role_id "
            + "  WHERE ur.user_id = u.id AND r.name IN ('MODERATOR', 'ADMIN', 'SUPER_ADMIN')) "
            + "AND NOT EXISTS (SELECT 1 FROM game_sessions gs WHERE gs.user_id = u.id AND gs.game_mode = 'SOLO')";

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

    /** N'ecrit (et ne trace) que ce qui change. */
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
                throw invalid(label + " : variable {" + matcher.group(1) + "} inconnue. Variables possibles : {"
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
