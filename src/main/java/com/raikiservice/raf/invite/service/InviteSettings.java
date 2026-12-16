package com.raikiservice.raf.invite.service;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import com.raikiservice.raf.common.error.ApiException;
import com.raikiservice.raf.common.error.ErrorCode;
import com.raikiservice.raf.common.settings.SettingKeys;
import com.raikiservice.raf.common.settings.SettingsService;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reglages communs aux invitations : ordre de priorite (la premiere invitation due passe
 * avant les suivantes, dans l'app comme pour les envois) et ecart minimum entre deux
 * emails ou push d'invitations differentes, pour ne pas inonder un joueur.
 */
@Service
@RequiredArgsConstructor
public class InviteSettings {

    public static final int GAP_HOURS_DEFAULT = 24;
    /** 7 jours. */
    public static final int GAP_HOURS_MAX = 168;

    private static final String ORDER = SettingKeys.APP_INVITES + ".order";
    private static final String GAP = SettingKeys.APP_INVITES + ".gap_hours";

    private final SettingsService settingsService;
    private final JdbcTemplate jdbc;

    /** Ordre enregistre ; une invitation absente (ajoutee depuis) se place a la fin. */
    @Transactional(readOnly = true)
    public List<InviteKind> order() {
        Set<InviteKind> order = new LinkedHashSet<>();
        for (String name : settingsService.getString(ORDER, "").split(",")) {
            Arrays.stream(InviteKind.values()).filter(k -> k.name().equals(name.trim())).findFirst()
                    .ifPresent(order::add);
        }
        order.addAll(List.of(InviteKind.values()));
        return new ArrayList<>(order);
    }

    @Transactional(readOnly = true)
    public int gapHours() {
        long value = settingsService.getLong(GAP, GAP_HOURS_DEFAULT);
        return value < 0 || value > GAP_HOURS_MAX ? GAP_HOURS_DEFAULT : (int) value;
    }

    /** Chaque invitation une seule fois ; trace au journal d'audit (SettingsService). */
    @Transactional
    public void update(Long adminId, List<InviteKind> order, int gapHours) {
        if (order == null || order.stream().anyMatch(Objects::isNull) || Set.copyOf(order).size() != order.size()
                || order.size() != InviteKind.values().length) {
            throw new ApiException(ErrorCode.SETTING_INVALID, "L'ordre doit citer chaque invitation une fois.");
        }
        if (gapHours < 0 || gapHours > GAP_HOURS_MAX) {
            throw new ApiException(ErrorCode.SETTING_INVALID,
                    "L'ecart entre deux invitations doit etre entre 0 et " + GAP_HOURS_MAX + " heures.");
        }
        String value = String.join(",", order.stream().map(Enum::name).toList());
        if (!value.equals(settingsService.getString(ORDER, null))) {
            settingsService.update(adminId, ORDER, value);
        }
        if (!String.valueOf(gapHours).equals(settingsService.getString(GAP, null))) {
            settingsService.update(adminId, GAP, String.valueOf(gapHours));
        }
    }

    /**
     * Fin de l'ecart si une autre invitation a ete envoyee (email ou push) au joueur il y a
     * moins de {@link #gapHours()} ; vide si l'envoi peut partir maintenant.
     */
    @Transactional(readOnly = true)
    public Optional<Instant> spacedUntil(Long userId, InviteKind kind) {
        int gap = gapHours();
        if (gap == 0) {
            return Optional.empty();
        }
        Instant last = null;
        if (kind != InviteKind.FIRST_SOLO) {
            last = latest(last, jdbc.queryForObject(
                    "SELECT MAX(last_sent_at) FROM first_solo_invites WHERE user_id = ?", Timestamp.class, userId));
        }
        last = latest(last, jdbc.queryForObject("SELECT MAX(last_sent_at) FROM player_invites "
                + "WHERE user_id = ? AND kind <> ?", Timestamp.class, userId, kind.name()));
        if (last == null) {
            return Optional.empty();
        }
        Instant until = last.plus(Duration.ofHours(gap));
        return until.isAfter(Instant.now()) ? Optional.of(until) : Optional.empty();
    }

    private static Instant latest(Instant current, Timestamp candidate) {
        if (candidate == null) {
            return current;
        }
        Instant value = candidate.toInstant();
        return current == null || value.isAfter(current) ? value : current;
    }
}
