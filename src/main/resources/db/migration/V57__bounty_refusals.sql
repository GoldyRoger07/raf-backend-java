-- Chasse aux cles : gagnant refuse par le SUPER_ADMIN (fraude, compte lie...).
--
-- Prime gagnee mais pas encore versee : le SUPER_ADMIN peut refuser le gagnant. Ses cles
-- de cette prime sont retirees, il ne peut plus en collecter dans cette prime, et la
-- prime reprend (RUNNING) pour les autres joueurs, avec les memes cles.
CREATE TABLE bounty_exclusions (
    bounty_id     BIGINT       NOT NULL,
    user_id       BIGINT       NOT NULL,
    reason        VARCHAR(255) NOT NULL,
    -- Cles qu'il avait reunies, pour la trace.
    keys_removed  INT          NOT NULL,
    created_by_id BIGINT       NULL,
    created_at    DATETIME(6)  NOT NULL,
    PRIMARY KEY (bounty_id, user_id),
    CONSTRAINT fk_bounty_exclusions_bounty FOREIGN KEY (bounty_id) REFERENCES bounties (id) ON DELETE CASCADE,
    CONSTRAINT fk_bounty_exclusions_user FOREIGN KEY (user_id) REFERENCES users (id)
);
