"""
Razorpay service wrapper.
"""
import hmac
import hashlib
import razorpay
from flask import current_app, has_app_context

from config import active_config


def _get_credentials() -> tuple[str, str]:
    if has_app_context():
        return (
            current_app.config.get("RAZORPAY_KEY_ID", ""),
            current_app.config.get("RAZORPAY_KEY_SECRET", ""),
        )
    return active_config.RAZORPAY_KEY_ID, active_config.RAZORPAY_KEY_SECRET


def _get_client() -> razorpay.Client:
    key_id, key_secret = _get_credentials()
    if not key_id or not key_secret:
        raise RuntimeError("Razorpay credentials are not configured")
    return razorpay.Client(auth=(key_id, key_secret))


def create_order(amount_paise: int, receipt: str = "gymlock_order") -> dict:
    """Create a Razorpay order. amount_paise is in the smallest currency unit (paise)."""
    client = _get_client()
    return client.order.create({
        "amount": amount_paise,
        "currency": "INR",
        "receipt": receipt,
        "payment_capture": 1,
    })


def verify_signature(order_id: str, payment_id: str, signature: str) -> bool:
    """
    Verify Razorpay payment signature to prevent client-side tampering.
    See: https://razorpay.com/docs/payments/server-integration/python/
    """
    _, raw_secret = _get_credentials()
    if not raw_secret:
        return False
    key_secret = raw_secret.encode("utf-8")
    message = f"{order_id}|{payment_id}".encode("utf-8")
    expected = hmac.new(key_secret, message, hashlib.sha256).hexdigest()
    return hmac.compare_digest(expected, signature)


def fetch_order(order_id: str) -> dict:
    """Fetch an order by ID from Razorpay."""
    client = _get_client()
    return client.order.fetch(order_id)
