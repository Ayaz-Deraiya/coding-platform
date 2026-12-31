INSERT INTO roles(role_key) VALUES ('ADMIN'), ('USER');

INSERT INTO user_roles(user_id, role_key)
SELECT DISTINCT user_id, 'ADMIN' FROM user_roles
WHERE role_key IN ('AUTHOR', 'CONTEST_ADMIN', 'PLATFORM_ADMIN')
ON CONFLICT DO NOTHING;

INSERT INTO user_roles(user_id, role_key)
SELECT u.id, 'USER' FROM users u
WHERE NOT EXISTS (SELECT 1 FROM user_roles r WHERE r.user_id = u.id AND r.role_key = 'ADMIN')
ON CONFLICT DO NOTHING;

DELETE FROM user_roles WHERE role_key IN ('PARTICIPANT', 'AUTHOR', 'CONTEST_ADMIN', 'PLATFORM_ADMIN');
DELETE FROM roles WHERE role_key IN ('PARTICIPANT', 'AUTHOR', 'CONTEST_ADMIN', 'PLATFORM_ADMIN');
