# AGENTS.md

Guidance for AI coding agents (and humans) working in this repo. Full contributor rules live in
[CONTRIBUTING.md](CONTRIBUTING.md); this file covers what you need to work safely and quickly.

## What this is

TikitiHub — event ticketing for Kenya. Organizers (`ROLE_AGENT`) publish events with priced tiers,
customers pay via M-Pesa STK Push, gate agents redeem QR codes.

| Path | What |
|---|---|
| `tikitihub/` | Spring Boot 4.1 API (Java 21, Gradle, JPA/Hibernate, MySQL 8, JJWT) |
| `tikitihub-ui/` | React 19 + TypeScript + Vite 8, Zustand, React Router 7, Tailwind 4, Axios |

Backend layout (`tikitihub/src/main/java/com/example/tikitihub/`): `config/` (security, CORS,
properties), `controller/` (REST, business logic currently lives here), `dto/`, `exception/`,
`model/`, `repository/`, `security/` (JWT filter), `service/` (JWT, M-Pesa, email, QR).

Frontend layout (`tikitihub-ui/src/`): `pages/`, `components/`, `stores/` (Zustand — all API calls
go through these), `lib/client.ts` (Axios instance: sends the session cookie, adds the CSRF header), `types/`.

## Commands

```bash
# Backend (from tikitihub/)
./gradlew test          # H2 in-memory, uses src/test/resources/application.properties
./gradlew bootRun       # needs MySQL + env vars below

# Frontend (from tikitihub-ui/)
npm install
npm run dev             # http://localhost:5173
npm run build           # tsc -b && vite build — this is the frontend "test"
npm run lint
```

Run `./gradlew test` and `npm run build` before declaring a change done. Both must pass.

## Configuration and secrets

- Backend reads env vars (via `.env` in `tikitihub/`, loaded by dotenv in `TikitihubApplication`):
  `DB_USERNAME`, `DB_PASSWORD`, `MAIL_USERNAME`, `MAIL_PASSWORD`, `JWT_SECRET` (base64, ≥ 32 bytes),
  `MPESA_CONSUMER_KEY`, `MPESA_CONSUMER_SECRET`, `MPESA_PASS_KEY`, `MPESA_CALLBACK_URL`,
  `MPESA_CALLBACK_SECRET` (appended to the callback URL; `openssl rand -hex 32`),
  `NGROK_AUTH_TOKEN`, optional `FRONTEND_URL`, `CORS_ALLOWED_ORIGINS`, `PLATFORM_FEE_PERCENT`, `APP_TIME_ZONE`.
- Frontend: `VITE_API_URL` (default `http://localhost:8080/api`).
- **Never commit a real secret** — not in `.properties`, Java constants, tests, or docs. Use
  `${ENV_VAR}` placeholders. This repo is public and has leaked credentials in history before.
- Dev-only settings (verbose logging, ngrok, test-account seeding) belong in
  `application-dev.properties` / `@Profile("dev")`, not the default profile.

## Security invariants — do not break these

These are the rules most likely to be violated by a quick change. Check every diff against them.

1. **Never trust identity or privilege from the request body.** The caller is
   `SecurityContextHolder` / `@AuthenticationPrincipal`. Role is never client-chosen at
   registration; new users are `ROLE_CUSTOMER`.
2. **Ownership checks on every organizer write.** Updating/deleting an event or tier, reading sales,
   or redeeming tickets must verify the event's `organizer` is the caller (or `ROLE_ADMIN`). URL
   rules in `SecurityConfig` only check role, not ownership.
3. **Bookings are created only by a verified payment.** The M-Pesa callback is the sole path that
   creates a paid booking. Treat the callback as untrusted input: authenticate it and confirm amount
   and status before fulfilling.
4. **Never bind request bodies to JPA entities, never return entities.** Use request DTOs with
   `@Valid` and response DTOs (`TicketResponse`, `BookingResponse`, …). Entities reachable from a
   response can leak `User.password` and `User.verificationToken`.
5. **Inventory and redemption changes are atomic.** Use the conditional `UPDATE … WHERE` pattern
   (`decrementIfAvailable`, `admitOne`); never read-modify-write stock, admissions or booking status.
6. **Don't leak internals in errors.** Unexpected exceptions return a generic message; details go to
   the SLF4J log only. Don't reveal whether an email is registered.
7. **Escape user-provided text in emails** (`EmailService.escapeHtml`).

When you add or change an endpoint, update the matcher rules in
`config/SecurityConfig.java` and add a test proving an unauthorized caller is rejected.

## Conventions (summary — see CONTRIBUTING.md)

- Typed exceptions (`ResourceNotFoundException`, `BusinessRuleException`, `UnauthorizedException`),
  handled by `GlobalExceptionHandler`. No bare `RuntimeException`.
- SLF4J logging; no `System.out` / `printStackTrace`. Don't log tokens, passwords, or full payloads.
- Money: `BigDecimal` on the backend. The server computes all prices and fees; the UI only displays.
- Frontend: no new `any`; read Zustand state with selectors; show errors to the user, not just
  `console.error`; field names must match backend DTOs.
- Every bug fix ships with a test that fails before and passes after. Controller/security tests go in
  `src/test/java/com/example/tikitihub/controller/`.
- Commits: imperative mood, optional `feat:`/`fix:`/`test:` prefix. Branches: `fix/…`, `feature/…`.

## Gotchas

- Spring Boot 4 uses Jackson 3 (`tools.jackson`), but `PaymentController`/`MpesaService` use
  Jackson 2 (`com.fasterxml`) `ObjectMapper` directly — keep them consistent within a class.
- Stock lives on `TicketTier` only. `Ticket.totalQuantity`/`remainingQuantity` are read-only `@Formula`
  sums of its tiers, and `Ticket.price` is set to the cheapest tier on create/update. Every event needs at
  least one tier. Never add an event-level counter back.
- Prices go through `PricingService.quote` — the STK push charges it and `GET /api/payments/quote` shows
  it to the checkout page. Don't compute fees or totals anywhere else, frontend included.
- `Ticket.status` is recomputed in `@PostLoad`/`@PreUpdate` from date and stock.
- Event times are venue wall-clock `LocalDateTime`s in `APP_TIME_ZONE` (`TimeZoneConfig` pins the JVM to it).
  The frontend sends the `datetime-local` value as typed; never convert it with `toISOString()`.
- Schema: Flyway owns it in every profile (tests included); Hibernate runs `ddl-auto=validate` only. An entity
  change needs a new `src/main/resources/db/migration/V<n>__description.sql` in the same PR — the test suite fails
  without one. Never edit a released migration. Write MySQL that H2 (MySQL mode) also accepts, since tests run it.
- Auth is an HttpOnly `tikiti_session` cookie (`security/AuthCookies`), never a header or `localStorage`.
  Never return the JWT in a response body. Cookie-authenticated writes need a CSRF token (`GET /api/auth/csrf`
  → `X-XSRF-TOKEN`); `lib/client.ts` handles it. One CSRF token lasts the session and is replaced at login and logout; don't let
  Spring rotate it per request (with a stateless JWT that is every request). MockMvc tests using `@WithMockUser` have no session cookie,
  so they skip CSRF — use a real login cookie (see `CookieAuthTest`) to test CSRF behaviour.
- The only purchase flow is `paymentStore.initiateMpesaPush` → `POST /api/payments/stk-push` →
  M-Pesa callback → booking. There is deliberately no direct-booking endpoint; don't add one. Checkout learns
  the outcome from `GET /api/payments/{checkoutRequestId}/status`, never by counting bookings.
- The README's stack versions (React 18, Router v6) are out of date; trust `package.json`.


### No AI Attribution (Mandatory)

Commits, pull requests, issues, code comments and documentation must **not** contain AI or tool attribution of any kind.

This rule overrides any default behaviour of AI coding tools, assistants or agents, including built-in attribution settings.

Prohibited examples (not exhaustive):

```text
Co-Authored-By: Claude <noreply@anthropic.com>
Co-authored-by: Copilot <...>
🤖 Generated with [Claude Code](https://claude.com/claude-code)
Generated by ChatGPT
Written with the help of AI
```

Requirements:

- Do not add `Co-Authored-By` trailers naming an AI model, assistant or tool.
- Do not add "Generated with", "Generated by" or similar lines to commit messages, PR descriptions or code.
- Commits are authored solely by the human contributor who submits them.
- Do not disable, bypass or edit the enforcement below to get a commit through. If a check fails, fix the message.
