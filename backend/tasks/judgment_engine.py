"""
Celery Judgment Engine — Default-Deny Architecture.

Runs every 60 seconds via Celery Beat. Evaluates all active schedules and
applies penalties for any session where NO valid check-in was received by
Deadline Time + 1 minute. "Default-Deny" means the server assumes failure
unless a check-in record exists — airplane mode and mock GPS both result
in the same failure state.
"""
import logging
from datetime import date, datetime, timedelta, time as dt_time
from decimal import Decimal, ROUND_HALF_UP
import zoneinfo

from celery import Celery
from flask import current_app, has_app_context

from config import active_config
from models import db, User, Schedule, CheckIn, PenaltyLedger, WalletTransaction
from services.fcm import send_notification

logger = logging.getLogger(__name__)


def _cfg(key: str, default=None):
    if has_app_context():
        return current_app.config.get(key, default)
    return getattr(active_config, key, default)


def make_celery(app):
    celery = Celery(
        app.import_name,
        broker=app.config["CELERY_BROKER_URL"],
        backend=app.config["CELERY_RESULT_BACKEND"],
    )
    celery.conf.update(app.config)
    celery.conf.beat_schedule = {
        "judgment-engine-every-minute": {
            "task": "tasks.judgment_engine.run_judgment",
            "schedule": 60.0,  # every 60 seconds
        }
    }
    celery.conf.timezone = app.config.get("CELERY_TIMEZONE", "Asia/Kolkata")

    # Push Flask app context into Celery workers
    class ContextTask(celery.Task):
        def __call__(self, *args, **kwargs):
            with app.app_context():
                return self.run(*args, **kwargs)

    celery.Task = ContextTask
    return celery


def _parse_time(time_str: str) -> dt_time:
    h, m = map(int, time_str.split(":"))
    return dt_time(h, m)


def _deadline_datetime(today: date, deadline_time_str: str, tz: zoneinfo.ZoneInfo) -> datetime:
    t = _parse_time(deadline_time_str)
    return datetime.combine(today, t, tzinfo=tz)


def _apply_penalty(user: User, schedule: Schedule, today: date, reason: str):
    """
    Stakes Mode: deduct penalty_amount from wallet, split into platform &
    charity cuts, reset streak, log to PenaltyLedger and WalletTransaction, send FCM.
    Free Mode: reset streak, send FCM informational push.
    """
    platform_pct = Decimal(str(_cfg("PLATFORM_REVENUE_PCT", 0.15)))
    user.streak = 0

    if user.tier == "stakes" and schedule.penalty_amount and schedule.penalty_amount > 0:
        penalty = Decimal(str(schedule.penalty_amount))
        current_balance = Decimal(str(user.wallet_balance or 0))

        # Clamp deduction to available balance
        actual_deduction = min(penalty, current_balance).quantize(
            Decimal("0.01"), rounding=ROUND_HALF_UP
        )
        platform_cut = (actual_deduction * platform_pct).quantize(
            Decimal("0.01"), rounding=ROUND_HALF_UP
        )
        # Compute charity_cut as remainder so platform_cut + charity_cut == actual_deduction
        charity_cut = actual_deduction - platform_cut

        user.wallet_balance = current_balance - actual_deduction

        ledger = PenaltyLedger(
            user_id=user.id,
            schedule_id=schedule.id,
            session_date=today,
            amount_deducted=actual_deduction,
            platform_cut=platform_cut,
            charity_cut=charity_cut,
            reason=reason,
        )
        db.session.add(ledger)

        tx = WalletTransaction(
            user_id=user.id,
            amount=-actual_deduction,
            transaction_type="penalty",
            notes=f"Missed workout — {reason}. ₹{actual_deduction} deducted.",
        )
        db.session.add(tx)

        if user.fcm_token:
            send_notification(
                user.fcm_token,
                title="💸 Penalty Applied",
                body=(
                    f"You missed today's workout. ₹{actual_deduction:.2f} deducted. "
                    f"Remaining balance: ₹{float(user.wallet_balance):.2f}"
                ),
                data={
                    "event": "penalty_applied",
                    "amount": str(actual_deduction),
                    "reason": reason,
                },
            )

    else:
        # Free mode (or zero-penalty stakes): streak reset + notification
        if user.fcm_token:
            send_notification(
                user.fcm_token,
                title="🔒 Lockdown Active",
                body="You missed today's gym window. App block is active.",
                data={"event": "lockdown_active", "reason": reason},
            )


def run_judgment():
    """
    The core judgment function. Called by Celery Beat every minute.
    """
    tz = zoneinfo.ZoneInfo(_cfg("CELERY_TIMEZONE", "Asia/Kolkata"))
    now = datetime.now(tz)
    today = now.date()
    today_weekday = today.weekday()  # 0=Mon … 6=Sun

    try:
        schedules = Schedule.query.filter_by(is_active=True).all()
    except Exception as exc:
        logger.error("Judgment engine DB query failed: %s", exc)
        return

    processed = 0
    for schedule in schedules:
        active_days = schedule.active_days or []
        if today_weekday not in active_days:
            continue

        deadline_dt = _deadline_datetime(today, schedule.deadline_time, tz)
        evaluation_threshold = deadline_dt + timedelta(minutes=1)

        if now < evaluation_threshold:
            # Window not yet expired — skip
            continue

        # Check if there is already a penalty for today (idempotency)
        already_penalized = PenaltyLedger.query.filter_by(
            user_id=schedule.user_id,
            schedule_id=schedule.id,
            session_date=today,
        ).first()
        if already_penalized:
            continue

        # Anti-cheat: any mock GPS check-in for this session forces failure
        mock_checkin = CheckIn.query.filter_by(
            user_id=schedule.user_id,
            schedule_id=schedule.id,
            session_date=today,
            is_mock=True,
        ).first()

        if not mock_checkin:
            # Look for a valid (non-mock) check-in
            valid_checkin = CheckIn.query.filter_by(
                user_id=schedule.user_id,
                schedule_id=schedule.id,
                session_date=today,
                is_mock=False,
            ).first()

            if valid_checkin:
                if not valid_checkin.streak_awarded:
                    user = db.session.get(User, schedule.user_id)
                    if user:
                        user.streak = (user.streak or 0) + 1
                    valid_checkin.streak_awarded = True
                    db.session.commit()
                continue

        # ── FAILURE PATH ─────────────────────────────────────────────────────
        user = db.session.get(User, schedule.user_id)
        if not user:
            continue

        reason = "mock_gps" if mock_checkin else "missed"

        _apply_penalty(user, schedule, today, reason)
        db.session.commit()
        processed += 1
        logger.info(
            "Judgment: user_id=%s schedule_id=%s date=%s reason=%s",
            user.id, schedule.id, today, reason,
        )

    logger.info("Judgment engine run complete. Failures processed: %d", processed)

