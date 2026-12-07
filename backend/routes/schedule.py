"""
Schedule routes with 12-hour edit/delete lock enforcement.
"""
from datetime import datetime, timedelta, time as dt_time
from decimal import Decimal, InvalidOperation
import re
import zoneinfo
from flask import Blueprint, request, jsonify, current_app
from flask_jwt_extended import jwt_required, get_jwt_identity

from models import db, Schedule, AppBlacklist

schedule_bp = Blueprint("schedule", __name__)

_TIME_RE = re.compile(r"^\d{2}:\d{2}$")


def _parse_time(time_str: str) -> dt_time:
    """Parse 'HH:MM' string to a time object."""
    if not isinstance(time_str, str) or not _TIME_RE.match(time_str):
        raise ValueError("time must be in 'HH:MM' format")
    h, m = map(int, time_str.split(":"))
    return dt_time(h, m)


def _validate_coordinates(lat, lng) -> tuple[float, float]:
    try:
        lat_f = float(lat)
        lng_f = float(lng)
    except (TypeError, ValueError) as exc:
        raise ValueError("gym_lat and gym_lng must be valid numbers") from exc
    if not (-90.0 <= lat_f <= 90.0) or not (-180.0 <= lng_f <= 180.0):
        raise ValueError("gym_lat must be in [-90, 90] and gym_lng in [-180, 180]")
    return lat_f, lng_f


def _validate_active_days(days) -> list[int]:
    if not isinstance(days, list) or not days:
        raise ValueError("active_days must be a non-empty list of weekday integers (0-6)")
    cleaned = []
    for d in days:
        if isinstance(d, bool) or not isinstance(d, int) or not (0 <= d <= 6):
            raise ValueError("active_days entries must be integers from 0 (Mon) to 6 (Sun)")
        if d not in cleaned:
            cleaned.append(d)
    return cleaned


def _validate_penalty_amount(value) -> Decimal:
    try:
        amount = Decimal(str(value if value is not None else "0.00"))
    except (InvalidOperation, ValueError) as exc:
        raise ValueError("penalty_amount must be a valid number") from exc
    if amount < 0:
        raise ValueError("penalty_amount must be non-negative")
    return amount


def _next_occurrence(active_days: list[int], t: dt_time) -> datetime:
    """
    Find the next datetime when this schedule is active.
    active_days: list of weekday ints (0=Mon ... 6=Sun)
    """
    tz = zoneinfo.ZoneInfo(current_app.config.get("CELERY_TIMEZONE", "Asia/Kolkata"))
    now = datetime.now(tz)
    for delta in range(8):
        candidate_date = now.date() + timedelta(days=delta)
        if candidate_date.weekday() in active_days:
            candidate_dt = datetime.combine(
                candidate_date, t, tzinfo=tz
            )
            if candidate_dt > now:
                return candidate_dt
    return None


def _check_12h_lock(schedule: Schedule) -> bool:
    """
    Returns True (locked) if current time is within 12 hours of the next lockdown.
    """
    lock_hours = current_app.config["SCHEDULE_LOCK_HOURS"]
    lockdown_t = _parse_time(schedule.lockdown_time)
    next_lockdown = _next_occurrence(schedule.active_days or [], lockdown_t)
    if not next_lockdown:
        return False
    tz = zoneinfo.ZoneInfo(current_app.config.get("CELERY_TIMEZONE", "Asia/Kolkata"))
    now = datetime.now(tz)
    return now >= (next_lockdown - timedelta(hours=lock_hours))


# ── CRUD ─────────────────────────────────────────────────────────────────────

@schedule_bp.get("/schedules")
@jwt_required()
def list_schedules():
    user_id = int(get_jwt_identity())
    schedules = Schedule.query.filter_by(user_id=user_id, is_active=True).all()
    return jsonify([s.to_dict() for s in schedules]), 200


@schedule_bp.post("/schedules")
@jwt_required()
def create_schedule():
    user_id = int(get_jwt_identity())
    data = request.get_json(silent=True) or {}

    required = ("gym_lat", "gym_lng", "active_days", "lockdown_time", "deadline_time")
    for field in required:
        if field not in data:
            return jsonify({"error": f"'{field}' is required"}), 400

    try:
        gym_lat, gym_lng = _validate_coordinates(data["gym_lat"], data["gym_lng"])
        active_days = _validate_active_days(data["active_days"])
        lockdown_t = _parse_time(data["lockdown_time"])
        deadline_t = _parse_time(data["deadline_time"])
        if lockdown_t >= deadline_t:
            return jsonify({"error": "lockdown_time must be earlier than deadline_time"}), 400
        penalty_amount = _validate_penalty_amount(data.get("penalty_amount", 0.00))
    except ValueError as exc:
        return jsonify({"error": str(exc)}), 400

    schedule = Schedule(
        user_id=user_id,
        gym_name=data.get("gym_name"),
        gym_lat=gym_lat,
        gym_lng=gym_lng,
        active_days=active_days,
        lockdown_time=data["lockdown_time"],
        deadline_time=data["deadline_time"],
        penalty_amount=penalty_amount,
    )
    db.session.add(schedule)
    db.session.commit()
    return jsonify(schedule.to_dict()), 201


@schedule_bp.put("/schedules/<int:schedule_id>")
@jwt_required()
def update_schedule(schedule_id: int):
    user_id = int(get_jwt_identity())
    schedule = Schedule.query.filter_by(
        id=schedule_id, user_id=user_id, is_active=True
    ).first_or_404()

    if _check_12h_lock(schedule):
        return jsonify({
            "error": "Schedule is locked. Cannot edit within 12 hours of the next lockdown time."
        }), 403

    data = request.get_json(silent=True) or {}
    try:
        if "gym_lat" in data or "gym_lng" in data:
            lat, lng = _validate_coordinates(
                data.get("gym_lat", schedule.gym_lat),
                data.get("gym_lng", schedule.gym_lng),
            )
            schedule.gym_lat = lat
            schedule.gym_lng = lng
        if "active_days" in data:
            schedule.active_days = _validate_active_days(data["active_days"])
        if "lockdown_time" in data or "deadline_time" in data:
            new_lockdown = data.get("lockdown_time", schedule.lockdown_time)
            new_deadline = data.get("deadline_time", schedule.deadline_time)
            if _parse_time(new_lockdown) >= _parse_time(new_deadline):
                return jsonify({"error": "lockdown_time must be earlier than deadline_time"}), 400
            schedule.lockdown_time = new_lockdown
            schedule.deadline_time = new_deadline
        if "penalty_amount" in data:
            schedule.penalty_amount = _validate_penalty_amount(data["penalty_amount"])
        if "gym_name" in data:
            schedule.gym_name = data["gym_name"]
    except ValueError as exc:
        return jsonify({"error": str(exc)}), 400

    db.session.commit()
    return jsonify(schedule.to_dict()), 200


@schedule_bp.delete("/schedules/<int:schedule_id>")
@jwt_required()
def delete_schedule(schedule_id: int):
    user_id = int(get_jwt_identity())
    schedule = Schedule.query.filter_by(
        id=schedule_id, user_id=user_id, is_active=True
    ).first_or_404()

    if _check_12h_lock(schedule):
        return jsonify({
            "error": "Schedule is locked. Cannot delete within 12 hours of the next lockdown time."
        }), 403

    schedule.is_active = False   # soft delete
    db.session.commit()
    return jsonify({"message": "schedule deleted"}), 200


# ── Blacklist management ──────────────────────────────────────────────────────

@schedule_bp.get("/schedules/<int:schedule_id>/blacklist")
@jwt_required()
def get_blacklist(schedule_id: int):
    user_id = int(get_jwt_identity())
    Schedule.query.filter_by(id=schedule_id, user_id=user_id, is_active=True).first_or_404()
    apps = AppBlacklist.query.filter_by(schedule_id=schedule_id, user_id=user_id).all()
    return jsonify([a.to_dict() for a in apps]), 200


@schedule_bp.post("/schedules/<int:schedule_id>/blacklist")
@jwt_required()
def set_blacklist(schedule_id: int):
    """Bulk-replace the blacklisted apps for this schedule."""
    user_id = int(get_jwt_identity())
    Schedule.query.filter_by(id=schedule_id, user_id=user_id, is_active=True).first_or_404()

    data = request.get_json(silent=True) or {}
    apps = data.get("apps", [])  # [{package_name, app_label}]
    if not isinstance(apps, list):
        return jsonify({"error": "'apps' must be a list"}), 400

    seen_packages = set()
    entries = []
    for app in apps:
        if not isinstance(app, dict) or not isinstance(app.get("package_name"), str):
            return jsonify({"error": "each app entry must include a valid 'package_name'"}), 400
        pkg = app["package_name"].strip()
        if not pkg:
            return jsonify({"error": "package_name cannot be empty"}), 400
        if pkg in seen_packages:
            continue
        seen_packages.add(pkg)
        entries.append(
            AppBlacklist(
                schedule_id=schedule_id,
                user_id=user_id,
                package_name=pkg,
                app_label=app.get("app_label"),
            )
        )

    # Wipe old entries and re-insert
    AppBlacklist.query.filter_by(schedule_id=schedule_id, user_id=user_id).delete()
    for entry in entries:
        db.session.add(entry)

    db.session.commit()
    updated = AppBlacklist.query.filter_by(schedule_id=schedule_id, user_id=user_id).all()
    return jsonify([a.to_dict() for a in updated]), 200
