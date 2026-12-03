package com.raikiservice.raf.notification.service;

import java.util.Map;

import com.raikiservice.raf.notification.domain.NotificationType;

/**
 * Contenu d'une notification.
 *
 * @param data donnees de navigation pour le frontend (identifiant du quiz, du retrait...)
 * @param path chemin dans le frontend vers l'ecran concerne (ex. {@code /quiz/12}) :
 *             lien de l'email et cible du clic sur le push
 * @param groupKey regroupement : tant que la derniere notification de ce groupe n'est
 *             pas lue, elle est mise a jour au lieu d'en creer une autre (sans email ni push)
 */
public record NotificationMessage(
        NotificationType type,
        String title,
        String body,
        Map<String, Object> data,
        String path,
        String groupKey) {

    public NotificationMessage {
        data = data == null ? Map.of() : Map.copyOf(data);
    }

    public NotificationMessage(NotificationType type, String title, String body, Map<String, Object> data,
            String path) {
        this(type, title, body, data, path, null);
    }

    /** Destinataire et contenu, pour les envois personnalises (un rang, un montant). */
    public record Delivery(Long userId, NotificationMessage message) {
    }
}
