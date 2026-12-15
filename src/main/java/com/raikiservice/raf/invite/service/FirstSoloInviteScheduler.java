package com.raikiservice.raf.invite.service;

import java.util.Map;
import java.util.Set;

import com.raikiservice.raf.common.config.AppProperties;
import com.raikiservice.raf.invite.service.FirstSoloInviteService.Outgoing;
import com.raikiservice.raf.notification.domain.NotificationChannel;
import com.raikiservice.raf.notification.domain.NotificationType;
import com.raikiservice.raf.notification.mail.MailSender;
import com.raikiservice.raf.notification.mail.MailTemplates;
import com.raikiservice.raf.notification.service.NotificationDelivery;
import com.raikiservice.raf.notification.service.NotificationDelivery.DeliveryOptions;
import com.raikiservice.raf.notification.service.NotificationMessage;
import com.raikiservice.raf.notification.service.NotificationMessage.Delivery;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Emails et push de l'invitation au premier quiz solo, toutes les 5 minutes, 200 joueurs
 * au plus par passage. Chaque joueur dans sa propre transaction : un echec n'empeche pas
 * les autres. Les envois partent hors transaction (un serveur SMTP lent ne tient aucune
 * connexion). Les liens menent a la fiche du quiz ; le parametre {@code invitation} permet
 * a l'app de compter le clic.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class FirstSoloInviteScheduler {

    static final int BATCH = 200;

    private final FirstSoloInviteService inviteService;
    private final NotificationDelivery notificationDelivery;
    private final MailSender mailSender;
    private final AppProperties appProperties;

    @Scheduled(fixedDelay = 300_000L, initialDelay = 90_000L)
    public void run() {
        for (Long userId : inviteService.dueUserIds(BATCH)) {
            try {
                inviteService.prepareSend(userId).ifPresent(this::deliver);
            } catch (RuntimeException e) {
                log.error("Invitation au premier quiz solo du joueur {} impossible", userId, e);
            }
        }
    }

    /** Envoie l'email et le push prepares, puis compte ce qui est vraiment parti. */
    void deliver(Outgoing out) {
        boolean emailSent = false;
        boolean pushSent = false;
        if (out.sendEmail()) {
            try {
                mailSender.send(out.email(), out.emailSubject() + " - RAF",
                        MailTemplates.notification(out.firstName(), out.emailSubject(), out.emailBody(),
                                "Jouer maintenant", link(out.quizId(), "email")));
                emailSent = true;
            } catch (RuntimeException e) {
                log.warn("Email d'invitation au premier quiz solo non remis au joueur {}", out.userId(), e);
            }
        }
        if (out.sendPush()) {
            NotificationMessage message = new NotificationMessage(NotificationType.FIRST_SOLO_INVITE,
                    out.pushTitle(), out.pushBody(), Map.of("quizId", out.quizId()), path(out.quizId(), "push"));
            pushSent = notificationDelivery.deliver(new Delivery(out.userId(), message),
                    new DeliveryOptions(Set.of(NotificationChannel.PUSH), false, null, false)).pushSent();
        }
        inviteService.recordDelivered(out.userId(), emailSent, pushSent);
    }

    private String link(Long quizId, String channel) {
        return appProperties.frontendUrl() + path(quizId, channel);
    }

    private static String path(Long quizId, String channel) {
        return "/quiz/" + quizId + "?invitation=" + channel;
    }
}
