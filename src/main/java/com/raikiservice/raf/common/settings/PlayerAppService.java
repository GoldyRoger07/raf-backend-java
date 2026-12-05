package com.raikiservice.raf.common.settings;

import com.raikiservice.raf.common.error.ApiException;
import com.raikiservice.raf.common.error.ErrorCode;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Comportements de l'app joueur pilotes depuis le back-office, lus sans connexion
 * par l'app ({@code GET /api/public/app-config}).
 *
 * <p>Rappel de confirmation de l'email : la fenetre qui revient tant que l'email du
 * joueur n'est pas confirme, toutes les {@code emailReminderDelaySeconds} secondes
 * apres sa fermeture (10 par defaut, de 5 a 86 400). Active par defaut. Le
 * couper ne leve aucune exigence : un email non confirme bloque toujours la
 * verification du telephone et les retraits.
 *
 * <p>Recharge des joueurs par leur leader : active par defaut. La couper masque le
 * bouton dans l'app et refuse toute nouvelle recharge (LeaderTransferService).
 *
 * <p>Conversion des gains en credits : active par defaut. La couper masque le bouton
 * de l'ecran Recharger et refuse toute nouvelle conversion (TopUpService).
 *
 * <p>Recharge en ligne MonCash / NatCash : active par defaut, mais proposee
 * seulement si la passerelle est configuree (OnlineTopUpService). La couper
 * masque l'option dans l'app et refuse toute nouvelle recharge en ligne ; les
 * paiements deja lances sont toujours credites.
 *
 * <p>Retraits automatiques : actives par defaut, effectifs seulement avec une cle
 * Tranzak reelle autorisee aux payouts (AutoPayoutService). Les couper fait revenir
 * au versement manuel (l'agent envoie l'argent puis saisit la reference).
 *
 * <p>Quiz solo : visibles par defaut. Couper l'interrupteur masque d'un coup tous les
 * quiz solo ouverts, comme le masquage d'un quiz (QuizAccess) : ils sortent de la
 * liste des joueurs, aucune nouvelle partie ne demarre et l'ouverture d'un quiz
 * solo n'est annoncee qu'aux comptes de test. Une partie en cours va a son terme ;
 * le staff et les comptes de test voient toujours les quiz.
 *
 * <p>Premiere partie solo offerte : coupee par defaut. Activee, la premiere partie solo
 * payante d'un compte ne coute rien et rapporte le prix complet au sans-faute, une fois
 * par compte et par groupe de comptes lies par appareil (FirstSoloOfferService).
 *
 * <p>Parties solo par sujet et par jour : 1 par defaut, 0 = illimite, de 1 a
 * {@value #SOLO_DAILY_PLAYS_MAX} sinon. Un quiz peut avoir sa propre valeur
 * (SoloDailyPlaysService).
 */
@Service
@RequiredArgsConstructor
public class PlayerAppService {

    private final SettingsService settingsService;

    /** En modification, un champ absent (null) garde sa valeur actuelle. */
    public record PlayerAppConfig(Boolean emailReminderEnabled, Boolean leaderTransferEnabled,
            Boolean winningsConversionEnabled, Boolean onlineTopUpEnabled, Boolean autoPayoutEnabled,
            Boolean soloQuizzesVisible, Boolean firstSoloFreeEnabled, Integer emailReminderDelaySeconds,
            Integer soloDailyPlays) {

        public PlayerAppConfig(Boolean emailReminderEnabled, Boolean leaderTransferEnabled,
                Boolean winningsConversionEnabled, Boolean onlineTopUpEnabled, Boolean autoPayoutEnabled,
                Boolean soloQuizzesVisible, Boolean firstSoloFreeEnabled, Integer emailReminderDelaySeconds) {
            this(emailReminderEnabled, leaderTransferEnabled, winningsConversionEnabled, onlineTopUpEnabled,
                    autoPayoutEnabled, soloQuizzesVisible, firstSoloFreeEnabled, emailReminderDelaySeconds, null);
        }
    }

    public static final int SOLO_DAILY_PLAYS_DEFAULT = 1;
    public static final int SOLO_DAILY_PLAYS_MAX = 100;

    public static final int EMAIL_REMINDER_DELAY_DEFAULT = 10;
    public static final int EMAIL_REMINDER_DELAY_MIN = 5;
    /** Une journee : au-dela, le rappel ne reviendrait plus dans la pratique. */
    public static final int EMAIL_REMINDER_DELAY_MAX = 86_400;

    @Transactional(readOnly = true)
    public PlayerAppConfig get() {
        return new PlayerAppConfig(flag(SettingKeys.APP_EMAIL_REMINDER_ENABLED),
                flag(SettingKeys.APP_LEADER_TRANSFER_ENABLED), flag(SettingKeys.APP_WINNINGS_CONVERSION_ENABLED),
                flag(SettingKeys.APP_ONLINE_TOPUP_ENABLED), flag(SettingKeys.APP_AUTO_PAYOUT_ENABLED),
                flag(SettingKeys.APP_SOLO_QUIZZES_VISIBLE), flag(SettingKeys.APP_FIRST_SOLO_FREE_ENABLED, false),
                emailReminderDelaySeconds(), soloDailyPlays());
    }

    /** Parties solo par sujet et par jour, valeur globale : 0 = illimite. Hors bornes en base : 1. */
    @Transactional(readOnly = true)
    public int soloDailyPlays() {
        long value = settingsService.getLong(SettingKeys.APP_SOLO_DAILY_PLAYS, SOLO_DAILY_PLAYS_DEFAULT);
        return value < 0 || value > SOLO_DAILY_PLAYS_MAX ? SOLO_DAILY_PLAYS_DEFAULT : (int) value;
    }

    /** Valeur hors bornes en base (modifiee a la main) : ramenee dans les bornes. */
    private int emailReminderDelaySeconds() {
        long value = settingsService.getLong(SettingKeys.APP_EMAIL_REMINDER_DELAY_SECONDS,
                EMAIL_REMINDER_DELAY_DEFAULT);
        return (int) Math.max(EMAIL_REMINDER_DELAY_MIN, Math.min(EMAIL_REMINDER_DELAY_MAX, value));
    }

    @Transactional(readOnly = true)
    public boolean winningsConversionEnabled() {
        return flag(SettingKeys.APP_WINNINGS_CONVERSION_ENABLED);
    }

    @Transactional(readOnly = true)
    public boolean onlineTopUpEnabled() {
        return flag(SettingKeys.APP_ONLINE_TOPUP_ENABLED);
    }

    @Transactional(readOnly = true)
    public boolean autoPayoutEnabled() {
        return flag(SettingKeys.APP_AUTO_PAYOUT_ENABLED);
    }

    @Transactional(readOnly = true)
    public boolean firstSoloFreeEnabled() {
        return flag(SettingKeys.APP_FIRST_SOLO_FREE_ENABLED, false);
    }

    @Transactional(readOnly = true)
    public boolean soloQuizzesVisible() {
        return flag(SettingKeys.APP_SOLO_QUIZZES_VISIBLE);
    }

    @Transactional(readOnly = true)
    public boolean leaderTransferEnabled() {
        return flag(SettingKeys.APP_LEADER_TRANSFER_ENABLED);
    }

    /** Modification tracee au journal d'audit (SETTING_UPDATED). */
    @Transactional
    public PlayerAppConfig update(Long actorId, PlayerAppConfig request) {
        Integer delay = request.emailReminderDelaySeconds();
        if (delay != null && (delay < EMAIL_REMINDER_DELAY_MIN || delay > EMAIL_REMINDER_DELAY_MAX)) {
            throw new ApiException(ErrorCode.SETTING_INVALID, "Le delai du rappel doit etre entre "
                    + EMAIL_REMINDER_DELAY_MIN + " et " + EMAIL_REMINDER_DELAY_MAX + " secondes.");
        }
        Integer plays = request.soloDailyPlays();
        if (plays != null && (plays < 0 || plays > SOLO_DAILY_PLAYS_MAX)) {
            throw new ApiException(ErrorCode.SETTING_INVALID, "Les parties solo par jour doivent etre entre 1 et "
                    + SOLO_DAILY_PLAYS_MAX + ", ou illimitees.");
        }
        PlayerAppConfig current = get();
        if (plays != null && plays != current.soloDailyPlays().intValue()) {
            settingsService.update(actorId, SettingKeys.APP_SOLO_DAILY_PLAYS, String.valueOf(plays));
        }
        if (delay != null && delay != current.emailReminderDelaySeconds().intValue()) {
            settingsService.update(actorId, SettingKeys.APP_EMAIL_REMINDER_DELAY_SECONDS, String.valueOf(delay));
        }
        change(actorId, SettingKeys.APP_EMAIL_REMINDER_ENABLED, current.emailReminderEnabled(),
                request.emailReminderEnabled());
        change(actorId, SettingKeys.APP_LEADER_TRANSFER_ENABLED, current.leaderTransferEnabled(),
                request.leaderTransferEnabled());
        change(actorId, SettingKeys.APP_WINNINGS_CONVERSION_ENABLED, current.winningsConversionEnabled(),
                request.winningsConversionEnabled());
        change(actorId, SettingKeys.APP_ONLINE_TOPUP_ENABLED, current.onlineTopUpEnabled(),
                request.onlineTopUpEnabled());
        change(actorId, SettingKeys.APP_AUTO_PAYOUT_ENABLED, current.autoPayoutEnabled(),
                request.autoPayoutEnabled());
        change(actorId, SettingKeys.APP_SOLO_QUIZZES_VISIBLE, current.soloQuizzesVisible(),
                request.soloQuizzesVisible());
        change(actorId, SettingKeys.APP_FIRST_SOLO_FREE_ENABLED, current.firstSoloFreeEnabled(),
                request.firstSoloFreeEnabled());
        return get();
    }

    private void change(Long actorId, String key, boolean current, Boolean requested) {
        if (requested != null && requested != current) {
            settingsService.update(actorId, key, String.valueOf(requested));
        }
    }

    private boolean flag(String key) {
        return flag(key, true);
    }

    private boolean flag(String key, boolean byDefault) {
        return Boolean.parseBoolean(settingsService.getString(key, String.valueOf(byDefault)));
    }
}
