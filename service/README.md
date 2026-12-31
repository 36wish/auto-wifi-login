# Reports service

Receives cleaned failed-login reports from the app and keeps them in Neon Postgres. Runs on Vercel.

| Address | What it does |
| --- | --- |
| `POST /api/report` | The app sends a report here (JSON, at most 60 KB). |
| `/delete` | Switched off for now (see `api/delete.js`). Was: anyone with a report's code deletes it. |
| `/admin` | The list of failed logins, protected by `ADMIN_PASSWORD`. Mark a portal fixed, open a GitHub issue by hand. |
| `/api/cleanup` | Daily job (Vercel cron): deletes reports older than 90 days and the hourly rate counters. |

Rules: a report identical to one already kept is only counted; at most 3 are kept per portal per
day and 200 per day in all; one address may send 10 an hour. The address itself is never stored: a hash of it
with a secret salt and the date is kept for at most a day to do that counting, then the daily job
deletes it. The reports page allows 10 wrong passwords per address an hour. Marking a portal fixed in a version deletes its reports, and later reports from older app
versions are only counted.

## Set up once

1. Create a Vercel account (Hobby is free for personal, non-commercial use).
2. In Vercel, Marketplace > Neon > Install, and create a database (it adds `DATABASE_URL`).
3. Add New > Project > import this repository, with Root Directory set to `service`. Connect the
   Neon database to the project.
4. Settings > Environment Variables: `ADMIN_PASSWORD` (12+ characters), `CRON_SECRET` (any long
   random text), then redeploy.
5. Firewall > Rules: rate limit `/api/report` to 5 requests per 10 minutes per IP, action Deny.
6. Put the project's address in `app/src/main/res/values/strings.xml` as `report_service_url`.

Tables are created on the first request.

## Tests

`npm install && npm test` (an in-memory database stands in for Neon).
