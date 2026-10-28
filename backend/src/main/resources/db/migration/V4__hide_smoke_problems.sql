-- Local smoke tests create disposable problems; keep them out of the public catalog.
UPDATE problems SET status='DISABLED' WHERE slug LIKE 'smoke-%' AND status='PUBLISHED';
