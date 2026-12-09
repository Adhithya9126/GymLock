import hashlib
import hmac
import os
import sys
import unittest
from datetime import datetime
from decimal import Decimal
from unittest.mock import patch
import zoneinfo

sys.path.insert(0, os.path.abspath(os.path.join(os.path.dirname(__file__), "..")))

from app import create_app
from config import TestingConfig
from models import db, User, Schedule, CheckIn, PenaltyLedger
from tasks.judgment_engine import run_judgment


class TrackingWalletJudgmentTestCase(unittest.TestCase):
    def setUp(self):
        self.app = create_app(TestingConfig)
        self.client = self.app.test_client()
        self.ctx = self.app.app_context()
        self.ctx.push()
        db.create_all()

        reg = self.client.post(
            "/api/auth/register",
            json={"email": "lifter@example.com", "password": "strongpassword"},
        )
        data = reg.get_json()
        self.user_id = data["user"]["id"]
        self.headers = {"Authorization": f"Bearer {data['token']}"}

        sched = self.client.post(
            "/api/schedules",
            headers=self.headers,
            json={
                "gym_name": "Powerhouse",
                "gym_lat": 12.9716,
                "gym_lng": 77.5946,
                "active_days": [0, 1, 2, 3, 4, 5, 6],
                "lockdown_time": "05:45",
                "deadline_time": "06:00",
                "penalty_amount": 100.0,
            },
        )
        self.schedule_id = sched.get_json()["id"]

    def tearDown(self):
        db.session.remove()
        db.drop_all()
        self.ctx.pop()

    def test_geofence_checkin_and_bypass(self):
        outside = self.client.post(
            "/api/checkin",
            headers=self.headers,
            json={"lat": 12.9816, "lng": 77.5946, "is_mock": False, "schedule_id": self.schedule_id},
        )
        self.assertEqual(outside.status_code, 422)
        self.assertIn("distance_meters", outside.get_json())

        inside = self.client.post(
            "/api/checkin",
            headers=self.headers,
            json={"lat": 12.9718, "lng": 77.5946, "is_mock": False, "schedule_id": self.schedule_id},
        )
        self.assertEqual(inside.status_code, 201)

        dup = self.client.post(
            "/api/checkin",
            headers=self.headers,
            json={"lat": 12.9718, "lng": 77.5946, "is_mock": False, "schedule_id": self.schedule_id},
        )
        self.assertEqual(dup.status_code, 200)

        bypass = self.client.post(
            "/api/bypass_used",
            headers=self.headers,
            json={"schedule_id": self.schedule_id},
        )
        self.assertEqual(bypass.status_code, 201)

        checkins_resp = self.client.get("/api/checkins", headers=self.headers)
        self.assertEqual(checkins_resp.status_code, 200)
        self.assertEqual(len(checkins_resp.get_json()), 1)

        bypasses_resp = self.client.get("/api/bypasses", headers=self.headers)
        self.assertEqual(bypasses_resp.status_code, 200)
        self.assertEqual(len(bypasses_resp.get_json()), 1)

    def test_wallet_topup_and_replay_protection(self):
        order_id = "order_test_123"
        payment_id = "pay_test_456"
        sig = hmac.new(
            TestingConfig.RAZORPAY_KEY_SECRET.encode("utf-8"),
            f"{order_id}|{payment_id}".encode("utf-8"),
            hashlib.sha256,
        ).hexdigest()

        with patch("routes.wallet.fetch_order", return_value={"id": order_id, "amount": 50000, "receipt": f"wallet_{self.user_id}"}):
            ok = self.client.post(
                "/api/wallet/verify_payment",
                headers=self.headers,
                json={
                    "razorpay_order_id": order_id,
                    "razorpay_payment_id": payment_id,
                    "razorpay_signature": sig,
                },
            )
            self.assertEqual(ok.status_code, 200)
            self.assertEqual(ok.get_json()["new_balance"], 500.0)

            # Replay with same payment_id must be rejected
            replay = self.client.post(
                "/api/wallet/verify_payment",
                headers=self.headers,
                json={
                    "razorpay_order_id": order_id,
                    "razorpay_payment_id": payment_id,
                    "razorpay_signature": sig,
                },
            )
            self.assertEqual(replay.status_code, 409)

        with patch("routes.wallet.fetch_order", return_value={"id": order_id, "amount": 50000, "receipt": "wallet_9999"}):
            hijacked = self.client.post(
                "/api/wallet/verify_payment",
                headers=self.headers,
                json={
                    "razorpay_order_id": order_id,
                    "razorpay_payment_id": "pay_other_user",
                    "razorpay_signature": hmac.new(
                        TestingConfig.RAZORPAY_KEY_SECRET.encode("utf-8"),
                        f"{order_id}|pay_other_user".encode("utf-8"),
                        hashlib.sha256,
                    ).hexdigest(),
                },
            )
            self.assertEqual(hijacked.status_code, 403)

        bad_sig = self.client.post(
            "/api/wallet/verify_payment",
            headers=self.headers,
            json={
                "razorpay_order_id": order_id,
                "razorpay_payment_id": "pay_other",
                "razorpay_signature": "invalid",
            },
        )
        self.assertEqual(bad_sig.status_code, 400)

    def test_judgment_valid_checkin_increments_streak_once(self):
        tz = zoneinfo.ZoneInfo("Asia/Kolkata")
        after_deadline = datetime(2026, 7, 13, 6, 5, tzinfo=tz)

        checkin = CheckIn(
            user_id=self.user_id,
            schedule_id=self.schedule_id,
            lat=12.9716,
            lng=77.5946,
            is_mock=False,
            session_date=after_deadline.date(),
        )
        db.session.add(checkin)
        db.session.commit()

        with patch("tasks.judgment_engine.datetime") as mock_dt:
            mock_dt.now.return_value = after_deadline
            mock_dt.combine = datetime.combine
            run_judgment()
            run_judgment()
            run_judgment()

        user = db.session.get(User, self.user_id)
        self.assertEqual(user.streak, 1)

    def test_judgment_stakes_penalty_and_idempotency(self):
        tz = zoneinfo.ZoneInfo("Asia/Kolkata")
        after_deadline = datetime(2026, 7, 13, 6, 5, tzinfo=tz)

        user = db.session.get(User, self.user_id)
        user.tier = "stakes"
        user.wallet_balance = Decimal("150.00")
        user.streak = 5
        db.session.commit()

        with patch("tasks.judgment_engine.datetime") as mock_dt:
            mock_dt.now.return_value = after_deadline
            mock_dt.combine = datetime.combine
            run_judgment()
            run_judgment()  # second tick must be idempotent

        db.session.refresh(user)
        self.assertEqual(user.streak, 0)
        self.assertEqual(user.wallet_balance, Decimal("50.00"))

        ledgers = PenaltyLedger.query.filter_by(user_id=self.user_id).all()
        self.assertEqual(len(ledgers), 1)
        self.assertEqual(ledgers[0].reason, "missed")
        self.assertEqual(ledgers[0].platform_cut + ledgers[0].charity_cut, ledgers[0].amount_deducted)

        penalties_resp = self.client.get("/api/wallet/penalties", headers=self.headers)
        self.assertEqual(penalties_resp.status_code, 200)
        self.assertEqual(len(penalties_resp.get_json()["penalties"]), 1)

    def test_judgment_mock_gps_overrides_valid_checkin(self):
        tz = zoneinfo.ZoneInfo("Asia/Kolkata")
        after_deadline = datetime(2026, 7, 13, 6, 5, tzinfo=tz)

        user = db.session.get(User, self.user_id)
        user.tier = "stakes"
        user.wallet_balance = Decimal("100.00")
        user.streak = 3
        db.session.add_all([
            CheckIn(
                user_id=self.user_id,
                schedule_id=self.schedule_id,
                lat=12.9716,
                lng=77.5946,
                is_mock=True,
                session_date=after_deadline.date(),
            ),
            CheckIn(
                user_id=self.user_id,
                schedule_id=self.schedule_id,
                lat=12.9716,
                lng=77.5946,
                is_mock=False,
                session_date=after_deadline.date(),
            ),
        ])
        db.session.commit()

        with patch("tasks.judgment_engine.datetime") as mock_dt:
            mock_dt.now.return_value = after_deadline
            mock_dt.combine = datetime.combine
            run_judgment()

        db.session.refresh(user)
        self.assertEqual(user.streak, 0)
        self.assertEqual(user.wallet_balance, Decimal("0.00"))
        ledger = PenaltyLedger.query.filter_by(user_id=self.user_id).first()
        self.assertIsNotNone(ledger)
        self.assertEqual(ledger.reason, "mock_gps")

    def test_free_mode_missed_resets_streak_without_deduction(self):
        tz = zoneinfo.ZoneInfo("Asia/Kolkata")
        after_deadline = datetime(2026, 7, 13, 6, 5, tzinfo=tz)

        user = db.session.get(User, self.user_id)
        user.tier = "free"
        user.wallet_balance = Decimal("200.00")
        user.streak = 4
        db.session.commit()

        with patch("tasks.judgment_engine.datetime") as mock_dt:
            mock_dt.now.return_value = after_deadline
            mock_dt.combine = datetime.combine
            run_judgment()

        db.session.refresh(user)
        self.assertEqual(user.streak, 0)
        self.assertEqual(user.wallet_balance, Decimal("200.00"))
        self.assertEqual(PenaltyLedger.query.filter_by(user_id=self.user_id).count(), 0)

    def test_create_order_validation_and_success(self):
        too_small = self.client.post(
            "/api/wallet/create_order",
            headers=self.headers,
            json={"amount": 0.5},
        )
        self.assertEqual(too_small.status_code, 400)

        with patch(
            "routes.wallet.create_order",
            return_value={"id": "order_abc", "amount": 1999, "currency": "INR"},
        ) as mock_create:
            ok = self.client.post(
                "/api/wallet/create_order",
                headers=self.headers,
                json={"amount": 19.99},
            )
            self.assertEqual(ok.status_code, 200)
            self.assertEqual(ok.get_json()["order_id"], "order_abc")
            mock_create.assert_called_once_with(1999, receipt=f"wallet_{self.user_id}")


if __name__ == "__main__":
    unittest.main()
