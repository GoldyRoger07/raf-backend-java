-- Likes et commentaires, etape 2 : signalements des joueurs et mots interdits.
--
-- Un commentaire qui cumule app.community.report_threshold signalements ouverts (0 : jamais)
-- est masque automatiquement. Le staff tranche : reafficher, masquer, supprimer ou
-- ignorer ; ses signalements sont alors clos et ne comptent plus.

CREATE TABLE community_reports (
    id             BIGINT AUTO_INCREMENT PRIMARY KEY,
    comment_id     BIGINT       NOT NULL,
    user_id        BIGINT       NOT NULL,
    -- INSULT, SPAM, SCAM, SEXUAL, OTHER
    reason         VARCHAR(16)  NOT NULL,
    details        VARCHAR(500) NULL,
    created_at     DATETIME(6)  NOT NULL,
    -- Null : encore ouvert.
    resolved_at    DATETIME(6)  NULL,
    resolved_by_id BIGINT       NULL,
    -- Un seul signalement par joueur et par commentaire, meme apres decision du staff.
    CONSTRAINT uk_community_reports UNIQUE (comment_id, user_id),
    CONSTRAINT fk_community_reports_comment FOREIGN KEY (comment_id) REFERENCES community_comments (id),
    CONSTRAINT fk_community_reports_user FOREIGN KEY (user_id) REFERENCES users (id)
);

CREATE INDEX ix_community_reports_open ON community_reports (resolved_at, comment_id);

CREATE TABLE community_banned_words (
    id            BIGINT AUTO_INCREMENT PRIMARY KEY,
    word          VARCHAR(100) NOT NULL,
    -- Sans accents ni majuscules : c'est lui qui est compare au texte, en mots entiers.
    normalized    VARCHAR(400) NOT NULL,
    created_by_id BIGINT       NULL,
    created_at    DATETIME(6)  NOT NULL,
    CONSTRAINT uk_community_banned_words UNIQUE (normalized)
);
