"""
Wallet routes: Razorpay order creation, payment verification, balance query.
"""
from decimal import Decimal, InvalidOperation, ROUND_HALF_UP
from flask import Blueprint, request, jsonify
from flask_jwt_extended import jwt_required, get_jwt_identity

from models import db, User, WalletTransaction, PenaltyLedger
from services.razorpay_service import create_order, fetch_order, verify_signature

wallet_bp = Blueprint("wallet", __name__)


@wallet_bp.get("/penalties")
@jwt_required()
def get_penalties():
    """Return recent penalty ledger deductions for the authenticated user."""
    user_id = int(get_jwt_identity())
    user = db.session.get(User, user_id)
    if not user:
        return jsonify({"error": "user not found"}), 404

    penalties = (
        PenaltyLedger.query
        .filter_by(user_id=user_id)
        .order_by(PenaltyLedger.created_at.desc())
        .limit(50)
        .all()
    )
    return jsonify({
        "penalties": [p.to_dict() for p in penalties],
    }), 200


@wallet_bp.get("/balance")
@jwt_required()
def get_balance():
    user_id = int(get_jwt_identity())
    user = db.session.get(User, user_id)
    if not user:
        return jsonify({"error": "user not found"}), 404

    transactions = (
        WalletTransaction.query
        .filter_by(user_id=user_id)
        .order_by(WalletTransaction.created_at.desc())
        .limit(50)
        .all()
    )
    return jsonify({
        "balance": float(user.wallet_balance),
        "transactions": [t.to_dict() for t in transactions],
    }), 200


@wallet_bp.post("/create_order")
@jwt_required()
def create_wallet_order():
    """Create a Razorpay order for wallet top-up."""
    user_id = int(get_jwt_identity())
    data = request.get_json(silent=True) or {}
    raw_amount = data.get("amount")  # rupees

    try:
        amount_dec = Decimal(str(raw_amount))
    except (InvalidOperation, TypeError, ValueError):
        return jsonify({"error": "amount must be a valid number"}), 400

    if amount_dec < Decimal("1"):
        return jsonify({"error": "amount must be at least ₹1"}), 400

    # Razorpay expects amount in paise
    amount_paise = int((amount_dec * Decimal("100")).quantize(Decimal("1"), rounding=ROUND_HALF_UP))
    try:
        order = create_order(amount_paise, receipt=f"wallet_{user_id}")
    except Exception as exc:
        return jsonify({"error": f"Failed to create order: {str(exc)}"}), 502

    return jsonify({
        "order_id": order["id"],
        "amount": order["amount"],
        "currency": order["currency"],
    }), 200


@wallet_bp.post("/verify_payment")
@jwt_required()
def verify_wallet_payment():
    """Verify Razorpay payment signature and credit wallet (idempotent per payment ID)."""
    user_id = int(get_jwt_identity())
    data = request.get_json(silent=True) or {}

    razorpay_order_id = data.get("razorpay_order_id")
    razorpay_payment_id = data.get("razorpay_payment_id")
    razorpay_signature = data.get("razorpay_signature")

    if not all([razorpay_order_id, razorpay_payment_id, razorpay_signature]):
        return jsonify({"error": "missing payment fields"}), 400

    if not verify_signature(razorpay_order_id, razorpay_payment_id, razorpay_signature):
        return jsonify({"error": "payment signature verification failed"}), 400

    # Prevent replay attacks / duplicate wallet credits for the same payment
    existing_tx = WalletTransaction.query.filter_by(
        razorpay_payment_id=razorpay_payment_id
    ).first()
    if existing_tx:
        return jsonify({"error": "payment already processed"}), 409

    # Fetch order amount from Razorpay to avoid client-side tampering
    user = db.session.get(User, user_id)
    if not user:
        return jsonify({"error": "user not found"}), 404

    try:
        order = fetch_order(razorpay_order_id)
        receipt = order.get("receipt")
        if receipt and receipt != f"wallet_{user_id}":
            return jsonify({"error": "order does not belong to current user"}), 403
        amount_dec = (Decimal(str(order.get("amount", 0))) / Decimal("100")).quantize(
            Decimal("0.01"), rounding=ROUND_HALF_UP
        )
    except Exception as e:
        return jsonify({"error": f"Failed to fetch order: {str(e)}"}), 400

    if amount_dec <= Decimal("0.00"):
        return jsonify({"error": "invalid amount"}), 400

    # Credit wallet
    user.wallet_balance = Decimal(str(user.wallet_balance or 0)) + amount_dec

    tx = WalletTransaction(
        user_id=user_id,
        amount=amount_dec,
        transaction_type="topup",
        razorpay_order_id=razorpay_order_id,
        razorpay_payment_id=razorpay_payment_id,
        notes="Wallet top-up via Razorpay",
    )
    db.session.add(tx)
    db.session.commit()

    return jsonify({
        "message": "wallet credited",
        "new_balance": float(user.wallet_balance),
    }), 200
