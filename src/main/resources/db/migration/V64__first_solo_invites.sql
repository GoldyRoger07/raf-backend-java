-- Invitation au premier quiz solo (FirstSoloInviteService).
--
-- Un joueur dont l'email est verifie et qui n'a jamais joue de partie solo (l'entrainement
-- et les parties de groupe ne comptent pas) est invite a en faire une : fenetre dans
-- l'app, email et push. Tout se regle au back-office (reglages app.first_solo_invite.*
-- dans app_settings, interrupteur coupe par defaut).
--
-- Une ligne par joueur examine, creee au premier affichage ou au premier envoi : elle
-- garde le quiz propose (le tirage aleatoire reste le meme tant que le quiz est jouable),
-- les compteurs de la fenetre et des envois, et les clics par canal.

CREATE TABLE first_solo_invites (
    user_id            BIGINT       NOT NULL,
    quiz_id            BIGINT       NULL,
    -- Premier affichage ou premier envoi ; null tant que le joueur n'a rien recu.
    first_invited_at   DATETIME(6)  NULL,
    -- Joueur ecarte par la tache des envois (fraudeur, compte lie ayant joue, aucun quiz
    -- ouvert) : il n'est pas reexamine avant cette date.
    skipped_until      DATETIME(6)  NULL,
    -- Fenetre dans l'app : affichages et derniere fermeture (le delai part de la).
    popups_shown       INT          NOT NULL DEFAULT 0,
    last_popup_at      DATETIME(6)  NULL,
    last_dismissed_at  DATETIME(6)  NULL,
    -- Envois (email et/ou push) : un envoi = une vague, premier envoi puis relances.
    sends              INT          NOT NULL DEFAULT 0,
    emails_sent        INT          NOT NULL DEFAULT 0,
    pushes_sent        INT          NOT NULL DEFAULT 0,
    last_sent_at       DATETIME(6)  NULL,
    -- Clics menant a la fiche du quiz, par canal.
    popup_clicks       INT          NOT NULL DEFAULT 0,
    email_clicks       INT          NOT NULL DEFAULT 0,
    push_clicks        INT          NOT NULL DEFAULT 0,
    PRIMARY KEY (user_id),
    KEY ix_first_solo_invites_first (first_invited_at),
    CONSTRAINT fk_first_solo_invites_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT fk_first_solo_invites_quiz FOREIGN KEY (quiz_id) REFERENCES quizzes (id) ON DELETE SET NULL
) ENGINE = InnoDB;
