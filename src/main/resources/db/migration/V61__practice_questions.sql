-- Entrainement : nombre de questions par partie reglable (PracticeService).
-- Valeur globale app.practice.questions (5 par defaut, 3 a 30) ; un sujet peut avoir la
-- sienne (categories.practice_questions, NULL = valeur globale). Un sujet qui a moins de
-- questions publiees que le reglage donne une partie plus courte ; sous 3, il est masque.
-- Une partie deja lancee garde son nombre (practice_sessions.question_count).
ALTER TABLE categories
    ADD COLUMN practice_questions INT NULL AFTER practice_daily_limit;
