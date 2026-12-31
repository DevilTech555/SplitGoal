# SplitGoal

SplitGoal is a couples-focused shared habit and quest tracking app with points, streaks, streak freezes, a reward store, a monthly calendar summary, and real-time updates over Server-Sent Events (SSE).

Authentication is **delegated** to an external `auth_service`—SplitGoal does not issue passwords or JWTs. The backend verifies Ed25519 Bearer tokens and uses the `sub` claim as `user_id`.

> **Status:** All previously truncated files have been restored and all known security, migration, backend, and KMP client bugs have been fixed. Both the Rust backend workspace (`cargo test --workspace --lib`, `cargo test --workspace --no-run`) and Android/KMP unit tests (`:shared:testDebugUnitTest`, `:composeApp:testDebugUnitTest`) build and pass cleanly. An `iosApp/` Xcode host project is not included in this repository, and Rust integration tests require a migrated PostgreSQL instance to execute.

---

## Architecture

```
SplitGoal/
├── shared/          # Kotlin Multiplatform library (Android + iOS)
│   └── src/
│       ├── commonMain/   # Domain models, DTOs, mappers, Ktor API/SSE client, SessionManager, Koin DI
│       ├── androidMain/  # OkHttp engine, Base64, EncryptedSharedPreferences store
│       ├── iosMain/      # Darwin engine, Base64, Keychain store
│       └── commonTest/   # Unit and DTO contract tests
├── composeApp/      # Compose Multiplatform UI (Android + iOS)
│   └── src/
│       ├── commonMain/   # App root, navigation, theme, feature screens & ViewModels
│       ├── androidMain/  # MainActivity, SplitGoalApp, AndroidManifest, auth token override
│       ├── iosMain/      # iOS auth token source (NSUserDefaults)
│       └── commonTest/   # ViewModel and SSE subscription tests
├── backend/         # Rust workspace (edition 2021)
│   ├── Cargo.toml
│   ├── .env.example
│   ├── crates/
│   │   ├── common/  # Ed25519 JWT verifier, env config, PgPool, middleware, SQL migration runner
│   │   └── server/  # Axum HTTP + SSE server, splitgoal-migrate CLI, routes, services, tests
│   └── migrations/
│       └── splitgoal/  # Paired up/down SQL migrations (V1–V14)
├── deploy/
│   ├── docker-compose.dev.yml  # PostgreSQL 16 (5433) + Redis 7 (6379)
│   └── .env                    # Dev compose configuration (no production secrets)
├── scripts/
│   ├── toolchain.sh     # Adds ~/.cargo/bin and ~/.jdks/temurin21 to PATH; sets DATABASE_URL
│   └── run-backend.sh   # Sources toolchain.sh, cds to backend/, runs splitgoal-server
├── gradle/
│   ├── libs.versions.toml
│   └── wrapper/
├── build.gradle.kts
├── settings.gradle.kts
└── gradle.properties
```

---

## Tech Stack

- **Mobile / KMP**: Kotlin `2.1.20`, Compose Multiplatform `1.8.0`, AGP `8.9.1` (Gradle `8.11.1`), Ktor Client `3.1.3` (OkHttp / Darwin / MockEngine), Koin `4.0.2`, `kotlinx.serialization` `1.8.1`, `kotlinx.coroutines` `1.10.2`, `kotlinx.datetime` `0.7.1`, `androidx.security:security-crypto` `1.1.0-alpha06`.
  - Android: `compileSdk = android-35`, `minSdk = 26`, `targetSdk = 35`, JVM target `17` (dev JDK `17`/`21`).
  - iOS targets: `iosX64`, `iosArm64`, `iosSimulatorArm64` (static frameworks `Shared` and `ComposeApp`).
- **Backend**: Rust (`2021`), Axum `0.8`, Tokio `1.43`, SQLx `0.8` (PostgreSQL, rustls), `chrono` / `chrono-tz`, `uuid` (v4/v7), `jsonwebtoken` `9.3`, `ed25519-dalek` `2.1`, `tower-http` `0.6`, `tracing`.
- **Infrastructure**: PostgreSQL `16-alpine` (host port `5433`), Redis `7-alpine` (host port `6379`, provisioned for future auth rate limiting and not currently used by SplitGoal's backend).

---

## Prerequisites

- **Docker** (for local PostgreSQL and Redis)
- **Rust toolchain** (`cargo`, `rustc` via `rustup` in `~/.cargo/bin`)
- **JDK 17+** (scripts look for Temurin 21 at `~/.jdks/temurin21` by default)
- **Android SDK** (for Android builds) and **macOS / Xcode** (for iOS targets)
- **Optional:** external `auth_service` instance to obtain `JWT_PUBLIC_KEY_PEM` and real Ed25519 access tokens

---

## Quick Start

### 1. Start local infrastructure

```bash
docker compose -f deploy/docker-compose.dev.yml up -d
```

PostgreSQL is published on **`127.0.0.1:5433`** (instead of `5432`) to avoid colliding with a separate `auth_service` Postgres stack, and Redis on **`127.0.0.1:6379`**.

### 2. Configure the backend

```bash
cp backend/.env.example backend/.env
```

Edit `backend/.env` as needed. `common::config::init_env` loads `.env` relative to the working directory, so run backend commands from `backend/` (or use `scripts/run-backend.sh`).

### 3. Run migrations and start the backend

```bash
source scripts/toolchain.sh
cd backend
cargo run -p server --bin splitgoal-migrate -- up
cargo run -p server --bin splitgoal-server
```

Or using the helper script:

```bash
./scripts/run-backend.sh
```

The server listens on `0.0.0.0:8084` by default.

### 4. Migration CLI commands

```bash
cargo run -p server --bin splitgoal-migrate -- up
cargo run -p server --bin splitgoal-migrate -- down
cargo run -p server --bin splitgoal-migrate -- down --all
cargo run -p server --bin splitgoal-migrate -- reset
cargo run -p server --bin splitgoal-migrate -- status
```

### 5. Run tests

```bash
# Backend unit & integration tests (integration tests require a migrated Postgres DB)
cd backend && cargo test

# KMP unit tests (set JAVA_HOME / ANDROID_HOME if not already exported)
./gradlew :shared:testDebugUnitTest :composeApp:testDebugUnitTest
```

---

## Environment Variables

Defined in `backend/.env.example` and parsed in `backend/crates/server/src/config.rs`:

| Variable | Default | Description |
| :--- | :--- | :--- |
| `SPLITGOAL_DB_URL` | *(required; falls back to `DATABASE_URL`)* | PostgreSQL connection URL (e.g., `postgres://splitgoal:splitgoal@localhost:5433/splitgoal`) |
| `SPLITGOAL_DB_MAX_CONNECTIONS` | `10` | SQLx pool max connections |
| `SPLITGOAL_RUN_MIGRATIONS` | `true` | Automatically apply migrations on boot |
| `SPLITGOAL_SERVER_PORT` | `8084` | HTTP listen port |
| `JWT_PUBLIC_KEY_PEM` | *(unset)* | Ed25519 SPKI public key PEM (multi-line or `\n`-escaped) from `auth_service` |
| `SPLITGOAL_ALLOW_NO_AUTH` | `false` (`true` in `.env.example`) | Allows anonymous dev requests (as nil UUID) **only** when `JWT_PUBLIC_KEY_PEM` is unset |
| `SPLITGOAL_JWT_AUDIENCE` | `auth-service,splitgoal-service` | Comma-separated accepted JWT audiences |
| `SPLITGOAL_JWT_SCOPE` | `profile:read,profile:write` | Comma-separated required JWT scopes |
| `APP_ENV` / `DEVELOPMENT_MODE` | `development` | Set `APP_ENV=production` or `DEVELOPMENT_MODE=false` for production checks |
| `SPLITGOAL_CORS_ORIGINS` | `*` | Configured CORS origins (CORS, request-id, and tracing middleware are mounted on the router) |
| `SPLITGOAL_DEFAULT_TIMEZONE` | `UTC` | Default IANA timezone for new couples |
| `SPLITGOAL_INVITE_TTL_HOURS` | `48` | Lifetime of couple invite codes |
| `SPLITGOAL_NUDGE_COOLDOWN_HOURS` | `4` | Cooldown between partner nudges on the same task instance |
| `SPLITGOAL_DUO_MULTIPLIER_BP` | `150` | Duo task bonus multiplier percentage (`150` = 1.5x) |
| `SPLITGOAL_STREAK_FREEZE_COST` | `50` | Point cost for a streak freeze |

---

## API Reference

All `/v1/*` routes sit behind `AuthGuardLayer` and expect `Authorization: Bearer <jwt>` when a verifier key is configured. Errors return an `x-error-code` header and JSON body:

```json
{
  "error": {
    "code": "ERROR_CODE",
    "message": "Human-readable message"
  }
}
```

### Endpoints

| Method | Path | Description |
| :--- | :--- | :--- |
| `GET` | `/health` | Unauthenticated liveness check |
| `GET` | `/v1/health/auth` | Auth check (returns caller/enforcement state) |
| `POST` | `/v1/users/sync` | Idempotent upsert of caller profile from token `sub` |
| `GET` | `/v1/users/me` | Fetch current synced user |
| `POST` | `/v1/couples` | Create a couple and generate an invite code |
| `POST` | `/v1/couples/join` | Join a couple by invite code |
| `GET` | `/v1/couples/me` | Get caller's couple summary |
| `PATCH` | `/v1/couples/me` | Update couple settings |
| `POST` | `/v1/couples/me/streak-freeze` | Purchase a streak freeze using points |
| `POST` | `/v1/tasks/templates` | Create a solo or duo task template |
| `PATCH` | `/v1/tasks/templates/{id}` | Update a task template |
| `GET` | `/v1/tasks/daily?date=YYYY-MM-DD` | Lazily materialize and fetch due tasks for a date |
| `POST` | `/v1/tasks/instances/{id}/check` | Check off a task instance |
| `POST` | `/v1/tasks/instances/{id}/uncheck` | Revert a check-off |
| `POST` | `/v1/tasks/instances/{id}/nudge` | Nudge partner on a `PARTIAL` duo task (rate-limited) |
| `GET` | `/v1/calendar/summary?month=YYYY-MM` | Monthly day status summary (`PERFECT`, `PARTIAL`, `MISSED`, `NONE`) |
| `GET` | `/v1/rewards` | List couple rewards |
| `POST` | `/v1/rewards` | Create a reward |
| `GET` | `/v1/rewards/redemptions` | List reward redemptions |
| `POST` | `/v1/rewards/{id}/redeem` | Redeem a reward (supports `idempotency_key`) |
| `POST` | `/v1/rewards/redemptions/{id}/fulfill` | Partner marks a redemption fulfilled |
| `GET` | `/v1/events/stream` | Couple-scoped SSE event stream |

### SSE Events

- `TASK_CHECKED`
- `DUO_COMPLETED`
- `PARTNER_NUDGE`
- `REWARD_REDEEMED`
- `RESYNC` (emitted if a slow SSE subscriber lags behind the broadcast buffer)

---

## Database Schema

Migrations live in `backend/migrations/splitgoal/` with paired `.sql` (up) and `.down.sql` (down) files:

- `V1` `users` — user profile keyed by auth token `sub`
- `V2` `couples` — invite code, timezone, XP, streak counters, freezes, status
- `V3` `couple_members` — membership, role (`CREATOR` / `PARTNER`), non-negative `points_balance`
- `V4` `task_templates` — solo/duo recurring or one-off task definitions
- `V5` `task_instances` — materialized per-date instances (`UNIQUE(template_id, scheduled_date)`)
- `V6` `task_completions` — per-user completion records (`UNIQUE(instance_id, user_id)`)
- `V7` `point_transactions` — append-only points ledger
- `V8` `rewards` — couple reward catalog
- `V9` `reward_redemptions` — redemption vouchers with optional unique `idempotency_key`
- `V10` `task_nudges` — partner nudge history for rate limiting
- `V11` — trigger enforcing at most 2 active members per couple
- `V12` — ledger sequence ordering & clearing stale `points_awarded` on uncheck
- `V13` — tracking consumed streak freezes (`streak_freezes_spent`)
- `V14` — scoping `reward_redemptions` `idempotency_key` uniqueness to `(couple_id, idempotency_key)` and indexing `point_transactions(reference_id)`

---

## Client Auth Token (Development)

- **Android**: reads an in-memory override (populated from the `auth_token` intent extra in debug builds only) or the `SPLITGOAL_AUTH_TOKEN` environment variable (`AuthTokenSource.android.kt`).
- **iOS**: reads an in-memory override or dev-only `NSUserDefaults` key `splitgoal.auth_token` (`AuthTokenSource.ios.kt`).
- Tokens are stored locally via `EncryptedSharedPreferences` (Android, `allowBackup="false"`) or Keychain (iOS).

---

## Remaining Notes

- **`iosApp/` Xcode host** is not present in this repository (Kotlin/Native iOS targets are declared and configured as static frameworks, not yet compiled on Xcode).
- **Live PostgreSQL integration tests**: `calendar_flow`, `events_flow`, `pairing_cap`, `rewards_flow`, and `tasks_flow` compile cleanly; run `cargo test` in `backend/` against a running migrated PostgreSQL 16 instance to execute them end to end.
- **CORS origin enforcement**: `common::middleware::cors_layer()` currently permits any origin; tighten to `SPLITGOAL_CORS_ORIGINS` before deploying behind a browser-facing domain.
- **iOS Keychain / Base64 compilation**: iOS actuals were updated for `Foundation` / CoreFoundation APIs (`CFDictionaryCreate`, `CFBridgingRelease`, `SecItemUpdate`), though they have not been linked on an Xcode build host yet.

---

## License

MIT (see `backend/Cargo.toml`).
