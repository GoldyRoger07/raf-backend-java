-- Corrections montrees au joueur, reglables au back-office (CorrectionService).
--
-- Entrainement : bonne reponse et explication apres chaque question, deux interrupteurs
-- globaux (app.practice.show_answer, app.practice.show_explanation, actifs par defaut :
-- rien ne change a la mise en ligne). Un sujet peut avoir sa valeur (NULL = globale).
ALTER TABLE categories
    ADD COLUMN practice_show_answer BOOLEAN NULL AFTER practice_questions,
    ADD COLUMN practice_show_explanation BOOLEAN NULL AFTER practice_show_answer;

-- Solo : « juste / faux » apres chaque question, jamais la bonne reponse. Interrupteur
-- global app.solo.answer_feedback (coupe par defaut), valeur par quiz (NULL = globale).
-- Jamais pour une partie visee par l'anti-fraude, ni en soumission groupee (BATCH).
ALTER TABLE quizzes
    ADD COLUMN answer_feedback BOOLEAN NULL;

-- Decide au lancement et garde dans la partie : la question suivante part apres une
-- courte pause pendant laquelle le joueur voit si sa reponse etait juste.
ALTER TABLE game_sessions
    ADD COLUMN answer_feedback BOOLEAN NOT NULL DEFAULT FALSE AFTER anti_fraud;
