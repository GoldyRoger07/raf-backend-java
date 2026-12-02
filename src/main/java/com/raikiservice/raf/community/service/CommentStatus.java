package com.raikiservice.raf.community.service;

public enum CommentStatus {
    /** Lu par tous. */
    VISIBLE,
    /** En attente de validation par le staff ; lu par son auteur seulement. */
    PENDING,
    /** Masque par le staff ; lu par son auteur seulement, avec la mention. */
    HIDDEN,
    /** Retire par son auteur ; n'apparait plus. */
    DELETED
}
