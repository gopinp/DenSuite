# Den Suite

Den Suite is a connected workspace for dental practices. The portal brings these products together:

- **Den Staff** — employee profiles and holiday requests.
- **Den Scribe** — draft clinical notes from appointment recordings for the dentist to review and approve. See [DEN_SCRIBE_ARCHITECTURE.md](DEN_SCRIBE_ARCHITECTURE.md).
- **Den Stock** — practice consumables and stock management.
- **Den Rota** — weekly nurse and reception rotas.
- **Den OS** — the main dental practice and clinical software.

## Monorepo layout

```text
src/                    React web portal (Next.js)
apps/mobile/            React Native mobile app (Expo)
services/
  dentstaff/            Quarkus employee and leave service
  dentstock/            Quarkus stock service
  dentrota/             Quarkus rota service
  dentos/               Quarkus dental practice service
  denscribe/            Quarkus clinical note service (Den Scribe)
infra/postgres/         Local database initialisation
compose.yaml            Local PostgreSQL and service stack
```

Each backend service owns a separate PostgreSQL database. Den Staff currently hosts the authenticated staff, leave, overtime, practice and rota APIs; the other product services remain prototypes.

## Shared rota and leave APIs

The web portal and future mobile clients can call Den Staff with a Keycloak bearer token. Rota
managers (practice owners, assigned managers and head nurses) can request
`POST /api/v1/rotas/{monday}/suggestions?practiceId={id}` with `{}` for a preview using the
practice's opening days, all dentists and two reception colleagues per day. The response has
`plan` and `warnings`; it does not save or publish the rota. To specify coverage, provide
`{"days":[{"date":"YYYY-MM-DD","dentistIds":["uuid"],"receptionRequired":1}]}` for every
configured working day. Use `GET /api/v1/rotas/{monday}` and `PUT /api/v1/rotas/{monday}`
to view and save/publish the plan with its revision. Assignments use approved leave and agreed
part-time days; the head nurse is left for a manager to assign.

Owners and practice managers configure working days, opening and closing times, and optional
lunch boundaries together in practice settings. For a day with lunch boundaries, opening is
the AM start and closing is the PM end. Copying times copies all four fields. The combined
`GET`/`PUT /api/v1/practice-schedules/{practiceId}` API returns `days` and `periods`; submitting
both arrays replaces them atomically. A working day without a period remains a full-day-only
day. Legacy schedule clients omitting `periods` retain their existing settings, and the
separate `GET`/`PUT /api/v1/rota-periods/{practiceId}` remains available with
`{"days":[{"dayOfWeek":1,"amStart":"08:30","amEnd":"12:30","pmStart":"13:00","pmEnd":"17:30"}]}`.
The times must fit within opening hours without overlapping; gaps and overnight opening are
supported. Days without valid times cannot use half-day assignments or leave. The combined
save validates the new schedule and periods together; the legacy schedule-only save rejects
opening-hour changes that invalidate saved periods.
Colleagues in the practice can read the settings; only the owner and practice manager can edit.
The gap between AM end and PM start is the configurable lunch break for that day; it may be
30 minutes, one hour, another duration, or zero.

Each rota assignment accepts `period` as `FULL_DAY`, `AM`, or `PM`; an omitted period is
full-day for compatibility. Separate AM and PM assignments may be made for the same colleague.
Coverage and approved leave conflicts are checked for each period, while suggestions remain
full-day and exclude anyone with any approved leave that day. Saved half-day assignments
snapshot the configured times so published rotas flag later time changes.

`POST /api/v1/leave` accepts `dayPeriod` (`FULL_DAY`, `AM`, or `PM`, default `FULL_DAY`).
Half-day requests must be for one date and the service computes and stores their hours using
the configured period, rounded to two decimal hours. Existing leave remains full-day and stored
hours are not recalculated when settings change. Full-day requests retain their supplied hours.

`GET /api/v1/leave/me` returns personal leave and overtime balances.
`GET /api/v1/leave/balances?practiceId={id}` returns current-year colleague balances for
owners and practice managers. These values include approved bookings and use the same
cross-year handling as the portal.

## Run the web portal

Requirements: Node.js LTS and npm.

```sh
npm install
npm run dev
```

Open [http://localhost:3000](http://localhost:3000). Open `Den Suite.code-workspace` in VS Code
to use the renamed project workspace and window title.
Run `npm run lint` to check the web and mobile source with Biome.

## Run the mobile app

Requirements: Node.js LTS and Expo Go or an iOS/Android simulator.

```sh
cd apps/mobile
npm install
npm start
```

Scan the QR code with Expo Go, or use the Expo CLI to launch an emulator.
Run `npm run typecheck` in `apps/mobile` to check the native app TypeScript.

## Run the backend services and PostgreSQL

Requirements: Docker Desktop with Compose.

Copy `.env.example` to `.env` and set unique local values for the Keycloak administrator
password, PostgreSQL password, and employer registration code before starting the stack. Do not
commit `.env`.

```sh
docker compose up --build
```

Den Staff is exposed on port 8085 by default (to avoid Expo Metro's usual 8081 port); Den Stock,
Den Roaster, and Den OS use ports 8082–8084, and Den Scribe uses 8086. Den Scribe runs offline with
sample data until you set its providers and `DENSCRIBE_AUDIO_KEY` (see `.env.example`).
Keycloak is available at [http://localhost:8180](http://localhost:8180); the browser uses its
hosted sign-in page and redirects authenticated users to `/workspace`. The Den Staff registration
API creates the identity in Keycloak and stores its practice-scoped profile in PostgreSQL.
The hosted sign-in page uses the Den Suite theme and displays username and password together, with
a registration link back to the Den Suite account-creation flow.

`CODE_ENCRYPTION_KEY` (in `.env`) encrypts registration codes at rest so Den Suite admins can view,
reset and resend them from `/admin`, and edit a group's license (single/multiple practices). Keep
the key stable: if it is lost, previously issued codes can no longer be displayed. Practice owners
create manager codes; practice managers create codes only for Dentists, Dental nurses and Dental
receptionists in their own practice. Colleagues enter their first and last name when registering,
and the workspace greeting uses their first name.

`EMPLOYER_JOIN_CODE` is a one-use bootstrap code for the first employer account. After an initial
account has been created, assign it the `DENTSUITE_ADMIN` realm role in the Den Suite Keycloak
realm: open the Keycloak Admin Console, select the `dentsuite` realm, open the user, choose
**Role mapping** → **Assign role**, and assign `DENTSUITE_ADMIN`. Then sign out and back in.
Den Suite administrators can open
[http://localhost:3000/admin/employers](http://localhost:3000/admin/employers) to issue employer
invitations with the practice/group name, single- or multiple-practice setup, employer email, and
an expiry from 1 to 30 days. The code is sent to that email, bound to the invited details, stored
only as a SHA-256 hash, and can be revoked before redemption. Den Admin can edit an active,
unused invitation; saving revokes the old code and issues a replacement with the updated details.
The replacement code is emailed and shown once in the invitation history during the current page
session. Existing codes cannot be recovered. The invite list records issuer, creation, redemption,
and revocation details.
After sign-in, administrators land on [http://localhost:3000/admin](http://localhost:3000/admin),
which lists registered practice groups, employer profile status, linked practice locations, and
account counts.

Local Compose sends mail to Mailpit; inspect messages at
[http://localhost:8025](http://localhost:8025). Configure `SMTP_HOST`, `SMTP_PORT`, `SMTP_USERNAME`,
`SMTP_PASSWORD`, `SMTP_START_TLS`, `SMTP_SSL`, `EMAIL_FROM`, and `DENTSUITE_PUBLIC_WEB_URL` for the
deployment's SMTP provider and public website URL. If email delivery fails, the newly created code
is disabled and the API reports the failure. If replacement delivery fails, the replacement code is
disabled; the previous code remains revoked, so Den Admin must issue a new invitation.

Owner registration requires only account details and the one-use Den Admin invitation code. The
code binds the owner to the invited email and sets the practice license; no practice name, address,
or single/multiple choice is collected during registration. After signing in, owners register
their first location at `/hr/practices`. A single-practice license allows one location; multiple
licenses allow additional locations. Den Admin can approve a license upgrade from the
administrator practice dashboard. Owners can then create email-bound, one-use manager codes for
locations. Owners and practice managers can create employee codes at `/hr/employees`; manager
registration codes assign the `PRACTICE_MANAGER` role automatically and verify the invited email.
Employee and manager codes expire after seven days, are shown only once, and are stored only as
SHA-256 hashes. Owners can edit an existing location's details from `/hr/practices`, including
locations created before address details were collected.

The web form requires an email address for password recovery. Configure SMTP in Keycloak separately
before expecting the hosted reset-password flow to deliver email.

The registration service currently uses the Keycloak bootstrap administrator credentials to
provision users, so this setup is for local development only. A deployment must use a
least-privilege Keycloak service account, HTTPS, managed secrets, rate limiting, email verification,
and a reviewed account recovery policy before accepting real users.

The staff schema is migrated automatically by Flyway when Den Staff starts. PostgreSQL's
`init.sql` database creation script runs only when its data volume is first initialized. If an
older local volume exists, create the `dentsuite_keycloak` database in PostgreSQL before starting
Keycloak.

The services' info endpoints are:

```text
http://localhost:8085/api/v1/info
http://localhost:8082/api/v1/info
http://localhost:8083/api/v1/info
http://localhost:8084/api/v1/info
```

Quarkus health checks are available at `/q/health`. PostgreSQL is exposed on host port 5433 by default to avoid colliding with a local PostgreSQL installation; change `POSTGRES_HOST_PORT` if needed. Set `POSTGRES_PASSWORD` in a root `.env` file before using this stack beyond local development.

## Current scope

Web sign-in and account registration use Keycloak; Den Staff stores employer, employee, practice,
and invitation records in PostgreSQL. Mobile sign-in and registration are not connected yet. The
other Quarkus services and most dashboard data remain prototypes. Before using real employee,
patient, or clinical data, add audit trails, data retention controls, backups, and a security/privacy
review appropriate to UK health data.
