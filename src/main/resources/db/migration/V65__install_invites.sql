-- Invitation a installer l'app (InstallInviteService), et socle commun des invitations.
--
-- app_installs : un joueur dont l'app a ete ouverte installee (icone de l'ecran d'accueil,
-- ou application Android / iOS), sur n'importe quel appareil. L'app le signale a chaque
-- ouverture ; c'est ce qui arrete l'invitation et mesure son effet.
CREATE TABLE app_installs (
    user_id             BIGINT       NOT NULL,
    first_installed_at  DATETIME(6)  NOT NULL,
    last_seen_at        DATETIME(6)  NOT NULL,
    -- android, ios, desktop, native-android, native-ios : dernier appareil vu.
    platform            VARCHAR(20)  NULL,
    PRIMARY KEY (user_id),
    KEY ix_app_installs_first (first_installed_at),
    CONSTRAINT fk_app_installs_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE
) ENGINE = InnoDB;

-- Suivi des invitations, une ligne par invitation et par joueur. Sert a l'invitation a
-- installer l'app (kind = INSTALL) et aux invitations futures ; l'invitation au premier
-- quiz solo garde sa table (first_solo_invites, V64). Memes colonnes que celle-ci.
CREATE TABLE player_invites (
    kind               VARCHAR(30)  NOT NULL,
    user_id            BIGINT       NOT NULL,
    first_invited_at   DATETIME(6)  NULL,
    skipped_until      DATETIME(6)  NULL,
    popups_shown       INT          NOT NULL DEFAULT 0,
    last_popup_at      DATETIME(6)  NULL,
    last_dismissed_at  DATETIME(6)  NULL,
    sends              INT          NOT NULL DEFAULT 0,
    emails_sent        INT          NOT NULL DEFAULT 0,
    pushes_sent        INT          NOT NULL DEFAULT 0,
    last_sent_at       DATETIME(6)  NULL,
    popup_clicks       INT          NOT NULL DEFAULT 0,
    email_clicks       INT          NOT NULL DEFAULT 0,
    push_clicks        INT          NOT NULL DEFAULT 0,
    PRIMARY KEY (kind, user_id),
    KEY ix_player_invites_user (user_id, last_sent_at),
    CONSTRAINT fk_player_invites_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE
) ENGINE = InnoDB;
