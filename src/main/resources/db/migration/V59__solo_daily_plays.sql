-- Nombre de parties solo par sujet et par jour, reglable (SoloDailyPlaysService).
--
-- Avant : une seule partie par joueur, par sujet et par jour, et par appareil, gardee
-- par deux contraintes uniques. Desormais la limite se regle :
--   - globalement, ecran App joueur : app.solo.daily_plays (1 par defaut, 0 = illimite) ;
--   - par quiz solo : quizzes.solo_daily_plays (null = valeur globale, 0 = illimite) ;
--   - par profil fraudeur : fraud_profiles.solo_daily_plays (1 par defaut, 0 = pas de
--     plafond propre) ; la plus severe des deux s'applique.
-- La limite est partagee entre le compte, ses comptes lies et l'appareil du lancement.
--
-- Garde-fou en base contre deux lancements simultanes : chaque partie solo porte son
-- numero du jour, pour le joueur (solo_play_no) et pour l'appareil
-- (solo_device_play_no). Deux lancements simultanes calculent le meme numero et le
-- second bute sur l'index unique. Les parties de groupe et de test (solo_day NULL) et
-- les clients sans en-tete d'appareil (device_id NULL) y echappent : MySQL ne compare
-- pas les NULL dans un index unique.
--
-- Les parties deja jouees prennent le numero 1 : c'etait la seule du jour.
ALTER TABLE game_sessions
    ADD COLUMN solo_play_no INT NULL AFTER solo_day,
    ADD COLUMN solo_device_play_no INT NULL AFTER solo_play_no;

UPDATE game_sessions SET solo_play_no = 1 WHERE solo_day IS NOT NULL;
UPDATE game_sessions SET solo_device_play_no = 1 WHERE solo_day IS NOT NULL AND device_id IS NOT NULL;

-- Nouveaux index avant de retirer les anciens : ils commencent par les memes colonnes
-- et servent aussi aux cles etrangeres (user_id, category_id).
ALTER TABLE game_sessions
    ADD UNIQUE KEY uk_game_sessions_solo_play (user_id, category_id, solo_day, solo_play_no),
    ADD UNIQUE KEY uk_game_sessions_solo_device_play (category_id, solo_day, device_id, solo_device_play_no);

ALTER TABLE game_sessions
    DROP INDEX uk_game_sessions_solo_day,
    DROP INDEX uk_game_sessions_solo_device_day;

ALTER TABLE quizzes
    ADD COLUMN solo_daily_plays INT NULL;

ALTER TABLE fraud_profiles
    ADD COLUMN solo_daily_plays INT NOT NULL DEFAULT 1 AFTER questions_increase_percent;
