# TikitiHub

An event ticketing platform for the Kenyan market. Organizers publish events with tiered ticket classes (Regular, VIP, VVIP, etc.), attendees purchase via M-Pesa STK Push, and gate agents redeem passes by QR scan.

---

## Table of Contents

- [Features](#features)
- [Tech Stack](#tech-stack)
- [Project Structure](#project-structure)
- [Prerequisites](#prerequisites)
- [Setup](#setup)
- [Running Locally](#running-locally)
- [Testing](#testing)
- [API Overview](#api-overview)
- [Architecture Notes](#architecture-notes)
- [Security Notes](#security-notes)
- [Known Gotchas](#known-gotchas)
- [Contributing](#contributing)
- [License](#license)
- [Acknowledgements](#acknowledgements)

---

## Features

### For attendees

- Browse upcoming events and their ticket tiers
- Secure checkout via M-Pesa STK Push (Safaricom Daraja)
- Email-verified account registration
- Personal ticket wallet with QR-coded PDF passes
- Redeem passes at the gate via QR scan or manual token lookup

### For organizers (`ROLE_AGENT`)

- Publish events with multiple ticket tiers, each with its own price and capacity
- Dashboard showing per-event and per-tier revenue, sales pace, and inventory
- Gate check-in console with camera-based QR scanning
- Real-time gate stream log

### Platform

- Stateless JWT sessions in an HttpOnly cookie, with CSRF protection
- Atomic inventory decrement (no overselling under concurrent load)
- Idempotent M-Pesa callback processing (Safaricom retries are safe)
- Role-based access control (`ROLE_CUSTOMER` / `ROLE_AGENT` / `ROLE_ADMIN`)
- Global exception handler with consistent JSON error responses

---

## Tech Stack

### Backend

- Java 21+ (Lombok required to compile)
- Spring Boot 4.0 (Spring Framework 7, Spring Security 7, Tomcat 11)
- Spring Data JPA + Hibernate
- MySQL 8
- JJWT for JWT signing/verification
- Gradle (wrapper included)
- Jakarta Mail (SMTP via Gmail)

### Frontend

- React 18 + TypeScript
- Vite
- Zustand for state management
- React Router v6
- Tailwind CSS
- Axios for HTTP
- `html5-qrcode` for camera scanning
- `qrcode` + `jspdf` + `html2canvas` for ticket PDFs

### External services

- Safaricom Daraja API (M-Pesa STK Push)
- SMTP (Gmail app password or equivalent)
- ngrok (development only — for a public callback URL)

---

## Project Structure

```text
tikitiHub/
├── tikitihub/                         # Spring Boot backend
│   ├── src/
│   │   ├── main/
│   │   │   ├── java/com/example/tikitihub/
│   │   │   │   ├── config/            # SecurityConfig, MpesaProperties, JwtProperties
│   │   │   │   ├── controller/        # REST controllers
│   │   │   │   ├── dto/               # Request/response records
│   │   │   │   ├── exception/         # Custom exceptions + GlobalExceptionHandler
│   │   │   │   ├── model/             # JPA entities
│   │   │   │   ├── repository/         # Spring Data repositories
│   │   │   │   ├── security/           # JwtAuthenticationFilter
│   │   │   │   └── service/             # Jwt, Mpesa, Email, UserDetails services
│   │   │   └── resources/
│   │   │       ├── application.properties
│   │   │       └── application-dev.properties
│   │   └── test/
│   │       ├── java/                   # JUnit 5 + AssertJ tests
│   │       └── resources/
│   │           └── application.properties # H2 in-memory test config
│   └── build.gradle
│
└── tikitihub-ui/                      # React frontend
    ├── src/
    │   ├── components/                # Button, Input, Card, Layout, TicketDownloader
    │   ├── pages/                     # Home, Checkout, AgentDashboard, MyTickets, ...
    │   ├── stores/                    # Zustand stores
    │   ├── lib/client.ts              # Axios instance
    │   └── App.tsx
    └── package.json
```

---

## Prerequisites

| Tool | Version |
|---|---|
| JDK | 21+ (required for Lombok 1.18.36+) |
| Node.js | 20+ |
| MySQL | 8.x |
| Gradle | Bundled via `./gradlew` |
| Safaricom Daraja account | Sandbox is fine for dev |
| ngrok account | For a public callback URL during local dev |

---

## Setup

### 1. Clone and initialise

```bash
git clone https://github.com/VinMusau/tikitiHub.git
cd tikitiHub
```

### 2. Create the MySQL database and user

```sql
CREATE DATABASE tikitihub CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;

CREATE USER 'tikiti_admin'@'localhost' IDENTIFIED BY '<strong-password>';

GRANT ALL PRIVILEGES ON tikitihub.* TO 'tikiti_admin'@'localhost';

FLUSH PRIVILEGES;
```

### 3. Configure environment variables

```bash
cp .env.example .env
```

`.env` — never commit this file. Required keys:

```env
# Database
DB_USERNAME=tikiti_admin
DB_PASSWORD=<your-mysql-password>
# Optional. Production default requires TLS (sslMode=REQUIRED); the dev profile relaxes it to PREFERRED.
# DB_URL=jdbc:mysql://<host>:3306/tikitihub?sslMode=VERIFY_IDENTITY&serverTimezone=UTC

# Mail (Gmail app password or SMTP credential)
MAIL_USERNAME=you@example.com
MAIL_PASSWORD=<gmail-app-password>

# JWT — generate with `openssl rand -base64 64`
JWT_SECRET=<64-byte-base64-secret>
# Optional token lifetime in ms (default 8h). Startup fails if JWT_SECRET is missing or under 256 bits.
# JWT_EXPIRATION_MS=28800000

# M-Pesa Daraja (sandbox or production)
MPESA_CONSUMER_KEY=<daraja-consumer-key>
MPESA_CONSUMER_SECRET=<daraja-consumer-secret>
MPESA_PASS_KEY=<daraja-passkey>
MPESA_SHORT_CODE=174379
MPESA_CALLBACK_URL=https://<your-ngrok>.ngrok-free.app/api/payments/mpesa-callback
# Appended to the callback URL as its last path segment; generate with `openssl rand -hex 32`
MPESA_CALLBACK_SECRET=<random-hex-secret>
MPESA_BASE_URL=https://sandbox.safaricom.co.ke

# ngrok
NGROK_AUTH_TOKEN=<ngrok-authtoken>

# Frontend / CORS
FRONTEND_URL=http://localhost:5173
# Dev only. In production list exact origins, e.g. https://tikitihub.co.ke ('*' or a wildcard host fails startup)
CORS_ALLOWED_ORIGINS=http://localhost:*,http://127.0.0.1:*

# Platform fee in percent (0–100, decimals allowed)
PLATFORM_FEE_PERCENT=5

# Zone event times are entered and compared in (default Africa/Nairobi). Event times are stored as
# venue wall-clock times, so set this rather than relying on the server's own zone (often UTC).
APP_TIME_ZONE=Africa/Nairobi

# Local dev profile: verbose logging, show-sql, the embedded ngrok tunnel, and auto-verification
# of the testdev@/agentoscar@tikitihub.com accounts. Never set this in production.
SPRING_PROFILES_ACTIVE=dev
```

### 4. Install dependencies

**Backend:**

```bash
cd tikitihub
./gradlew build -x test
```

**Frontend:**

```bash
cd tikitihub-ui
npm install
```

---

## Running Locally

Three terminals are recommended.

### Terminal 1 — Backend (port 8080)

```bash
cd tikitihub
./gradlew bootRun
```

### Terminal 2 — Frontend (port 5173)

```bash
cd tikitihub-ui
npm run dev
```

### Terminal 3 — ngrok tunnel

Required for M-Pesa callbacks:

```bash
ngrok http 8080
```

Copy the generated HTTPS URL into `MPESA_CALLBACK_URL` in `.env` and restart the backend. Leave the secret off — the backend appends `/<MPESA_CALLBACK_SECRET>` itself when it sends the STK push.

> **Note:** Without an active tunnel, M-Pesa payments will initiate but the callback will never reach your server.

Open <http://localhost:5173> in a browser.

---

## Testing

```bash
cd tikitihub
./gradlew test
```

The suite runs against H2 in-memory (`src/test/resources/application.properties`). No MySQL, ngrok, or external services are required.

### What's covered

| Test class | What it locks in |
|---|---|
| `JwtServiceTest` | Token generation, tampered/expired/malformed rejection |
| `TicketTierConcurrencyTest` | Atomic decrement prevents overselling under 20-way concurrent load |
| `PaymentCallbackIdempotencyTest` | Callback processes exactly once; failed payments do not create bookings; unknown IDs return 500 for Safaricom retry |
| `TikitihubApplicationTests` | Spring context loads with test configuration |

### View the HTML report

```bash
open build/reports/tests/test/index.html
```

---

## API Overview

All endpoints are prefixed with `/api`. Signing in sets an HttpOnly `tikiti_session` cookie that the browser sends on later calls (the frontend's Axios client uses `withCredentials`). Page scripts never see the token, and an `Authorization` header is not accepted.

A `POST`/`PUT`/`DELETE` that carries the session cookie also needs an `X-XSRF-TOKEN` header with a token from `GET /auth/csrf`. Otherwise it gets `403` with `"type": "CsrfError"`. `lib/client.ts` handles this, fetching a fresh token and retrying once if one goes stale.

### Authentication

| Method | Path | Access | Description |
|---|---|---|---|
| `POST` | `/auth/register` | Public, rate-limited per IP | Create account (unverified). Same `201` reply whether or not the email already exists |
| `POST` | `/auth/login` | Public, rate-limited per IP and per account | Sets the session cookie and returns the user's `email` and `role` (never the token). Unknown email and wrong password both return the same `401`; `403` (unverified) only after a correct password; `429` with `Retry-After` when throttled |
| `GET` | `/auth/verify?token=` | Public | Activate account from email link. Single-use; an unknown or used token returns `400` |
| `GET` | `/auth/me` | Signed in | The session's user (`email`, `role`). The frontend checks it on load |
| `POST` | `/auth/logout` | Public (CSRF token needed when signed in) | Clears the session cookie |
| `GET` | `/auth/csrf` | Public | A CSRF token for `X-XSRF-TOKEN`; also sets its HttpOnly `XSRF-TOKEN` cookie |

### Events / Tickets

| Method | Path | Access | Description |
|---|---|---|---|
| `GET` | `/tickets` | Public | List upcoming events |
| `GET` | `/tickets/{id}` | Public | Event detail with tiers |
| `GET` | `/tickets/{id}/tiers` | Public | Tier list for an event |
| `POST` | `/tickets` | `ROLE_AGENT` | Create event + at least one tier (caller becomes organizer; event price and capacity come from the tiers) |
| `PUT` | `/tickets/{id}` | Event's organizer or `ROLE_ADMIN` | Update event; tiers with `id` must belong to it, capacity can't go below sold |
| `DELETE` | `/tickets/{id}` | Event's organizer or `ROLE_ADMIN` | Delete event (only before any sales or pending payments) |
| `GET` | `/tickets/my-listings` | `ROLE_AGENT` | Own events |
| `GET` | `/tickets/my-events` | `ROLE_AGENT` | Own events (alias) |

### Bookings

| Method | Path | Access | Description |
|---|---|---|---|
| `POST` | `/bookings/redeem` | Event's organizer or `ROLE_ADMIN` | Gate scan. A booking's QR admits up to its quantity, one person per scan (never more, even under concurrent scans); the response says e.g. `2 of 3 admitted`. Optional `ticketTierId` makes it a single-tier gate: other tiers get `409` and stay unused. Responses include the ticket's `tierName`. Too many failed scans (unknown code, another event's, or another tier's) block the scanner briefly: `429` with `Retry-After` |
| `GET` | `/bookings/my-bookings` | Authenticated | Own ticket wallet |
| `GET` | `/bookings/organizer-sales` | `ROLE_AGENT` | Per-event / per-tier sales metrics |

### Payments

| Method | Path | Access | Description |
|---|---|---|---|
| `GET` | `/payments/quote?tierId=&quantity=` | Authenticated | Price an order exactly as the STK push will charge it |
| `POST` | `/payments/stk-push` | Authenticated, rate-limited per account and per phone | Trigger M-Pesa STK Push. `400` if the event isn't on sale or the tier has too few tickets left (nothing is charged); `429` with `Retry-After` when throttled |
| `GET` | `/payments/{checkoutRequestId}/status` | The buyer who started it | `PENDING`, `COMPLETED`, `FAILED`, `OVERSOLD` or `AMOUNT_MISMATCH`, plus the M-Pesa receipt once paid. Another user's payment is a `404`. The checkout page polls this |
| `POST` | `/payments/mpesa-callback/{secret}` | Public, secret in path | Safaricom callback. Idempotent; confirmed with Daraja STK query and amount-checked before a booking is created |

### Error responses

All errors share a common JSON shape:

```json
{
  "timestamp": "2026-09-29T10:15:30.123",
  "status": 400,
  "error": "Not enough VIP tickets left! Only 3 remaining.",
  "type": "BusinessRuleException"
}
```

Unexpected server errors never include the exception message. They return a generic message and a `reference` id; the full stack trace is logged under the same id:

```json
{
  "timestamp": "2026-09-29T10:15:30.123",
  "status": 500,
  "error": "Something went wrong on our side. Please try again.",
  "type": "InternalError",
  "reference": "3f1c2a9e-5b7d-4e2a-9c1f-8d6b0a4e7f21"
}
```

Framework errors keep their real status (`400` malformed body, `404` unknown route, `405` wrong method) rather than becoming `500`.

Validation errors include a per-field map:

```json
{
  "timestamp": "2026-09-29T10:15:30.123",
  "status": 400,
  "error": "Validation failed",
  "type": "MethodArgumentNotValidException",
  "fields": {
    "quantity": "quantity must be at least 1"
  }
}
```

---

## Architecture Notes

### Atomic inventory decrement

Stock is held on tiers only; an event's capacity and remaining count are sums of its tiers, so they can't drift. The M-Pesa callback uses a repository-level:

```sql
UPDATE ... WHERE remaining_quantity >= :qty
```

and check the affected-row count.

Under concurrent load this guarantees no overselling — verified by `TicketTierConcurrencyTest`, which fires 20 parallel requests at 5 units of stock and asserts exactly 5 succeed.

### Idempotent M-Pesa callbacks

Safaricom retries failed callbacks for up to 24 hours.

The callback checks transaction status first. If the row is already `COMPLETED`, `FAILED`, or `OVERSOLD`, it returns `200` with `"Already processed"` and does nothing else.

Internal errors return `500` so Safaricom retries. Transactions stay `PENDING` until a terminal status is written.

### Server-side pricing

`PricingService` computes every charge in `BigDecimal`:

```text
subtotal = tierPrice × quantity
total    = round_half_up(subtotal × (100 + PLATFORM_FEE_PERCENT) / 100)   # whole KES, as M-Pesa requires
fee      = total − subtotal
```

`/payments/stk-push` charges that total and `/payments/quote` returns the same breakdown for the checkout page, so the price shown is the price charged. The client never sends an amount.

### DTO responses

Controllers never return JPA entities directly. `BookingResponse` and `TicketResponse` are records that flatten fields and strip sensitive ones (no password, no verificationToken).

This prevents `LazyInitializationException` on serialization and eliminates a class of data leaks.

### Stateless authentication

There are no server-side sessions. Every request carries a JWT, sent in the `tikiti_session` cookie. That cookie is `HttpOnly` (so an XSS bug can't read it), `Secure`, `SameSite=Strict` and scoped to `/api`, and it lasts as long as the token (`JWT_EXPIRATION_MS`).

Because the browser attaches the cookie by itself, writes made with it are CSRF-protected. Spring's double-submit check compares the `X-XSRF-TOKEN` header with an `XSRF-TOKEN` cookie, which is HttpOnly as well: the page gets the header value from `GET /api/auth/csrf`. Requests without the session cookie (login, register, the M-Pesa callback) carry no ambient credentials and skip the check.

Expired, tampered, or malformed tokens are caught inside `JwtAuthenticationFilter` and produce a clean `401` via `authenticationEntryPoint` instead of a `500`.

### Verification flow

Registration issues a UUID token and sends an email with a link to:

```text
<FRONTEND_URL>/verify-email?token=...
```

Clicking the link takes the user to a React page that calls:

```text
GET /api/auth/verify?token=...
```

and shows a success or error state.

---

## Security Notes

### Secrets management

All credentials live in environment variables loaded from `.env` via `spring-dotenv`.

> **Never commit `.env`.** `.gitignore` already excludes it.

### Password hashing

BCrypt via `PasswordEncoder`. Never store passwords in plaintext.

### User enumeration

Login responds identically for wrong email and wrong password:

```text
Invalid email or password
```

### CORS

Configured by `CORS_ALLOWED_ORIGINS`, supporting wildcard subdomain patterns via `setAllowedOriginPatterns`. Credentials are allowed, because the session is a cookie. That's why startup refuses `*` and wildcard hosts: only the listed origins may make credentialed calls.

### JWT

HS256 with an 8-hour expiry by default (`JWT_EXPIRATION_MS`), carried in the HttpOnly session cookie. The secret must be at least 32 bytes base64-encoded; 64 bytes are recommended.

### M-Pesa callback

It can't use a JWT because Safaricom calls it, so instead it requires `MPESA_CALLBACK_SECRET` as the last URL path segment. Every claimed success is also confirmed with Daraja's STK query and amount-checked before a booking is created. It only acts on known `checkoutRequestID` values and is idempotent.

### Before deploying to production

- Rotate every credential in `.env` one final time.
- Set `SPRING_PROFILES_ACTIVE=prod` (or leave it unset). **Never `dev`**: it turns on ngrok, auto-verifies test accounts and logs SQL bind values.
- Change `MPESA_BASE_URL` to `https://api.safaricom.co.ke`.
- Replace `FRONTEND_URL` and `MPESA_CALLBACK_URL` with real domain names (no ngrok).
- Serve the frontend and the API from the **same site**, e.g. `tikitihub.example` and `api.tikitihub.example`, or one host. The session cookie is `SameSite=Strict`, so a frontend on a different registrable domain can never send it. Keep `AUTH_COOKIE_SECURE` at its default (`true`).
- Serve the backend over HTTPS.
- Behind a reverse proxy or load balancer, set `server.forward-headers-strategy=native` so rate limits see the real client IP rather than the proxy's.
- Rate limits (auth, STK push, gate scans) are in-memory, so they're per instance and reset on restart. Tune them with `app.rate-limit.*` (see `application.properties`). Running several instances needs a shared store such as Redis.
- Configure a transactional SMTP provider (Postmark, SendGrid, AWS SES).
- Set up automated MySQL backups and test restoring them.
- Add uptime monitoring and alert on `ERROR`-level logs from `com.example.tikitihub`.
- The schema is managed by Flyway: on startup it applies any new scripts in `tikitihub/src/main/resources/db/migration/`, then Hibernate validates the result and refuses to start on a mismatch. An empty database is built from `V1__baseline.sql`. A database created before Flyway is adopted at version 1 without running anything — **if it predates tier-only stock, apply `tikitihub/db/upgrade-tier-stock-and-decimal-prices.sql` first**, or startup fails validation. The database user needs `CREATE`, `ALTER`, `INDEX` and `REFERENCES` on the schema.
- Set `DB_URL` with `sslMode=VERIFY_IDENTITY` (and the DB's CA in a truststore) for a remote database. The default already refuses unencrypted connections.
- Set `CORS_ALLOWED_ORIGINS` to the exact frontend origin(s).
- See `SECURITY.md` for vulnerability disclosure.

---

## Known Gotchas

- Spring Boot 4.0 reorganized the test-autoconfigure packages: `@AutoConfigureMockMvc` lives in `org.springframework.boot.webmvc.test.autoconfigure`. Security and HTTP-behaviour tests use MockMvc so the filter chain is exercised.
- Lombok on JDK 21+ requires 1.18.36 or newer. The `build.gradle` pins it explicitly.
- `@Async` requires `@EnableAsync` on the main application class to actually run on a background thread.
- Schema: every profile builds the schema with Flyway and Hibernate only validates it (tests too, on H2). To change an entity, add `V<n>__description.sql` under `src/main/resources/db/migration/` in the same PR; never edit a released migration. The tests fail if the entities and migrations disagree.
- MySQL row locking: the atomic decrement relies on InnoDB row-level locks.
- M-Pesa sandbox phone numbers: the Daraja sandbox only accepts a short list of test MSISDNs from your app's dashboard.

---

## Contributing

See `CONTRIBUTING.md` for guidelines on reporting issues, submitting pull requests, and coding standards.

---

## License

Add your license here (MIT, Apache 2.0, GPL v3, etc.).

---

## Acknowledgements

- Safaricom Daraja API — M-Pesa integration
- Spring Boot — backend framework
- React — frontend framework
- Vite — frontend build tooling
- Zustand — frontend state management
- The wider open-source ecosystem that made this project possible