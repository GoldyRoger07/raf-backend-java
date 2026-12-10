-- Commentaires de fin de partie selon la note obtenue (ScoreCommentService).
-- Trois plages : LOW sous 50 %, MID de 50 % a 60 % inclus, HIGH au-dessus de 60 %.
-- L'app en tire un au hasard dans la plage de la note. Banque modifiable au back-office.
CREATE TABLE score_comments (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    band VARCHAR(10) NOT NULL,
    text VARCHAR(80) NOT NULL,
    position INT NOT NULL,
    INDEX idx_score_comments_band (band, position)
);

INSERT INTO score_comments (band, text, position) VALUES
('LOW', 'Pas cette fois, retente ta chance !', 1),
('LOW', 'Ce n''est que partie remise !', 2),
('LOW', 'Courage, la prochaine sera la bonne !', 3),
('LOW', 'Révise un peu et reviens plus fort !', 4),
('LOW', 'Chaque erreur te fait progresser !', 5),
('LOW', 'Un petit échauffement, on recommence ?', 6),
('MID', 'Pas mal, tu y es presque !', 1),
('MID', 'La moyenne est là, vise plus haut !', 2),
('MID', 'Correct, encore un petit effort !', 3),
('MID', 'Tu tiens le bon bout, continue !', 4),
('MID', 'Bien essayé, tu peux faire mieux !', 5),
('HIGH', 'Bravo, belle performance !', 1),
('HIGH', 'Excellent travail !', 2),
('HIGH', 'Tu maîtrises le sujet !', 3),
('HIGH', 'Impressionnant, continue comme ça !', 4),
('HIGH', 'Quel talent, chapeau !', 5),
('HIGH', 'Superbe score !', 6);
