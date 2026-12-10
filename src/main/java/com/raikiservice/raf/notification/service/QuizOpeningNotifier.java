package com.raikiservice.raf.notification.service;

import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.raikiservice.raf.common.error.ApiException;
import com.raikiservice.raf.common.error.ErrorCode;
import com.raikiservice.raf.common.settings.SettingKeys;
import com.raikiservice.raf.common.settings.SettingsService;
import com.raikiservice.raf.notification.domain.NotificationType;
import com.raikiservice.raf.quiz.domain.Quiz;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Annonce d'un nouveau quiz a tous les joueurs, reglable depuis le back-office
 * (ADMIN, SUPER_ADMIN), separement pour les quiz solo et de groupe :
 *
 * <ul>
 *   <li>envoi automatique : valeur par defaut de la case « Prevenir les joueurs » au
 *       moment de publier ; la case cochee ou decochee a la publication l'emporte ;</li>
 *   <li>canaux : push (le joueur peut toujours le couper dans ses preferences) et
 *       notification dans l'app ; jamais d'email ;</li>
 *   <li>titre et texte personnalises, avec des variables ; vides, le texte par defaut
 *       ({@link NotificationMessages}) s'applique.</li>
 * </ul>
 *
 * <p>Sans reglage enregistre, tout reste comme avant : envoi, push et notification dans
 * l'app actives, textes par defaut.
 */
@Service
@RequiredArgsConstructor
public class QuizOpeningNotifier {

    public static final int TITLE_MAX = 80;
    public static final int BODY_MAX = 300;

    private static final Pattern VARIABLE = Pattern.compile("\\{([^{}]*)}");

    /** Variables utilisables dans le titre et le texte. */
    public static final List<String> SOLO_VARIABLES = List.of("titre", "prix");
    public static final List<String> GROUP_VARIABLES = List.of("titre", "ticket");

    public static final String SOLO_DEFAULT_TITLE = "Nouveau quiz solo";
    public static final String SOLO_DEFAULT_BODY =
            "« {titre} » est ouvert : faites un sans-faute et remportez {prix} HTG.";
    public static final String GROUP_DEFAULT_TITLE = "Nouveau quiz de groupe";
    public static final String GROUP_DEFAULT_BODY = "« {titre} » est ouvert : {ticket}. Prenez le votre !";

    private final SettingsService settingsService;
    private final NotificationService notificationService;

    /**
     * @param title titre personnalise, vide pour le titre par defaut
     * @param body texte personnalise, vide pour le texte par defaut
     */
    public record Kind(boolean enabled, boolean push, boolean inbox, String title, String body) {
    }

    public record Config(Kind solo, Kind group) {
    }

    /** Reglages et aide a la saisie (textes par defaut, variables) pour le back-office. */
    public record KindView(boolean enabled, boolean push, boolean inbox, String title, String body,
            String defaultTitle, String defaultBody, List<String> variables) {
    }

    public record ConfigView(KindView solo, KindView group, int titleMax, int bodyMax) {
    }

    @Transactional(readOnly = true)
    public ConfigView view() {
        Kind solo = kind(SettingKeys.APP_QUIZ_NOTIFY_SOLO);
        Kind group = kind(SettingKeys.APP_QUIZ_NOTIFY_GROUP);
        return new ConfigView(
                new KindView(solo.enabled(), solo.push(), solo.inbox(), solo.title(), solo.body(),
                        SOLO_DEFAULT_TITLE, SOLO_DEFAULT_BODY, SOLO_VARIABLES),
                new KindView(group.enabled(), group.push(), group.inbox(), group.title(), group.body(),
                        GROUP_DEFAULT_TITLE, GROUP_DEFAULT_BODY, GROUP_VARIABLES),
                TITLE_MAX, BODY_MAX);
    }

    /** Envoi automatique, valeur par defaut de la case « Prevenir les joueurs » a la publication. */
    @Transactional(readOnly = true)
    public boolean enabledFor(boolean solo) {
        return kind(solo ? SettingKeys.APP_QUIZ_NOTIFY_SOLO : SettingKeys.APP_QUIZ_NOTIFY_GROUP).enabled();
    }

    /** Modification tracee au journal d'audit (un enregistrement par reglage change). */
    @Transactional
    public ConfigView update(Long actorId, Config config) {
        if (config == null || config.solo() == null || config.group() == null) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Reglages incomplets.");
        }
        validate("quiz solo", config.solo(), SOLO_VARIABLES);
        validate("quiz de groupe", config.group(), GROUP_VARIABLES);
        save(actorId, SettingKeys.APP_QUIZ_NOTIFY_SOLO, config.solo());
        save(actorId, SettingKeys.APP_QUIZ_NOTIFY_GROUP, config.group());
        return view();
    }

    /**
     * Annonce l'ouverture du quiz, apres le commit seulement.
     *
     * @param testOnly quiz de test ou masque : seuls les comptes de test sont prevenus
     * @param requested case « Prevenir les joueurs » de la publication, null pour suivre
     *                  le reglage d'envoi automatique
     * @return true si l'annonce est partie
     */
    public boolean notifyOpened(Quiz quiz, boolean testOnly, Boolean requested) {
        Kind kind = kind(quiz.isSolo() ? SettingKeys.APP_QUIZ_NOTIFY_SOLO : SettingKeys.APP_QUIZ_NOTIFY_GROUP);
        boolean send = requested != null ? requested : kind.enabled();
        if (!send || (!kind.push() && !kind.inbox())) {
            return false;
        }
        notificationService.notifyAllPlayers(testOnly, message(quiz, kind), kind.push(), kind.inbox());
        return true;
    }

    /** Message envoye pour ce quiz avec ces reglages (texte par defaut si rien n'est saisi). */
    static NotificationMessage message(Quiz quiz, Kind kind) {
        NotificationMessage byDefault = quiz.isSolo()
                ? NotificationMessages.soloQuizOpened(quiz)
                : NotificationMessages.groupQuizOpened(quiz);
        if (blank(kind.title()) && blank(kind.body())) {
            return byDefault;
        }
        Map<String, String> values = quiz.isSolo()
                ? Map.of("titre", quiz.getTitle(), "prix", String.valueOf(
                        quiz.getSoloPrizeHtg() == null ? 0 : quiz.getSoloPrizeHtg()))
                : Map.of("titre", quiz.getTitle(), "ticket", quiz.isFree() ? "le ticket est gratuit"
                        : "le ticket coute " + quiz.getTicketPriceCredits() + " credit(s)");
        String title = blank(kind.title()) ? byDefault.title() : render(kind.title(), values);
        String body = blank(kind.body()) ? byDefault.body() : render(kind.body(), values);
        NotificationType type = quiz.isSolo() ? NotificationType.SOLO_QUIZ_OPENED
                : NotificationType.GROUP_QUIZ_OPENED;
        return new NotificationMessage(type, title, body, byDefault.data(), byDefault.path());
    }

    private static String render(String template, Map<String, String> values) {
        Matcher matcher = VARIABLE.matcher(template);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String value = values.getOrDefault(matcher.group(1).trim().toLowerCase(), matcher.group());
            matcher.appendReplacement(out, Matcher.quoteReplacement(value));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    private static void validate(String label, Kind kind, List<String> variables) {
        if (!kind.push() && !kind.inbox()) {
            throw new ApiException(ErrorCode.SETTING_INVALID, "Annonce des " + label
                    + " : gardez au moins un canal (push ou notification dans l'app), ou coupez l'envoi.");
        }
        check(label, "titre", kind.title(), TITLE_MAX, variables);
        check(label, "texte", kind.body(), BODY_MAX, variables);
    }

    private static void check(String label, String field, String value, int max, List<String> variables) {
        if (value == null) {
            return;
        }
        if (value.trim().length() > max) {
            throw new ApiException(ErrorCode.SETTING_INVALID, "Annonce des " + label + " : le " + field
                    + " depasse " + max + " caracteres.");
        }
        Matcher matcher = VARIABLE.matcher(value);
        while (matcher.find()) {
            String name = matcher.group(1).trim().toLowerCase();
            if (!variables.contains(name)) {
                throw new ApiException(ErrorCode.SETTING_INVALID, "Annonce des " + label + " : variable {"
                        + matcher.group(1) + "} inconnue dans le " + field + ". Variables possibles : {"
                        + String.join("}, {", variables) + "}.");
            }
        }
    }

    private Kind kind(String prefix) {
        return new Kind(flag(prefix + ".enabled"), flag(prefix + ".push"), flag(prefix + ".inbox"),
                settingsService.getString(prefix + ".title", ""), settingsService.getString(prefix + ".body", ""));
    }

    private void save(Long actorId, String prefix, Kind kind) {
        put(actorId, prefix + ".enabled", String.valueOf(kind.enabled()));
        put(actorId, prefix + ".push", String.valueOf(kind.push()));
        put(actorId, prefix + ".inbox", String.valueOf(kind.inbox()));
        put(actorId, prefix + ".title", kind.title() == null ? "" : kind.title().trim());
        put(actorId, prefix + ".body", kind.body() == null ? "" : kind.body().trim());
    }

    /** N'ecrit (et ne trace) que ce qui change. */
    private void put(Long actorId, String key, String value) {
        if (!value.equals(settingsService.getString(key, null))) {
            settingsService.update(actorId, key, value);
        }
    }

    private boolean flag(String key) {
        return Boolean.parseBoolean(settingsService.getString(key, "true"));
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
