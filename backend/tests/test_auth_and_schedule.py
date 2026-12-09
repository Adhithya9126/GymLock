import os
import sys
import unittest
from datetime import datetime, timedelta
from unittest.mock import patch
import zoneinfo

sys.path.insert(0, os.path.abspath(os.path.join(os.path.dirname(__file__), "..")))

from app import create_app
from config import TestingConfig
from models import db


class AuthAndScheduleTestCase(unittest.TestCase):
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

    def _register_and_headers(self, email="athlete@example.com", password="strongpassword"):
        resp = self.client.post(
            "/api/auth/register",
            json={"email": email, "password": password},
        )
        self.assertEqual(resp.status_code, 201)
        token = resp.get_json()["token"]
        return {"Authorization": f"Bearer {token}"}

    def test_auth_flow_and_validation(self):
        bad_email = self.client.post(
            "/api/auth/register",
            json={"email": "not-an-email", "password": "strongpassword"},
        )
        self.assertEqual(bad_email.status_code, 400)

        short_pw = self.client.post(
            "/api/auth/register",
            json={"email": "a@b.com", "password": "123"},
        )
        self.assertEqual(short_pw.status_code, 400)

        headers = self._register_and_headers()
        dup = self.client.post(
            "/api/auth/register",
            json={"email": "athlete@example.com", "password": "strongpassword"},
        )
        self.assertEqual(dup.status_code, 409)

        login_ok = self.client.post(
            "/api/auth/login",
            json={"email": "athlete@example.com", "password": "strongpassword"},
        )
        self.assertEqual(login_ok.status_code, 200)

        me = self.client.get("/api/auth/me", headers=headers)
        self.assertEqual(me.status_code, 200)
        self.assertEqual(me.get_json()["user"]["tier"], "free")

        tier_resp = self.client.put(
            "/api/auth/tier",
            headers=headers,
            json={"tier": "stakes"},
        )
        self.assertEqual(tier_resp.status_code, 200)
        self.assertEqual(tier_resp.get_json()["user"]["tier"], "stakes")

    def test_schedule_crud_and_12h_lock(self):
        headers = self._register_and_headers()

        # Invalid time ordering
        bad = self.client.post(
            "/api/schedules",
            headers=headers,
            json={
                "gym_name": "Iron Gym",
                "gym_lat": 12.9716,
                "gym_lng": 77.5946,
                "active_days": [0, 1, 2],
                "lockdown_time": "07:00",
                "deadline_time": "06:00",
            },
        )
        self.assertEqual(bad.status_code, 400)

        # Create valid schedule for Monday 06:00 lockdown
        create_resp = self.client.post(
            "/api/schedules",
            headers=headers,
            json={
                "gym_name": "Iron Gym",
                "gym_lat": 12.9716,
                "gym_lng": 77.5946,
                "active_days": [0],
                "lockdown_time": "06:00",
                "deadline_time": "06:30",
                "penalty_amount": 250,
            },
        )
        self.assertEqual(create_resp.status_code, 201)
        sched_id = create_resp.get_json()["id"]

        tz = zoneinfo.ZoneInfo("Asia/Kolkata")
        # Sunday 10:00 (20 hours before Monday 06:00) -> unlocked
        unlocked_now = datetime(2026, 7, 12, 10, 0, tzinfo=tz)
        with patch("routes.schedule.datetime") as mock_dt:
            mock_dt.now.return_value = unlocked_now
            mock_dt.combine = datetime.combine
            upd = self.client.put(
                f"/api/schedules/{sched_id}",
                headers=headers,
                json={"gym_name": "Steel Gym"},
            )
            self.assertEqual(upd.status_code, 200)
            self.assertEqual(upd.get_json()["gym_name"], "Steel Gym")

        # Sunday 20:00 (10 hours before Monday 06:00) -> locked
        locked_now = datetime(2026, 7, 12, 20, 0, tzinfo=tz)
        with patch("routes.schedule.datetime") as mock_dt:
            mock_dt.now.return_value = locked_now
            mock_dt.combine = datetime.combine
            upd_locked = self.client.put(
                f"/api/schedules/{sched_id}",
                headers=headers,
                json={"gym_name": "Blocked Edit"},
            )
            self.assertEqual(upd_locked.status_code, 403)

            del_locked = self.client.delete(
                f"/api/schedules/{sched_id}",
                headers=headers,
            )
            self.assertEqual(del_locked.status_code, 403)

    def test_blacklist_deduplication_and_validation(self):
        headers = self._register_and_headers()
        sched_resp = self.client.post(
            "/api/schedules",
            headers=headers,
            json={
                "gym_lat": 12.9716,
                "gym_lng": 77.5946,
                "active_days": [0, 2, 4],
                "lockdown_time": "05:45",
                "deadline_time": "06:00",
            },
        )
        sched_id = sched_resp.get_json()["id"]

        bl_resp = self.client.post(
            f"/api/schedules/{sched_id}/blacklist",
            headers=headers,
            json={
                "apps": [
                    {"package_name": "com.instagram.android", "app_label": "Instagram"},
                    {"package_name": "com.instagram.android", "app_label": "Instagram"},
                    {"package_name": "com.google.android.youtube", "app_label": "YouTube"},
                ]
            },
        )
        self.assertEqual(bl_resp.status_code, 200)
        self.assertEqual(len(bl_resp.get_json()), 2)

        bad_bl = self.client.post(
            f"/api/schedules/{sched_id}/blacklist",
            headers=headers,
            json={"apps": [{"package_name": ""}]},
        )
        self.assertEqual(bad_bl.status_code, 400)

    def test_health_and_validation_edge_cases(self):
        health = self.client.get("/health")
        self.assertEqual(health.status_code, 200)
        self.assertEqual(health.get_json()["status"], "ok")

        root = self.client.get("/")
        self.assertEqual(root.status_code, 200)
        self.assertEqual(root.get_json()["app"], "GymLock API")

        headers = self._register_and_headers("edge@example.com")
        bad_coords = self.client.post(
            "/api/schedules",
            headers=headers,
            json={
                "gym_lat": 95.0,
                "gym_lng": 77.0,
                "active_days": [0],
                "lockdown_time": "05:45",
                "deadline_time": "06:00",
            },
        )
        self.assertEqual(bad_coords.status_code, 400)

        bad_penalty = self.client.post(
            "/api/schedules",
            headers=headers,
            json={
                "gym_lat": 12.9,
                "gym_lng": 77.5,
                "active_days": [0],
                "lockdown_time": "05:45",
                "deadline_time": "06:00",
                "penalty_amount": -50,
            },
        )
        self.assertEqual(bad_penalty.status_code, 400)

        missing = self.client.delete("/api/schedules/99999", headers=headers)
        self.assertEqual(missing.status_code, 404)
        self.assertIn("error", missing.get_json())


if __name__ == "__main__":
    unittest.main()
