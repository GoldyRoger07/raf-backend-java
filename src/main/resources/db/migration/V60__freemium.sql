-- Freemium : l'entrainement gratuit devient la porte d'entree des quiz solo payants
-- (FreemiumService). Interrupteur app.freemium.enabled, coupe par defaut.
--
-- Chaque sujet d'entrainement peut etre relie a la main a un quiz solo payant
-- (categories.practice_quiz_id) : il est propose au joueur quand ses entrainements du
-- jour sont epuises, et dans le rappel. Les questions restent celles du sujet
-- d'entrainement : le quiz payant n'est jamais devoile.
--
-- Limite d'entrainements par jour : la valeur globale (app.practice.daily_limit) est
-- partagee par les sujets sans limite propre ; un sujet avec sa propre limite
-- (categories.practice_daily_limit) se compte a part.
--
-- Rappel : une seule fois par joueur, apres app.freemium.reminder_after entrainements
-- termines sans aucune partie solo, dans l'app et par email (freemium_reminders).
ALTER TABLE categories
    ADD COLUMN practice_daily_limit INT NULL AFTER practice_enabled,
    ADD COLUMN practice_quiz_id BIGINT NULL AFTER practice_daily_limit,
    ADD CONSTRAINT fk_categories_practice_quiz FOREIGN KEY (practice_quiz_id) REFERENCES quizzes (id) ON DELETE SET NULL;

CREATE TABLE freemium_reminders (
    user_id      BIGINT       NOT NULL,
    category_id  BIGINT       NULL,
    quiz_id      BIGINT       NULL,
    sent_at      DATETIME(6)  NOT NULL,
    PRIMARY KEY (user_id),
    KEY ix_freemium_reminders_sent (sent_at),
    CONSTRAINT fk_freemium_reminders_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT fk_freemium_reminders_category FOREIGN KEY (category_id) REFERENCES categories (id) ON DELETE SET NULL,
    CONSTRAINT fk_freemium_reminders_quiz FOREIGN KEY (quiz_id) REFERENCES quizzes (id) ON DELETE SET NULL
) ENGINE = InnoDB;

CREATE INDEX ix_practice_sessions_category ON practice_sessions (category_id, user_id, started_at);
