"""
Central configuration for GymLock backend.
All sensitive values are loaded from environment variables.
"""
import os
from pathlib import Path
from dotenv import load_dotenv

BASE_DIR = Path(__file__).resolve().parent
load_dotenv(BASE_DIR / ".env")

_DEFAULT_SQLITE_URL = f"sqlite:///{(BASE_DIR / 'gymlock_dev.db').as_posix()}"


def _engine_options_for(uri: str) -> dict:
    if uri.startswith("sqlite:"):
        return {}
    return {
        "pool_pre_ping": True,
        "pool_recycle": 300,
    }


class Config:
    # ── Database ──────────────────────────────────────────────────────────────
    SQLALCHEMY_DATABASE_URI = os.getenv(
        "DATABASE_URL", "postgresql://gymlock_user:password@localhost:5432/gymlock_db"
    )
    SQLALCHEMY_TRACK_MODIFICATIONS = False
    SQLALCHEMY_ENGINE_OPTIONS = _engine_options_for(SQLALCHEMY_DATABASE_URI)

    # ── Celery / Redis ────────────────────────────────────────────────────────
    CELERY_BROKER_URL = os.getenv("REDIS_URL", "redis://localhost:6379/0")
    CELERY_RESULT_BACKEND = os.getenv("REDIS_URL", "redis://localhost:6379/0")
    CELERY_TIMEZONE = os.getenv("CELERY_TIMEZONE", "Asia/Kolkata")
    CELERYBEAT_SCHEDULE = {}  # populated in tasks/

    # ── JWT / Flask ───────────────────────────────────────────────────────────
    JWT_SECRET_KEY = os.getenv("JWT_SECRET_KEY", "dev-secret-change-in-prod")
    SECRET_KEY = os.getenv("SECRET_KEY", JWT_SECRET_KEY)
    JWT_ACCESS_TOKEN_EXPIRES = 60 * 60 * 24 * 30  # 30 days

    # ── Razorpay ──────────────────────────────────────────────────────────────
    RAZORPAY_KEY_ID = os.getenv("RAZORPAY_KEY_ID", "")
    RAZORPAY_KEY_SECRET = os.getenv("RAZORPAY_KEY_SECRET", "")

    # ── Firebase ──────────────────────────────────────────────────────────────
    FIREBASE_CREDENTIALS_PATH = os.getenv("FIREBASE_CREDENTIALS_PATH", "")

    # ── Business Logic ────────────────────────────────────────────────────────
    GEOFENCE_RADIUS_METERS = int(os.getenv("GEOFENCE_RADIUS_METERS", "100"))
    SCHEDULE_LOCK_HOURS = int(os.getenv("SCHEDULE_LOCK_HOURS", "12"))
    PLATFORM_REVENUE_PCT = float(os.getenv("PLATFORM_REVENUE_PCT", "0.15"))
    CHARITY_PCT = float(os.getenv("CHARITY_PCT", "0.85"))


class DevelopmentConfig(Config):
    DEBUG = True
    SQLALCHEMY_DATABASE_URI = os.getenv("DATABASE_URL", _DEFAULT_SQLITE_URL)
    SQLALCHEMY_ENGINE_OPTIONS = _engine_options_for(SQLALCHEMY_DATABASE_URI)


class ProductionConfig(Config):
    DEBUG = False


class TestingConfig(Config):
    TESTING = True
    DEBUG = False
    SQLALCHEMY_DATABASE_URI = "sqlite:///:memory:"
    SQLALCHEMY_ENGINE_OPTIONS = {}
    JWT_SECRET_KEY = "test-jwt-secret-key-minimum-32-bytes-long"
    SECRET_KEY = "test-secret-key-minimum-32-bytes-long"
    RAZORPAY_KEY_ID = "rzp_test_mock_id"
    RAZORPAY_KEY_SECRET = "test_razorpay_secret"
    FIREBASE_CREDENTIALS_PATH = ""


config_map = {
    "development": DevelopmentConfig,
    "production": ProductionConfig,
    "testing": TestingConfig,
}

active_config = config_map.get(os.getenv("FLASK_ENV", "development"), DevelopmentConfig)
