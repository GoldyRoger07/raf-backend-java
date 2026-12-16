package com.raikiservice.raf.invite.service;

/**
 * Invitations gerees ensemble au back-office (ecran « Invitations ») : une fenetre a la
 * fois dans l'app, dans l'ordre de priorite choisi, et un ecart minimum entre deux emails
 * ou push d'invitations differentes. Une nouvelle invitation s'ajoute ici.
 */
public enum InviteKind {
    /** Jouer un premier quiz solo (FirstSoloInviteService). */
    FIRST_SOLO("Premier quiz solo"),
    /** Installer l'app (InstallInviteService). */
    INSTALL("Installer l'app");

    private final String label;

    InviteKind(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
