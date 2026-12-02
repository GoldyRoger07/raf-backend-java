package com.raikiservice.raf.community.service;

/** Etat du fil de commentaires d'un element (actualite, quiz...). */
public enum CommentsState {
    /** On lit et on ecrit. */
    OPEN,
    /** On lit, on n'ecrit plus (ni commentaire, ni reponse). */
    LOCKED,
    /** Fil masque aux joueurs. */
    CLOSED
}
