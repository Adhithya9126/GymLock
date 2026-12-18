# GymLock

> **No excuses. No cheat codes.**  
> A location-enforced fitness accountability platform combining a strict Android app-lock client with a default-deny Flask + Celery backend.

GymLock locks distracting apps on your phone before your scheduled workout window and only unlocks once you physically enter your gym's 100-meter GPS geofence. In **Stakes Mode**, missing a workout (or attempting mock GPS) automatically deducts a monetary penalty from your prepaid Razorpay wallet.

---

## Architecture

```text
┌─────────────────────────────┐         HTTPS / JWT          ┌─────────────────────────────────┐
│       Android Client        │ ───────────────────────────▶ │        Flask REST API           │
│  (Kotlin, Maps, UsageStats) │                              │  /auth /schedules /checkin      │
└──────────────┬──────────────┘                              │  /bypass_used /wallet           │
               │                                             └────────────────┬────────────────┘
               │ LocalBroadcast                                               │
               ▼                                                              ▼
┌─────────────────────────────┐                              ┌─────────────────────────────────┐
│  LockdownService            │                              │  PostgreSQL / SQLite            │
│  LocationService (5s GPS)   │                              │  Users, Schedules, CheckIns,    │
│  LockOverlayActivity (60s)  │                              │  PenaltyLedger, WalletTx        │
└─────────────────────────────┘                              └────────────────▲────────────────┘
                                                                              │
               ▲                FCM Push Alerts              ┌────────────────┴────────────────┐
               └──────────────────────────────────────────── │  Celery Beat Judgment Engine    │
                                                             │  (Default-Deny every 60s)       │
                                                             └─────────────────────────────────┘
```

### Core Mechanics

- **Default-Deny Judgment Engine (`backend/tasks/judgment_engine.py`)**: Runs every 60 seconds via Celery Beat. If a scheduled workout window passes (`deadline_time + 1 min`) without a valid non-mock check-in, the session is marked failed—covering missed workouts, airplane mode, and mock GPS equally.
- **Anti-Cheat (`MockLocationDetector` + Server Geofence)**: Android flags `Location.isMock` / `isFromMockProvider` and the server enforces a 100 m Haversine geofence check. Any mock GPS report marks the session as failed.
- **12-Hour Schedule Lock (`backend/routes/schedule.py`)**: Schedules cannot be modified or deleted within 12 hours of the next lockdown window.
- **60-Second Emergency Hold (`LockOverlayActivity` + `HoldButtonView`)**: Blocked apps trigger an un-dismissable overlay with a live map and countdown. Releasing the hold button before 60 continuous seconds resets progress to zero; completing it logs `/api/bypass_used` (without clearing penalties).
- **Stakes Mode (`backend/routes/wallet.py`)**: Top-ups via Razorpay with server-side HMAC signature verification and replay protection. Missed sessions split deductions into platform (`15%`) and charity pool (`85%`) records.

---

## Project Structure

```text
focus/
├── backend/
│   ├── app.py                     # Flask app factory & JSON error handlers
│   ├── config.py                  # Development, Production, and Testing configs
│   ├── models.py                  # SQLAlchemy ORM models
│   ├── celery_worker.py           # Celery worker & beat entrypoint
│   ├── migrations/                # Alembic / Flask-Migrate schema revisions
│   ├── routes/
│   │   ├── auth.py                # Register, login, /me, FCM token, tier toggle
│   │   ├── schedule.py            # Schedule CRUD, 12h lock, app blacklist
│   │   ├── tracking.py            # Geofence /checkin and /bypass_used
│   │   └── wallet.py              # Balance, Razorpay order creation & verification
│   ├── services/
│   │   ├── fcm.py                 # Firebase Cloud Messaging wrapper
│   │   └── razorpay_service.py    # Razorpay client & HMAC verification
│   ├── tasks/
│   │   └── judgment_engine.py     # Periodic default-deny penalty & streak processor
│   ├── tests/                     # Unit & integration test suite
│   ├── Dockerfile
│   ├── requirements.txt
│   └── requirements-dev.txt
├── android/
│   ├── app/
│   │   ├── build.gradle
│   │   ├── google-services.json.example
│   │   ├── local.properties.example
│   │   └── src/main/java/com/gymlock/
│   │       ├── data/              # Retrofit client, API service, DTOs
│   │       ├── receivers/         # BootReceiver for service persistence
│   │       ├── service/           # LockdownService, LocationService, FCMService
│   │       ├── ui/                # Onboarding, Main/Dashboard, Map, Blacklist, LockOverlay
│   │       └── utils/             # MockLocationDetector
│   ├── settings.gradle
│   └── build.gradle
├── .github/workflows/ci.yml
├── docker-compose.yml
├── LICENSE
└── README.md
```

---

## Getting Started

### 1. Backend Setup (Local Dev with SQLite)

```bash
cd backend
python -m venv .venv
# Windows: .venv\Scripts\activate
# macOS/Linux: source .venv/bin/activate
pip install -r requirements-dev.txt

cp .env.example .env
python app.py
```

The API starts on `http://localhost:5000` with `/health` returning `{"status": "ok"}`.

#### Running Celery Worker & Beat (Optional for Scheduled Penalties)

Requires a running Redis instance (`REDIS_URL=redis://localhost:6379/0`):

```bash
cd backend
celery -A celery_worker.celery worker --loglevel=info
celery -A celery_worker.celery beat --loglevel=info
```

#### Running Backend with Docker Compose (PostgreSQL + Redis + API + Celery)

```bash
cp backend/.env.example backend/.env
docker compose up --build
```

#### Running Backend Tests

```bash
# Using unittest (no extra packages beyond requirements.txt)
python -m unittest discover -s backend/tests -v

# Or using pytest (included in requirements-dev.txt)
pytest backend/tests -v
```

---

### 2. Android Setup

1. Copy the example configuration files inside `android/app/`:
   ```bash
   cp android/app/local.properties.example android/app/local.properties
   cp android/app/google-services.json.example android/app/google-services.json
   ```
2. Update `android/app/local.properties` with:
   - `sdk.dir` — path to your Android SDK
   - `MAPS_API_KEY` — Google Maps SDK for Android API key
   - `API_BASE_URL` — backend URL (defaults to `http://10.0.2.2:5000/api/` for the Android Emulator)
3. Replace `android/app/google-services.json` with your Firebase project config if using FCM push notifications (the app builds without it if omitted).
4. Build and run unit tests:
   ```bash
   cd android
   ./gradlew testDebugUnitTest assembleDebug
   ```

---

## API Reference

| Method | Endpoint | Auth | Description |
| :--- | :--- | :---: | :--- |
| `GET` | `/health` | — | Health check |
| `POST` | `/api/auth/register` | — | Register a user (`email`, `password` >= 8 chars) |
| `POST` | `/api/auth/login` | — | Authenticate and receive JWT |
| `GET` | `/api/auth/me` | JWT | Fetch authenticated user profile |
| `PUT` | `/api/auth/fcm_token` | JWT | Update device FCM push token |
| `PUT` | `/api/auth/tier` | JWT | Switch between `free` and `stakes` |
| `GET` | `/api/schedules` | JWT | List active schedules |
| `POST` | `/api/schedules` | JWT | Create schedule & gym geofence |
| `PUT` | `/api/schedules/:id` | JWT | Update schedule (enforces 12h lock) |
| `DELETE` | `/api/schedules/:id` | JWT | Soft-delete schedule (enforces 12h lock) |
| `GET` | `/api/schedules/:id/blacklist` | JWT | Fetch blacklisted apps for schedule |
| `POST` | `/api/schedules/:id/blacklist` | JWT | Replace blacklisted apps |
| `POST` | `/api/checkin` | JWT | Submit GPS check-in or mock GPS flag |
| `POST` | `/api/bypass_used` | JWT | Log completion of 60-second hold unlock |
| `GET` | `/api/checkins` | JWT | List recent check-ins for the user |
| `GET` | `/api/bypasses` | JWT | List recent emergency bypass events |
| `GET` | `/api/stats` | JWT | Get aggregated streak, check-in, bypass, and penalty stats |
| `GET` | `/api/wallet/balance` | JWT | Get wallet balance and recent transactions |
| `GET` | `/api/wallet/penalties` | JWT | Get recent penalty ledger deductions |
| `POST` | `/api/wallet/create_order` | JWT | Create Razorpay top-up order |
| `POST` | `/api/wallet/verify_payment` | JWT | Verify Razorpay signature and credit wallet |

---

## License

[MIT](LICENSE)
