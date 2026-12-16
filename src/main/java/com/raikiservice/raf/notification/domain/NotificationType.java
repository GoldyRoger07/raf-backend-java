package com.raikiservice.raf.notification.domain;

import java.util.EnumSet;
import java.util.Set;

import lombok.Getter;

/**
 * Types de notification et leurs canaux par defaut (en plus de l'in-app, toujours
 * enregistre).
 *
 * <p>L'email est reserve a ce qui touche a l'argent ou a ce que le joueur doit
 * savoir meme hors de l'application. Les evenements de masse (debut, cloture d'un
 * quiz) passent par le push : un email a chaque detenteur de ticket serait du
 * bruit, et couterait cher.
 */
@Getter
public enum NotificationType {

    QUIZ_SCHEDULED("Demarrage programme d'un quiz", EnumSet.of(NotificationChannel.PUSH)),
    QUIZ_STARTED("Un quiz a demarre", EnumSet.of(NotificationChannel.PUSH)),
    QUIZ_CLOSING("Compte a rebours de cloture", EnumSet.of(NotificationChannel.PUSH)),
    QUIZ_CANCELLED("Quiz annule et tickets rembourses",
            EnumSet.of(NotificationChannel.EMAIL, NotificationChannel.PUSH)),
    QUIZ_RESULTS("Resultats d'un quiz", EnumSet.of(NotificationChannel.PUSH)),
    /** Envoye a tous les joueurs : push seulement, un email par quiz serait du bruit. */
    SOLO_QUIZ_OPENED("Nouveau quiz solo disponible", EnumSet.of(NotificationChannel.PUSH)),
    /** Tickets en vente : envoye a tous les joueurs, push seulement comme le solo. */
    GROUP_QUIZ_OPENED("Nouveau quiz de groupe disponible", EnumSet.of(NotificationChannel.PUSH)),
    PRIZE_WON("Gain remporte", EnumSet.of(NotificationChannel.EMAIL, NotificationChannel.PUSH)),
    TOPUP_CONFIRMED("Recharge confirmee", EnumSet.of(NotificationChannel.PUSH)),
    WITHDRAWAL_APPROVED("Retrait approuve", EnumSet.of(NotificationChannel.PUSH)),
    WITHDRAWAL_PAID("Retrait verse", EnumSet.of(NotificationChannel.EMAIL, NotificationChannel.PUSH)),
    /** Une tranche d'un retrait est versee, le reste suivra. */
    WITHDRAWAL_PARTIALLY_PAID("Retrait verse en partie",
            EnumSet.of(NotificationChannel.EMAIL, NotificationChannel.PUSH)),
    /** Retrait verse en partie et clos : le reste est rendu aux gains. */
    WITHDRAWAL_CLOSED("Retrait clos, reste rendu",
            EnumSet.of(NotificationChannel.EMAIL, NotificationChannel.PUSH)),
    WITHDRAWAL_REJECTED("Retrait refuse",
            EnumSet.of(NotificationChannel.EMAIL, NotificationChannel.PUSH)),
    /**
     * Message ecrit par l'equipe depuis le back-office. Les canaux sont choisis a
     * l'envoi ; le joueur peut couper l'email et le push des annonces, sauf pour
     * un message marque important (service, compte, argent).
     */
    ANNOUNCEMENT("Annonces de l'equipe RAF",
            EnumSet.of(NotificationChannel.EMAIL, NotificationChannel.PUSH)),
    /** Commentaires : quelqu'un a repondu a mon commentaire. */
    COMMENT_REPLY("Reponse a mon commentaire", EnumSet.of(NotificationChannel.PUSH)),
    /** Commentaires : « j'aime » regroupes, une notification non lue par commentaire. */
    COMMENT_LIKES("J'aime sur mes commentaires", EnumSet.of(NotificationChannel.PUSH)),
    /** Commentaires : masque par la moderation, ou interdiction de commenter. */
    COMMENT_MODERATION("Moderation de mes commentaires", EnumSet.of(NotificationChannel.PUSH)),
    /** Freemium : rappel unique qui propose le quiz solo payant apres quelques entrainements. */
    FREEMIUM_REMINDER("Invitation a passer au quiz solo apres l'entrainement",
            EnumSet.of(NotificationChannel.EMAIL)),
    /**
     * Invitation a jouer un premier quiz solo (FirstSoloInviteService), email et push selon
     * les reglages du back-office ; le joueur peut couper l'un ou l'autre.
     */
    FIRST_SOLO_INVITE("Invitation a jouer mon premier quiz solo",
            EnumSet.of(NotificationChannel.EMAIL, NotificationChannel.PUSH)),
    /**
     * Invitation a installer l'app (InstallInviteService), email et push selon les reglages
     * du back-office ; le joueur peut couper l'un ou l'autre.
     */
    INSTALL_INVITE("Invitation a installer l'application",
            EnumSet.of(NotificationChannel.EMAIL, NotificationChannel.PUSH)),
    /** Abonnement : active, renouvele, rappel avant l'echeance, termine. */
    SUBSCRIPTION("Mon abonnement", EnumSet.of(NotificationChannel.EMAIL, NotificationChannel.PUSH)),
    /** Reserve aux administrateurs. */
    ADMIN_RECONCILIATION_ALERT("Alerte du rapprochement comptable",
            EnumSet.of(NotificationChannel.EMAIL)),
    /** Reserve aux administrateurs : une demande de retrait attend d'etre traitee. */
    ADMIN_WITHDRAWAL_REQUESTED("Nouvelle demande de retrait",
            EnumSet.of(NotificationChannel.EMAIL)),
    /** Reserve aux administrateurs : l'envoi automatique d'un retrait a echoue. */
    ADMIN_WITHDRAWAL_PAYOUT_FAILED("Echec de l'envoi automatique d'un retrait",
            EnumSet.of(NotificationChannel.EMAIL)),
    /** Reserve aux administrateurs : les codes de retrait passent par email, ou reviennent au SMS. */
    ADMIN_WITHDRAWAL_CODES_CHANNEL("Codes de retrait par email active ou coupe",
            EnumSet.of(NotificationChannel.EMAIL)),
    /** Reserve aux administrateurs : le disjoncteur de rentabilite a masque un quiz solo. */
    ADMIN_SOLO_BREAKER_TRIPPED("Quiz solo masque par le disjoncteur de rentabilite",
            EnumSet.of(NotificationChannel.EMAIL, NotificationChannel.PUSH));

    private final String description;
    private final Set<NotificationChannel> defaultChannels;

    /** Types envoyes aux seuls administrateurs, masques dans les preferences des joueurs. */
    public boolean isAdminOnly() {
        return name().startsWith("ADMIN_");
    }

    NotificationType(String description, Set<NotificationChannel> defaultChannels) {
        this.description = description;
        this.defaultChannels = defaultChannels;
    }
}
