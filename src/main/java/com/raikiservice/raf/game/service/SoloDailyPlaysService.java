package com.raikiservice.raf.game.service;

import java.time.LocalDate;
import java.util.Map;
import java.util.Optional;

import com.raikiservice.raf.auth.service.DeviceLinkService;
import com.raikiservice.raf.auth.service.DeviceLinkService.SoloPlays;
import com.raikiservice.raf.common.settings.PlayerAppService;
import com.raikiservice.raf.fraud.service.SoloAdjustment;
import com.raikiservice.raf.quiz.domain.Quiz;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Nombre de parties solo par sujet et par jour (heure d'Haiti).
 *
 * <p>La limite d'un quiz : la sienne ({@code quizzes.solo_daily_plays}) ou, a defaut, la
 * valeur globale de l'ecran App joueur (1 par defaut). Pour un joueur sous profil
 * fraudeur, le plafond du profil s'applique aussi : la plus basse l'emporte. 0 veut dire
 * « illimite » partout.
 *
 * <p>Les parties se comptent par sujet, et sont partagees entre le compte, ses comptes
 * lies par appareil et l'appareil du lancement : un second compte ne donne pas de
 * parties en plus. Meme illimite, une partie en cours sur un quiz est reprise au lieu
 * d'en lancer une autre (GameService).
 */
@Service
@RequiredArgsConstructor
public class SoloDailyPlaysService {

    /** Valeur de la limite qui veut dire « illimite ». */
    public static final int UNLIMITED = 0;

    private final PlayerAppService playerAppService;
    private final DeviceLinkService deviceLinkService;

    /** Valeur globale (ecran App joueur) : 0 = illimite. */
    @Transactional(readOnly = true)
    public int globalLimit() {
        return playerAppService.soloDailyPlays();
    }

    /** Limite d'un quiz pour tous les joueurs (sans profil fraudeur) : 0 = illimite. */
    @Transactional(readOnly = true)
    public int limitFor(Quiz quiz) {
        Integer own = quiz.getSoloDailyPlays();
        return own != null && own >= 0 ? own : globalLimit();
    }

    /** Limite d'un quiz pour un joueur, plafond de son profil fraudeur compris : 0 = illimite. */
    @Transactional(readOnly = true)
    public int limitFor(Quiz quiz, Optional<SoloAdjustment> adjustment) {
        int limit = limitFor(quiz);
        return adjustment.map(a -> a.dailyPlays(limit)).orElse(limit);
    }

    public static boolean reached(int limit, int played) {
        return limit != UNLIMITED && played >= limit;
    }

    /** Parties deja jouees ce jour-la sur le sujet, groupe de comptes et appareil compris. */
    @Transactional(readOnly = true)
    public SoloPlays played(Long userId, String deviceId, Long categoryId, LocalDate day) {
        return deviceLinkService.soloPlays(userId, deviceId, categoryId, day);
    }

    /** Parties jouees ce jour-la, sujet par sujet ; un sujet absent n'a pas ete joue. */
    @Transactional(readOnly = true)
    public Map<Long, Integer> playedBySubject(Long userId, String deviceId, LocalDate day) {
        return deviceLinkService.soloPlaysBySubject(userId, deviceId, day);
    }
}
