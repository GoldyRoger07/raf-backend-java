-- Notifications regroupees (etape 3 des commentaires).
--
-- group_key : notifications du meme sujet (« j'aime » sur un meme commentaire). Tant
-- que la derniere n'est pas lue, la suivante la met a jour (texte, date) au lieu d'en
-- creer une autre, et ne repart ni par email ni par push.
ALTER TABLE notifications ADD COLUMN group_key VARCHAR(80) NULL;

CREATE INDEX ix_notifications_group ON notifications (user_id, group_key, read_at);
