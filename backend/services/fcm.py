"""
Firebase Cloud Messaging service wrapper.
"""
import logging
import os
import firebase_admin
from firebase_admin import credentials, messaging
from flask import current_app, has_app_context

from config import active_config

logger = logging.getLogger(__name__)
_initialized = False


def _get_cred_path() -> str:
    if has_app_context():
        return current_app.config.get("FIREBASE_CREDENTIALS_PATH", "")
    return active_config.FIREBASE_CREDENTIALS_PATH


def _init_firebase():
    global _initialized
    if _initialized:
        return
    cred_path = _get_cred_path()
    if not cred_path:
        logger.warning("FIREBASE_CREDENTIALS_PATH not set — FCM disabled.")
        return
    if not os.path.isfile(cred_path):
        logger.warning("Firebase credentials file not found at '%s' — FCM disabled.", cred_path)
        return
    try:
        cred = credentials.Certificate(cred_path)
        firebase_admin.initialize_app(cred)
        _initialized = True
    except Exception as exc:
        logger.error("Firebase init failed: %s — FCM disabled.", exc)


def send_notification(fcm_token: str, title: str, body: str, data: dict = None) -> bool:
    """
    Send an FCM push notification to a single device token.

    Returns True on success, False on failure.
    """
    _init_firebase()
    if not _initialized or not fcm_token:
        return False

    message = messaging.Message(
        token=fcm_token,
        notification=messaging.Notification(title=title, body=body),
        data={k: str(v) for k, v in (data or {}).items()},
        android=messaging.AndroidConfig(
            priority="high",
            notification=messaging.AndroidNotification(
                sound="default",
                channel_id="gymlock_alerts",
            ),
        ),
    )
    try:
        result = messaging.send(message)
        logger.info("FCM sent: %s → %s", result, fcm_token[:20])
        return True
    except Exception as exc:
        logger.error("FCM send failed for token %s: %s", fcm_token[:20], exc)
        return False
