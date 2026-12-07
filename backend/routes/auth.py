"""
Auth routes: register, login, profile, FCM token update, tier update.
"""
import re
import bcrypt
from flask import Blueprint, request, jsonify
from flask_jwt_extended import create_access_token, jwt_required, get_jwt_identity

from models import db, User

auth_bp = Blueprint("auth", __name__)

_EMAIL_RE = re.compile(r"^[^@\s]+@[^@\s]+\.[^@\s]+$")


@auth_bp.post("/register")
def register():
    data = request.get_json(silent=True) or {}
    email = (data.get("email") or "").strip().lower()
    password = data.get("password") or ""

    if not email or not password:
        return jsonify({"error": "email and password are required"}), 400
    if not _EMAIL_RE.match(email):
        return jsonify({"error": "invalid email address"}), 400
    if len(password) < 8:
        return jsonify({"error": "password must be at least 8 characters"}), 400
    if User.query.filter_by(email=email).first():
        return jsonify({"error": "email already registered"}), 409

    password_hash = bcrypt.hashpw(password.encode(), bcrypt.gensalt()).decode()
    user = User(email=email, password_hash=password_hash)
    db.session.add(user)
    db.session.commit()

    token = create_access_token(identity=str(user.id))
    return jsonify({"token": token, "user": user.to_dict()}), 201


@auth_bp.post("/login")
def login():
    data = request.get_json(silent=True) or {}
    email = (data.get("email") or "").strip().lower()
    password = data.get("password") or ""

    if not email or not password:
        return jsonify({"error": "email and password are required"}), 400

    user = User.query.filter_by(email=email).first()
    if not user or not bcrypt.checkpw(password.encode(), user.password_hash.encode()):
        return jsonify({"error": "invalid credentials"}), 401

    token = create_access_token(identity=str(user.id))
    return jsonify({"token": token, "user": user.to_dict()}), 200


@auth_bp.get("/me")
@jwt_required()
def get_me():
    user_id = int(get_jwt_identity())
    user = db.session.get(User, user_id)
    if not user:
        return jsonify({"error": "user not found"}), 404
    return jsonify({"user": user.to_dict()}), 200


@auth_bp.put("/fcm_token")
@jwt_required()
def update_fcm_token():
    user_id = int(get_jwt_identity())
    data = request.get_json(silent=True) or {}
    token = (data.get("fcm_token") or "").strip()
    if not token:
        return jsonify({"error": "fcm_token is required"}), 400

    user = db.session.get(User, user_id)
    if not user:
        return jsonify({"error": "user not found"}), 404

    user.fcm_token = token
    db.session.commit()
    return jsonify({"message": "FCM token updated"}), 200


@auth_bp.put("/tier")
@jwt_required()
def update_tier():
    """Allow user to opt into Stakes Mode."""
    user_id = int(get_jwt_identity())
    data = request.get_json(silent=True) or {}
    new_tier = data.get("tier")
    if new_tier not in ("free", "stakes"):
        return jsonify({"error": "tier must be 'free' or 'stakes'"}), 400

    user = db.session.get(User, user_id)
    if not user:
        return jsonify({"error": "user not found"}), 404

    user.tier = new_tier
    db.session.commit()
    return jsonify({"message": f"tier updated to {new_tier}", "user": user.to_dict()}), 200
