package com.raikiservice.raf.invite.service;

import java.util.Map;
import java.util.Set;

import com.raikiservice.raf.common.config.AppProperties;
import com.raikiservice.raf.invite.service.InstallInviteService.Outgoing;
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
import org.springframework.stereotype.Component;

/**
 * Emails et push de l'invitation a installer l'app, lances par {@link InvitesScheduler}
 * dans l'ordre de priorite des invitations, 200 joueurs au plus par passage. Le lien mene
 * a /installer ; le parametre {@code installation} permet a l'app de compter le clic.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class InstallInviteScheduler {

    static final int BATCH = 200;
    static final String PATH = "/installer?installation=";

    private final InstallInviteService inviteService;
    private final NotificationDelivery notificationDelivery;
    private final MailSender mailSender;
    private final AppProperties appProperties;

    public void run() {
        for (Long userId : inviteService.dueUserIds(BATCH)) {
            try {
                inviteService.prepareSend(userId).ifPresent(this::deliver);
            } catch (RuntimeException e) {
                log.error("Invitation a installer l'app du joueur {} impossible", userId, e);
            }
        }
    }

    void deliver(Outgoing out) {
        boolean emailSent = false;
        boolean pushSent = false;
        if (out.sendEmail()) {
            try {
                mailSender.send(out.email(), out.emailSubject() + " - RAF",
                        MailTemplates.notification(out.firstName(), out.emailSubject(), out.emailBody(),
                                "Installer RAF", appProperties.frontendUrl() + PATH + "email"));
                emailSent = true;
            } catch (RuntimeException e) {
                log.warn("Email d'invitation a installer l'app non remis au joueur {}", out.userId(), e);
            }
        }
        if (out.sendPush()) {
            NotificationMessage message = new NotificationMessage(NotificationType.INSTALL_INVITE,
                    out.pushTitle(), out.pushBody(), Map.of(), PATH + "push");
            pushSent = notificationDelivery.deliver(new Delivery(out.userId(), message),
                    new DeliveryOptions(Set.of(NotificationChannel.PUSH), false, null, false)).pushSent();
        }
        inviteService.recordDelivered(out.userId(), emailSent, pushSent);
    }
}
