import os
import sys
import unittest
from datetime import datetime
from decimal import Decimal
from unittest.mock import patch
import zoneinfo

sys.path.insert(0, os.path.abspath(os.path.join(os.path.dirname(__file__), "..")))

from app import create_app
from config import ProductionConfig, TestingConfig
from models import db, User, CheckIn, BypassEvent
from tasks.judgment_engine import run_judgment


class WeakProdConfig(ProductionConfig):
    SQLALCHEMY_DATABASE_URI = "sqlite:///:memory:"
    SQLALCHEMY_ENGINE_OPTIONS = {}
    JWT_SECRET_KEY = "short"


class StrongProdConfig(ProductionConfig):
    SQLALCHEMY_DATABASE_URI = "sqlite:///:memory:"
    SQLALCHEMY_ENGINE_OPTIONS = {}
    JWT_SECRET_KEY = "a-very-strong-production-secret-key-at-least-32-chars"


class AppHealthAndStatsTestCase(unittest.TestCase):
    def setUp(self):
        self.app = create_app(TestingConfig)
        self.client = self.app.test_client()
        self.ctx = self.app.app_context()
        self.ctx.push()
        db.create_all()

    def tearDown(self):
        db.session.remove()
        db.drop_all()
        self.ctx.pop()

    def test_production_config_requires_strong_jwt_secret(self):
        with self.assertRaises(RuntimeError):
            create_app(WeakProdConfig)

        prod_app = create_app(StrongProdConfig)
        self.assertFalse(prod_app.debug)

    def test_health_endpoint_reports_db_status(self):
        ok_resp = self.client.get("/health")
        self.assertEqual(ok_resp.status_code, 200)
        self.assertEqual(ok_resp.get_json(), {"status": "ok", "database": "up"})

        with patch.object(db.session, "execute", side_effect=RuntimeError("db down")):
            degraded = self.client.get("/health")
        self.assertEqual(degraded.status_code, 503)
        self.assertEqual(degraded.get_json(), {"status": "degraded", "database": "down"})

    def test_stats_endpoint_aggregates_user_activity(self):
        reg = self.client.post(
            "/api/auth/register",
            json={"email": "stats@example.com", "password": "strongpassword"},
        )
        token = reg.get_json()["token"]
        user_id = reg.get_json()["user"]["id"]
        headers = {"Authorization": f"Bearer {token}"}

        sched = self.client.post(
            "/api/schedules",
            headers=headers,
            json={
                "gym_name": "Metro Gym",
                "gym_lat": 12.9716,
                "gym_lng": 77.5946,
                "active_days": [0, 1, 2, 3, 4, 5, 6],
                "lockdown_time": "05:45",
                "deadline_time": "06:00",
                "penalty_amount": 75,
            },
        )
        sched_id = sched.get_json()["id"]

        user = db.session.get(User, user_id)
        user.tier = "stakes"
        user.wallet_balance = Decimal("200.00")

        tz = zoneinfo.ZoneInfo("Asia/Kolkata")
        session_day = datetime(2026, 7, 13, 6, 5, tzinfo=tz)

        db.session.add_all([
            CheckIn(
                user_id=user_id,
                schedule_id=sched_id,
                lat=12.9716,
                lng=77.5946,
                is_mock=False,
                session_date=datetime(2026, 7, 12).date(),
            ),
            CheckIn(
                user_id=user_id,
                schedule_id=sched_id,
                lat=12.9716,
                lng=77.5946,
                is_mock=True,
                session_date=session_day.date(),
            ),
            BypassEvent(
                user_id=user_id,
                schedule_id=sched_id,
                session_date=session_day.date(),
            ),
        ])
        db.session.commit()

        with patch("tasks.judgment_engine.datetime") as mock_dt:
            mock_dt.now.return_value = session_day
            mock_dt.combine = datetime.combine
            run_judgment()

        stats_resp = self.client.get("/api/stats", headers=headers)
        self.assertEqual(stats_resp.status_code, 200)
        body = stats_resp.get_json()
        self.assertEqual(body["active_schedules"], 1)
        self.assertEqual(body["valid_checkins"], 1)
        self.assertEqual(body["mock_attempts"], 1)
        self.assertEqual(body["total_bypasses"], 1)
        self.assertEqual(body["total_penalties_inr"], 75.0)
        self.assertEqual(body["wallet_balance"], 125.0)


if __name__ == "__main__":
    unittest.main()
