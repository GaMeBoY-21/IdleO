-- The console's notices so far, moved to its own site, and V134's check read against every row, under a lock that lets
-- writes go on (ADR 0074). One the release before writes meanwhile still says app: what makes a notice the console's is
-- its link (Message.Site), so it's read as the admin site's all the same.
-- lock: only the few admins' own notices about the console are changed, and no other row is locked
UPDATE notifications.notifications SET site = 'admin' WHERE starts_with(link, '/admin/') AND site <> 'admin';
ALTER TABLE notifications.notifications VALIDATE CONSTRAINT notifications_site_check;
