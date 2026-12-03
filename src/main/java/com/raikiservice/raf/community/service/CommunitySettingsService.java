package com.raikiservice.raf.community.service;

import java.util.LinkedHashMap;
import java.util.Map;

import com.raikiservice.raf.common.error.ApiException;
import com.raikiservice.raf.common.error.ErrorCode;
import com.raikiservice.raf.common.settings.SettingsService;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reglages globaux des likes et commentaires (ecran Communaute du back-office).
 *
 * <ul>
 *   <li>Interrupteur general : coupe par defaut. Coupe, ni like ni commentaire, nulle part.</li>
 *   <li>Par type (actualites, quiz) : commentaires et likes, ouverts par defaut.</li>
 *   <li>Signalements : nombre qui masque un commentaire automatiquement (0 : jamais).</li>
 *   <li>Limites : longueur d'un commentaire, delai entre deux commentaires, plafond par jour.</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class CommunitySettingsService {

    static final String ENABLED = "app.community.enabled";
    static final String MAX_LENGTH = "app.community.max_length";
    static final String MIN_INTERVAL = "app.community.min_interval_seconds";
    static final String DAILY_LIMIT = "app.community.daily_limit";

    static final String REPORT_THRESHOLD = "app.community.report_threshold";

    public static final int MAX_LENGTH_DEFAULT = 500;
    public static final int MAX_LENGTH_MIN = 20;
    /** Taille de la colonne body. */
    public static final int MAX_LENGTH_MAX = 2000;
    public static final int MIN_INTERVAL_DEFAULT = 15;
    public static final int MIN_INTERVAL_MAX = 3600;
    public static final int DAILY_LIMIT_DEFAULT = 30;
    public static final int DAILY_LIMIT_MAX = 1000;
    public static final int REPORT_THRESHOLD_DEFAULT = 5;
    public static final int REPORT_THRESHOLD_MAX = 100;

    private final SettingsService settingsService;

    /** Reglages d'un type. En modification, un champ absent garde sa valeur. */
    public record TypeSettings(Boolean comments, Boolean likes) {
    }

    /**
     * @param types par type ouvert aux joueurs (NEWS, QUIZ)
     */
    public record Settings(Boolean enabled, Map<TargetType, TypeSettings> types, Integer maxLength,
            Integer minIntervalSeconds, Integer dailyLimit, Integer reportThreshold) {
    }

    @Transactional(readOnly = true)
    public Settings get() {
        Map<TargetType, TypeSettings> types = new LinkedHashMap<>();
        for (TargetType type : playerTypes()) {
            types.put(type, new TypeSettings(commentsEnabled(type), likesEnabled(type)));
        }
        return new Settings(enabled(), types, maxLength(), minIntervalSeconds(), dailyLimit(),
                reportThreshold());
    }

    @Transactional
    public Settings update(Long actorId, Settings request) {
        check(request.maxLength(), MAX_LENGTH_MIN, MAX_LENGTH_MAX, "La longueur maximale");
        check(request.minIntervalSeconds(), 0, MIN_INTERVAL_MAX, "Le delai entre deux commentaires");
        check(request.dailyLimit(), 1, DAILY_LIMIT_MAX, "Le plafond par jour");
        check(request.reportThreshold(), 0, REPORT_THRESHOLD_MAX, "Le nombre de signalements");

        Settings current = get();
        change(actorId, ENABLED, current.enabled(), request.enabled());
        if (request.types() != null) {
            request.types().forEach((type, wanted) -> {
                if (type == TargetType.COMMENT || wanted == null) {
                    return;
                }
                TypeSettings now = current.types().get(type);
                change(actorId, commentsKey(type), now.comments(), wanted.comments());
                change(actorId, likesKey(type), now.likes(), wanted.likes());
            });
        }
        number(actorId, MAX_LENGTH, current.maxLength(), request.maxLength());
        number(actorId, MIN_INTERVAL, current.minIntervalSeconds(), request.minIntervalSeconds());
        number(actorId, DAILY_LIMIT, current.dailyLimit(), request.dailyLimit());
        number(actorId, REPORT_THRESHOLD, current.reportThreshold(), request.reportThreshold());
        return get();
    }

    // --- Lecture ----------------------------------------------------------------

    @Transactional(readOnly = true)
    public boolean enabled() {
        return flag(ENABLED, false);
    }

    /** Commentaires ouverts sur ce type (interrupteur general compris). */
    @Transactional(readOnly = true)
    public boolean commentsOpen(TargetType type) {
        return enabled() && commentsEnabled(type);
    }

    /** Likes ouverts sur ce type (interrupteur general compris). */
    @Transactional(readOnly = true)
    public boolean likesOpen(TargetType type) {
        return enabled() && likesEnabled(type);
    }

    @Transactional(readOnly = true)
    public int maxLength() {
        return bounded(MAX_LENGTH, MAX_LENGTH_DEFAULT, MAX_LENGTH_MIN, MAX_LENGTH_MAX);
    }

    @Transactional(readOnly = true)
    public int minIntervalSeconds() {
        return bounded(MIN_INTERVAL, MIN_INTERVAL_DEFAULT, 0, MIN_INTERVAL_MAX);
    }

    @Transactional(readOnly = true)
    public int dailyLimit() {
        return bounded(DAILY_LIMIT, DAILY_LIMIT_DEFAULT, 1, DAILY_LIMIT_MAX);
    }

    /** Signalements ouverts qui masquent un commentaire ; 0 : jamais. */
    @Transactional(readOnly = true)
    public int reportThreshold() {
        return bounded(REPORT_THRESHOLD, REPORT_THRESHOLD_DEFAULT, 0, REPORT_THRESHOLD_MAX);
    }

    static TargetType[] playerTypes() {
        return new TargetType[] {TargetType.NEWS, TargetType.QUIZ};
    }

    // --- Outils -----------------------------------------------------------------

    private boolean commentsEnabled(TargetType type) {
        return flag(commentsKey(type), true);
    }

    private boolean likesEnabled(TargetType type) {
        return flag(likesKey(type), true);
    }

    private static String commentsKey(TargetType type) {
        return "app.community." + type.settingName() + ".comments";
    }

    private static String likesKey(TargetType type) {
        return "app.community." + type.settingName() + ".likes";
    }

    private boolean flag(String key, boolean byDefault) {
        return Boolean.parseBoolean(settingsService.getString(key, String.valueOf(byDefault)));
    }

    /** Valeur hors bornes en base (modifiee a la main) : ramenee dans les bornes. */
    private int bounded(String key, int byDefault, int min, int max) {
        long value = settingsService.getLong(key, byDefault);
        return (int) Math.max(min, Math.min(max, value));
    }

    private void change(Long actorId, String key, boolean current, Boolean requested) {
        if (requested != null && requested != current) {
            settingsService.update(actorId, key, String.valueOf(requested));
        }
    }

    private void number(Long actorId, String key, int current, Integer requested) {
        if (requested != null && requested != current) {
            settingsService.update(actorId, key, String.valueOf(requested));
        }
    }

    private static void check(Integer value, int min, int max, String label) {
        if (value != null && (value < min || value > max)) {
            throw new ApiException(ErrorCode.SETTING_INVALID,
                    label + " doit etre entre " + min + " et " + max + ".");
        }
    }
}
