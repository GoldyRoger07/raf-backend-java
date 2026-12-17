package com.raikiservice.raf.common.settings;

import java.util.Map;

public final class SettingKeys {

    public static final String CREDIT_HTG_RATE = "credit.htg_rate";
    public static final String WITHDRAWAL_MIN_HTG = "withdrawal.min_htg";
    public static final String WITHDRAWAL_MAX_HTG_PER_DAY = "withdrawal.max_htg_per_day";
    public static final String WITHDRAWAL_FEE_HTG = "withdrawal.fee_htg";
    public static final String WITHDRAWAL_COUNTER_FEE_HTG = "withdrawal.counter_fee_htg";
    /** Retrait automatique (payout Tranzak) : frais de la passerelle retenus au joueur, en points de base. */
    public static final String WITHDRAWAL_PAYOUT_FEE_BPS = "withdrawal.payout_fee_bps";
    public static final String GAME_POOL_RATIO_MIN = "game.pool_ratio_min";
    public static final String GAME_NETWORK_GRACE_SECONDS = "game.network_grace_seconds";
    public static final String GAME_QUESTION_GRACE_MS = "game.question_grace_ms";
    public static final String GAME_MIN_ANSWER_MS = "game.min_answer_ms";
    public static final String GAME_FAST_ANSWER_FLAG_COUNT = "game.fast_answer_flag_count";
    public static final String QUESTION_IMPORT_MAX_ROWS = "question.import_max_rows";
    public static final String AI_MAX_QUESTIONS_PER_REQUEST = "ai.max_questions_per_request";
    public static final String AI_MAX_REQUESTS_PER_DAY = "ai.max_requests_per_day";
    /** Recharge en ligne (Tranzak) : frais factures au joueur en points de base, bornes en HTG. */
    public static final String TOPUP_ONLINE_FEE_BPS = "topup.online_fee_bps";
    public static final String TOPUP_ONLINE_MIN_HTG = "topup.online_min_htg";
    public static final String TOPUP_ONLINE_MAX_HTG = "topup.online_max_htg";
    /** Bornes d'une recharge d'un joueur par son leader, en credits. */
    public static final String LEADER_TRANSFER_MIN_CREDITS = "leader.transfer_min_credits";
    public static final String LEADER_TRANSFER_MAX_CREDITS = "leader.transfer_max_credits";

    /** Reseaux sociaux : ni des entiers ni reserves au super-administrateur, voir SocialService. */
    public static final String INSTAGRAM_ENABLED = "social.instagram.enabled";
    public static final String INSTAGRAM_URL = "social.instagram.url";
    private static final String SOCIAL_PREFIX = "social.";

    /** Numeros ou les joueurs envoient leurs recharges a distance, voir DepositNumbersService. */
    public static final String DEPOSIT_MONCASH_ENABLED = "deposit.moncash.enabled";
    public static final String DEPOSIT_MONCASH_NUMBER = "deposit.moncash.number";
    public static final String DEPOSIT_NATCASH_ENABLED = "deposit.natcash.enabled";
    public static final String DEPOSIT_NATCASH_NUMBER = "deposit.natcash.number";
    private static final String DEPOSIT_PREFIX = "deposit.";

    /** Comportement de l'app joueur, voir PlayerAppService. */
    public static final String APP_EMAIL_REMINDER_ENABLED = "app.email_reminder.enabled";
    /** Secondes entre deux apparitions du rappel (apres fermeture), 10 par defaut, voir PlayerAppService. */
    public static final String APP_EMAIL_REMINDER_DELAY_SECONDS = "app.email_reminder.delay_seconds";
    /** Recharge des joueurs par leur leader, voir LeaderTransferService. */
    public static final String APP_LEADER_TRANSFER_ENABLED = "app.leader_transfer.enabled";
    /** Conversion des gains (HTG) en credits par le joueur, voir TopUpService#convertWinnings. */
    public static final String APP_WINNINGS_CONVERSION_ENABLED = "app.winnings_conversion.enabled";
    /** Recharge en ligne MonCash / NatCash par la passerelle, voir OnlineTopUpService. */
    public static final String APP_ONLINE_TOPUP_ENABLED = "app.online_topup.enabled";
    /** Envoi automatique des retraits MonCash / NatCash a l'approbation, voir AutoPayoutService. */
    public static final String APP_AUTO_PAYOUT_ENABLED = "app.auto_payout.enabled";
    /** Interrupteur global des quiz solo ouverts : coupe, ils sont tous masques, voir QuizAccess. */
    public static final String APP_SOLO_QUIZZES_VISIBLE = "app.solo_quizzes.visible";
    /** Premiere partie solo offerte, une fois par compte ; coupee par defaut, voir FirstSoloOfferService. */
    public static final String APP_FIRST_SOLO_FREE_ENABLED = "app.first_solo_free.enabled";
    /**
     * Anti-fraude pour tous les joueurs (staff exclu) ; coupe par defaut, voir AntiFraudService.
     * Prive : jamais renvoye par la config publique de l'app.
     */
    public static final String APP_ANTI_FRAUD_ALL_PLAYERS = "app.anti_fraud.all_players";
    /** Anti-fraude : ajout automatique a la liste apres N sans-faute solo payants (coupe par defaut). */
    public static final String APP_ANTI_FRAUD_AUTO_ENABLED = "app.anti_fraud.auto_enabled";
    /** Anti-fraude : N, le nombre de sans-faute solo payants qui fait entrer dans la liste. */
    public static final String APP_ANTI_FRAUD_AUTO_THRESHOLD = "app.anti_fraud.auto_threshold";
    /**
     * Codes de retrait (confirmation, remise au guichet, retrait au guichet) envoyes par
     * email au lieu du SMS, en secours si les SMS sont indisponibles. Coupe par defaut,
     * reserve au SUPER_ADMIN : voir WithdrawalCodeService.
     */
    public static final String APP_WITHDRAWAL_CODES_BY_EMAIL = "app.withdrawal_codes_by_email";
    /**
     * Disjoncteur de rentabilite des quiz solo (SoloBreakerService) : coupe par defaut. Sur
     * les N dernieres parties d'un quiz, au moins M jouees, prix verses au-dela de X % des
     * recettes : le quiz est masque.
     */
    public static final String APP_SOLO_BREAKER_ENABLED = "app.solo_breaker.enabled";
    public static final String APP_SOLO_BREAKER_WINDOW_GAMES = "app.solo_breaker.window_games";
    public static final String APP_SOLO_BREAKER_MIN_GAMES = "app.solo_breaker.min_games";
    public static final String APP_SOLO_BREAKER_MAX_PAYOUT_PERCENT = "app.solo_breaker.max_payout_percent";
    /**
     * Solo : parties par joueur, par sujet et par jour (SoloDailyPlaysService), 1 par
     * defaut, 0 = illimite. Un quiz peut avoir sa propre valeur.
     */
    public static final String APP_SOLO_DAILY_PLAYS = "app.solo.daily_plays";
    /** Entrainement gratuit : parties par jour et par joueur (PracticeService), 3 par defaut. */
    public static final String APP_PRACTICE_DAILY_LIMIT = "app.practice.daily_limit";
    /**
     * Entrainement gratuit : questions par partie (PracticeService), 5 par defaut, 3 a 30.
     * Un sujet peut avoir sa propre valeur (categories.practice_questions).
     */
    public static final String APP_PRACTICE_QUESTIONS = "app.practice.questions";
    /**
     * Entrainement : bonne reponse montree apres chaque question (CorrectionService), active
     * par defaut. Un sujet peut avoir sa valeur (categories.practice_show_answer).
     */
    public static final String APP_PRACTICE_SHOW_ANSWER = "app.practice.show_answer";
    /** Entrainement : explication montree apres chaque question, active par defaut (categories.practice_show_explanation). */
    public static final String APP_PRACTICE_SHOW_EXPLANATION = "app.practice.show_explanation";
    /**
     * Solo : « juste / faux » apres chaque question, sans la bonne reponse (CorrectionService),
     * coupe par defaut. Un quiz peut avoir sa valeur (quizzes.answer_feedback).
     */
    public static final String APP_SOLO_ANSWER_FEEDBACK = "app.solo.answer_feedback";
    /**
     * Freemium (FreemiumService) : l'entrainement propose le quiz solo payant relie a chaque
     * sujet. Coupe par defaut. Rappel unique apres N entrainements sans partie solo.
     */
    public static final String APP_FREEMIUM_ENABLED = "app.freemium.enabled";
    public static final String APP_FREEMIUM_REMINDER_AFTER = "app.freemium.reminder_after";
    /**
     * Cashback du quasi sans-faute en solo (SoloCashbackService) : coupe par defaut. Taux
     * global (% du prix d'entree), plafond par joueur et par jour, nombre minimum de
     * questions de la partie.
     */
    public static final String APP_SOLO_CASHBACK_ENABLED = "app.solo_cashback.enabled";
    public static final String APP_SOLO_CASHBACK_PERCENT = "app.solo_cashback.percent";
    public static final String APP_SOLO_CASHBACK_DAILY_LIMIT = "app.solo_cashback.daily_limit";
    public static final String APP_SOLO_CASHBACK_MIN_QUESTIONS = "app.solo_cashback.min_questions";

    /** Chasse aux cles (BountyService) : nom et sous-titre dans l'app, versement automatique. */
    public static final String APP_BOUNTY_NAME = "app.bounty.name";
    public static final String APP_BOUNTY_SUBTITLE = "app.bounty.subtitle";
    public static final String APP_BOUNTY_AUTO_PAYOUT = "app.bounty.auto_payout";
    /**
     * Abonnements (SubscriptionService) : « Mode abonnement », coupe par defaut ; commission
     * des leaders sur les abonnements de leurs filleuls (%) ; rappel N jours avant l'echeance.
     */
    public static final String APP_SUBSCRIPTION_ENABLED = "app.subscription.enabled";
    public static final String APP_SUBSCRIPTION_LEADER_PERCENT = "app.subscription.leader_percent";
    public static final String APP_SUBSCRIPTION_REMINDER_DAYS = "app.subscription.reminder_days";
    /**
     * Annonce d'un nouveau quiz aux joueurs (QuizOpeningNotifier), pour les quiz solo et de
     * groupe separement : envoi automatique, push, notification dans l'app, titre et texte
     * personnalises (vides : texte par defaut). Suffixes {@code .enabled}, {@code .push},
     * {@code .inbox}, {@code .title}, {@code .body}.
     */
    public static final String APP_QUIZ_NOTIFY_SOLO = "app.quiz_notify.solo";
    public static final String APP_QUIZ_NOTIFY_GROUP = "app.quiz_notify.group";
    /**
     * Invitation au premier quiz solo (FirstSoloInviteService) : interrupteur (coupe par
     * defaut), quiz propose, fenetre dans l'app, email, push et textes. Suffixes listes
     * dans FirstSoloInviteService.
     */
    public static final String APP_FIRST_SOLO_INVITE = "app.first_solo_invite";
    /**
     * Invitation a installer l'app (InstallInviteService) : memes suffixes que l'invitation
     * au premier quiz solo, sans le quiz propose. Coupee par defaut.
     */
    public static final String APP_INSTALL_INVITE = "app.install_invite";
    /**
     * Invitations (InviteCoordinator) : ordre de priorite ({@code .order}, ex.
     * {@code FIRST_SOLO,INSTALL}) et ecart minimum en heures entre deux emails ou push
     * d'invitations differentes ({@code .gap_hours}).
     */
    public static final String APP_INVITES = "app.invites";
    /**
     * Onglets de l'accueil de l'app joueur (HomeTabsService) : prefixe des cles
     * {@code .order}, {@code .default} et {@code .<onglet>.visible / .label_fr / .label_ht / .icon}.
     */
    public static final String APP_HOME_TABS = "app.home_tabs";
    private static final String APP_PREFIX = "app.";

    /** Parametre gere par son propre ecran, hors de la liste des parametres entiers. */
    public static boolean hasOwnScreen(String key) {
        return key.startsWith(SOCIAL_PREFIX) || key.startsWith(DEPOSIT_PREFIX)
                || key.startsWith(APP_PREFIX);
    }

    /**
     * Valeur minimale acceptee depuis le back-office. Tous les parametres sont des
     * entiers ; ceux qui servent de diviseur ou de seuil d'existence (valeur du
     * credit, ratio du vivier, plafonds) ne peuvent pas descendre a zero.
     */
    private static final Map<String, Long> MIN_VALUES = Map.ofEntries(
            Map.entry(CREDIT_HTG_RATE, 1L),
            Map.entry(WITHDRAWAL_MIN_HTG, 1L),
            Map.entry(WITHDRAWAL_MAX_HTG_PER_DAY, 1L),
            Map.entry(GAME_POOL_RATIO_MIN, 1L),
            Map.entry(GAME_FAST_ANSWER_FLAG_COUNT, 1L),
            Map.entry(QUESTION_IMPORT_MAX_ROWS, 1L),
            Map.entry(AI_MAX_QUESTIONS_PER_REQUEST, 1L),
            Map.entry(LEADER_TRANSFER_MIN_CREDITS, 1L),
            Map.entry(LEADER_TRANSFER_MAX_CREDITS, 1L),
            Map.entry(TOPUP_ONLINE_MIN_HTG, 1L),
            Map.entry(TOPUP_ONLINE_MAX_HTG, 1L));

    public static long minValue(String key) {
        return MIN_VALUES.getOrDefault(key, 0L);
    }

    private SettingKeys() {
    }
}
