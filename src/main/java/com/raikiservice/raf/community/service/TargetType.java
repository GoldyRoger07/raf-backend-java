package com.raikiservice.raf.community.service;

import java.util.Locale;

import com.raikiservice.raf.common.error.ApiException;

/**
 * Ce qu'un joueur peut liker ou commenter. COMMENT ne sert qu'aux likes d'un commentaire :
 * on ne commente pas un commentaire, on y repond (parent_id).
 */
public enum TargetType {
    NEWS,
    QUIZ,
    COMMENT;

    /** Types ouverts aux joueurs dans les adresses (/api/community/news/12...). */
    public static TargetType fromPath(String value) {
        try {
            TargetType type = valueOf(value.trim().toUpperCase(Locale.ROOT));
            if (type != COMMENT) {
                return type;
            }
        } catch (IllegalArgumentException ignored) {
            // traite ci-dessous
        }
        throw ApiException.notFound("Contenu");
    }

    /** Prefixe des reglages du type : app.community.news.comments... */
    public String settingName() {
        return name().toLowerCase(Locale.ROOT);
    }
}
