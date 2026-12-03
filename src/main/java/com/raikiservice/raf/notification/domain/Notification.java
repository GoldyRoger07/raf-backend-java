package com.raikiservice.raf.notification.domain;

import java.time.Instant;

import com.raikiservice.raf.common.domain.BaseEntity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

/** Notification in-app : l'historique consultable par le joueur. */
@Getter
@Setter
@Entity
@Table(name = "notifications")
public class Notification extends BaseEntity {

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 40)
    private NotificationType type;

    @Column(nullable = false, length = 160)
    private String title;

    @Column(nullable = false, length = 1000)
    private String body;

    /** JSON : de quoi ouvrir le bon ecran (quiz, retrait...). */
    @Column(length = 2000)
    private String data;

    /** Regroupement (voir NotificationMessage#groupKey) ; null : notification seule. */
    @Column(name = "group_key", length = 80)
    private String groupKey;

    @Column(name = "read_at")
    private Instant readAt;

    /** Popup a acquitter (bouton "J'ai compris") a l'ouverture de l'app. */
    @Column(name = "requires_ack", nullable = false)
    private boolean requiresAck;

    @Column(name = "acknowledged_at")
    private Instant acknowledgedAt;

    /** Au-dela, le popup ne s'affiche plus (la notification reste dans l'historique). */
    @Column(name = "expires_at")
    private Instant expiresAt;
}
