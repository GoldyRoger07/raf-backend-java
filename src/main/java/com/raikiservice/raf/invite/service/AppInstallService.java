package com.raikiservice.raf.invite.service;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Set;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Joueurs dont l'app est installee : l'app signale, a chaque ouverture, qu'elle tourne
 * depuis l'icone de l'ecran d'accueil (PWA) ou en application Android / iOS. Une seule
 * fois suffit pour que le joueur compte comme installe, quel que soit l'appareil.
 */
@Service
@RequiredArgsConstructor
public class AppInstallService {

    public static final Set<String> PLATFORMS = Set.of("android", "ios", "desktop", "native-android", "native-ios");

    private final JdbcTemplate jdbc;

    @Transactional
    public void installed(Long userId, String platform) {
        String clean = platform == null ? null : platform.trim().toLowerCase();
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.update("INSERT INTO app_installs (user_id, first_installed_at, last_seen_at, platform) "
                + "VALUES (?, ?, ?, ?) ON DUPLICATE KEY UPDATE last_seen_at = VALUES(last_seen_at), "
                + "platform = COALESCE(VALUES(platform), platform)",
                userId, now, now, clean != null && PLATFORMS.contains(clean) ? clean : null);
    }

    @Transactional(readOnly = true)
    public boolean isInstalled(Long userId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM app_installs WHERE user_id = ?)", Boolean.class, userId));
    }
}
