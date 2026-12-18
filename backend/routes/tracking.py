"""
Tracking routes: GPS check-in and emergency bypass logging.
"""
from datetime import datetime, date
from math import radians, sin, cos, sqrt, atan2
import zoneinfo

from sqlalchemy import func
from flask import Blueprint, request, jsonify, current_app
from flask_jwt_extended import jwt_required, get_jwt_identity

from models import db, CheckIn, BypassEvent, Schedule, User, PenaltyLedger
from services.fcm import send_notification

tracking_bp = Blueprint("tracking", __name__)


def _today_in_tz() -> date:
    tz = zoneinfo.ZoneInfo(current_app.config.get("CELERY_TIMEZONE", "Asia/Kolkata"))
    return datetime.now(tz).date()


def _haversine_meters(lat1: float, lng1: float, lat2: float, lng2: float) -> float:
    """Returns distance in meters between two GPS coordinates."""
    r = 6_371_000  # Earth radius in metres
    phi1, phi2 = radians(lat1), radians(lat2)
    dphi = radians(lat2 - lat1)
    dlambda = radians(lng2 - lng1)
    a = sin(dphi / 2) ** 2 + cos(phi1) * cos(phi2) * sin(dlambda / 2) ** 2
    return 2 * r * atan2(sqrt(a), sqrt(1 - a))


@tracking_bp.post("/checkin")
@jwt_required()
def checkin():
    """
    Called by the Android app when the user enters the geofence (or when
    mock GPS is detected — in which case is_mock=True).

    Default-deny: if is_mock is True the judgment engine will still mark this
    session as FAILED.
    """
    user_id = int(get_jwt_identity())
    user = db.session.get(User, user_id)
    if not user:
        return jsonify({"error": "user not found"}), 404

    data = request.get_json(silent=True) or {}
    raw_lat = data.get("lat")
    raw_lng = data.get("lng")
    is_mock = bool(data.get("is_mock", False))
    schedule_id = data.get("schedule_id")

    if raw_lat is None or raw_lng is None or not schedule_id:
        return jsonify({"error": "lat, lng, and schedule_id are required"}), 400

    try:
        lat = float(raw_lat)
        lng = float(raw_lng)
    except (TypeError, ValueError):
        return jsonify({"error": "lat and lng must be valid numbers"}), 400

    if not (-90.0 <= lat <= 90.0) or not (-180.0 <= lng <= 180.0):
        return jsonify({"error": "lat must be in [-90, 90] and lng in [-180, 180]"}), 400

    schedule = Schedule.query.filter_by(id=schedule_id, user_id=user_id, is_active=True).first()
    if not schedule:
        return jsonify({"error": "schedule not found"}), 404

    today = _today_in_tz()
    geofence_radius = current_app.config["GEOFENCE_RADIUS_METERS"]

    # Validate physical position (unless mock — mock immediately fails)
    if not is_mock:
        distance = _haversine_meters(lat, lng, schedule.gym_lat, schedule.gym_lng)
        if distance > geofence_radius:
            return jsonify({
                "error": "not within geofence",
                "distance_meters": round(distance, 2)
            }), 422

    # Prevent duplicate valid check-ins for same session date
    existing = CheckIn.query.filter_by(
        user_id=user_id,
        schedule_id=schedule_id,
        session_date=today,
        is_mock=False,
    ).first()
    if existing and not is_mock:
        return jsonify({"message": "already checked in for today"}), 200

    record = CheckIn(
        user_id=user_id,
        schedule_id=schedule_id,
        lat=lat,
        lng=lng,
        is_mock=is_mock,
        session_date=today,
    )
    db.session.add(record)

    # Mock GPS: immediately trigger failure notification
    if is_mock and user.fcm_token:
        send_notification(
            user.fcm_token,
            title="🚨 Mock GPS Detected",
            body="Fake location detected. This session is marked as FAILED.",
            data={"event": "mock_gps_detected"},
        )

    db.session.commit()
    return jsonify(record.to_dict()), 201


@tracking_bp.post("/bypass_used")
@jwt_required()
def bypass_used():
    """
    Called by the Android app after the user successfully completes the
    60-second button hold. Records the bypass but does NOT clear penalties.
    """
    user_id = int(get_jwt_identity())
    data = request.get_json(silent=True) or {}
    schedule_id = data.get("schedule_id")

    if not schedule_id:
        return jsonify({"error": "schedule_id is required"}), 400

    Schedule.query.filter_by(id=schedule_id, user_id=user_id, is_active=True).first_or_404()

    today = _today_in_tz()
    event = BypassEvent(
        user_id=user_id,
        schedule_id=schedule_id,
        session_date=today,
    )
    db.session.add(event)
    db.session.commit()
    return jsonify({"message": "bypass recorded", "session_date": today.isoformat()}), 201


@tracking_bp.get("/checkins")
@jwt_required()
def list_checkins():
    """Return recent check-in records for the authenticated user."""
    user_id = int(get_jwt_identity())
    records = (
        CheckIn.query
        .filter_by(user_id=user_id)
        .order_by(CheckIn.checked_in_at.desc())
        .limit(50)
        .all()
    )
    return jsonify([r.to_dict() for r in records]), 200


@tracking_bp.get("/bypasses")
@jwt_required()
def list_bypasses():
    """Return recent emergency bypass events for the authenticated user."""
    user_id = int(get_jwt_identity())
    events = (
        BypassEvent.query
        .filter_by(user_id=user_id)
        .order_by(BypassEvent.used_at.desc())
        .limit(50)
        .all()
    )
    return jsonify([e.to_dict() for e in events]), 200


@tracking_bp.get("/stats")
@jwt_required()
def get_stats():
    """Return aggregated workout accountability stats for the authenticated user."""
    user_id = int(get_jwt_identity())
    user = db.session.get(User, user_id)
    if not user:
        return jsonify({"error": "user not found"}), 404

    active_schedules = Schedule.query.filter_by(user_id=user_id, is_active=True).count()
    valid_checkins = CheckIn.query.filter_by(user_id=user_id, is_mock=False).count()
    mock_attempts = CheckIn.query.filter_by(user_id=user_id, is_mock=True).count()
    total_bypasses = BypassEvent.query.filter_by(user_id=user_id).count()
    total_penalties = (
        db.session.query(func.coalesce(func.sum(PenaltyLedger.amount_deducted), 0))
        .filter_by(user_id=user_id)
        .scalar()
    )

    return jsonify({
        "streak": user.streak,
        "tier": user.tier,
        "wallet_balance": float(user.wallet_balance),
        "active_schedules": active_schedules,
        "valid_checkins": valid_checkins,
        "mock_attempts": mock_attempts,
        "total_bypasses": total_bypasses,
        "total_penalties_inr": float(total_penalties),
    }), 200
