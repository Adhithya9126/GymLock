"""
SQLAlchemy models for GymLock.

Tables:
  users            — core user record
  schedules        — gym schedule + geofence definition
  app_blacklists   — per-user blocked apps
  check_ins        — GPS geofence arrivals (success proofs)
  bypass_events    — 60-second emergency bypass usages
  penalty_ledger   — financial deductions (Stakes Mode)
  wallet_transactions — all money movements
"""
from datetime import datetime, timezone
from sqlalchemy import (
    Column, Integer, String, Float, Boolean, DateTime,
    Date, ForeignKey, Numeric, Text, JSON, Enum as SAEnum
)
from sqlalchemy.orm import relationship
from flask_sqlalchemy import SQLAlchemy

db = SQLAlchemy()


def utcnow():
    return datetime.now(timezone.utc)


# ─────────────────────────────────────────────────────────────────────────────
# User
# ─────────────────────────────────────────────────────────────────────────────
class User(db.Model):
    __tablename__ = "users"

    id = Column(Integer, primary_key=True)
    email = Column(String(255), unique=True, nullable=False, index=True)
    password_hash = Column(String(255), nullable=False)
    # "free" | "stakes"
    tier = Column(SAEnum("free", "stakes", name="user_tier"), nullable=False, default="free")
    # Wallet balance in INR (paise stored as Numeric for precision)
    wallet_balance = Column(Numeric(10, 2), nullable=False, default=0.00)
    # Consecutive gym days
    streak = Column(Integer, nullable=False, default=0)
    # Firebase Cloud Messaging token for push notifications
    fcm_token = Column(String(512), nullable=True)
    created_at = Column(DateTime(timezone=True), default=utcnow, nullable=False)
    updated_at = Column(DateTime(timezone=True), default=utcnow, onupdate=utcnow, nullable=False)

    # Relationships
    schedules = relationship("Schedule", back_populates="user", cascade="all, delete-orphan")
    check_ins = relationship("CheckIn", back_populates="user", cascade="all, delete-orphan")
    bypass_events = relationship("BypassEvent", back_populates="user", cascade="all, delete-orphan")
    penalty_ledger = relationship("PenaltyLedger", back_populates="user", cascade="all, delete-orphan")
    wallet_transactions = relationship("WalletTransaction", back_populates="user", cascade="all, delete-orphan")

    def to_dict(self):
        return {
            "id": self.id,
            "email": self.email,
            "tier": self.tier,
            "wallet_balance": float(self.wallet_balance),
            "streak": self.streak,
        }


# ─────────────────────────────────────────────────────────────────────────────
# Schedule
# ─────────────────────────────────────────────────────────────────────────────
class Schedule(db.Model):
    __tablename__ = "schedules"

    id = Column(Integer, primary_key=True)
    user_id = Column(Integer, ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True)
    gym_name = Column(String(255), nullable=True)
    gym_lat = Column(Float, nullable=False)
    gym_lng = Column(Float, nullable=False)
    # JSON list of integers: [0=Mon, 1=Tue, ..., 6=Sun]
    active_days = Column(JSON, nullable=False, default=list)
    # "HH:MM" 24h strings stored; evaluated in CELERY_TIMEZONE (default Asia/Kolkata)
    lockdown_time = Column(String(5), nullable=False)   # e.g. "05:45"
    deadline_time = Column(String(5), nullable=False)   # e.g. "06:00"
    # Stakes Mode fields (only meaningful when user.tier == "stakes")
    penalty_amount = Column(Numeric(10, 2), nullable=True, default=0.00)
    is_active = Column(Boolean, nullable=False, default=True)
    created_at = Column(DateTime(timezone=True), default=utcnow, nullable=False)
    updated_at = Column(DateTime(timezone=True), default=utcnow, onupdate=utcnow, nullable=False)

    # Relationships
    user = relationship("User", back_populates="schedules")
    app_blacklists = relationship("AppBlacklist", back_populates="schedule", cascade="all, delete-orphan")
    check_ins = relationship("CheckIn", back_populates="schedule", cascade="all, delete-orphan")
    bypass_events = relationship("BypassEvent", back_populates="schedule", cascade="all, delete-orphan")
    penalty_ledger = relationship("PenaltyLedger", back_populates="schedule", cascade="all, delete-orphan")

    def to_dict(self):
        return {
            "id": self.id,
            "gym_name": self.gym_name,
            "gym_lat": self.gym_lat,
            "gym_lng": self.gym_lng,
            "active_days": self.active_days,
            "lockdown_time": self.lockdown_time,
            "deadline_time": self.deadline_time,
            "penalty_amount": float(self.penalty_amount or 0),
            "is_active": self.is_active,
        }


# ─────────────────────────────────────────────────────────────────────────────
# App Blacklist
# ─────────────────────────────────────────────────────────────────────────────
class AppBlacklist(db.Model):
    __tablename__ = "app_blacklists"

    id = Column(Integer, primary_key=True)
    schedule_id = Column(Integer, ForeignKey("schedules.id", ondelete="CASCADE"), nullable=False, index=True)
    user_id = Column(Integer, ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True)
    package_name = Column(String(255), nullable=False)   # e.g. "com.instagram.android"
    app_label = Column(String(255), nullable=True)        # human-readable name

    schedule = relationship("Schedule", back_populates="app_blacklists")

    def to_dict(self):
        return {
            "id": self.id,
            "package_name": self.package_name,
            "app_label": self.app_label,
        }


# ─────────────────────────────────────────────────────────────────────────────
# Check-In (GPS geofence entry event — the success proof)
# ─────────────────────────────────────────────────────────────────────────────
class CheckIn(db.Model):
    __tablename__ = "check_ins"

    id = Column(Integer, primary_key=True)
    user_id = Column(Integer, ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True)
    schedule_id = Column(Integer, ForeignKey("schedules.id", ondelete="CASCADE"), nullable=False)
    checked_in_at = Column(DateTime(timezone=True), default=utcnow, nullable=False)
    lat = Column(Float, nullable=False)
    lng = Column(Float, nullable=False)
    # Anti-cheat: was this a mock/fake GPS location?
    is_mock = Column(Boolean, nullable=False, default=False)
    # Prevents duplicate streak increments across judgment engine ticks
    streak_awarded = Column(Boolean, nullable=False, default=False)
    # The workout date this check-in applies to (for deduplication)
    session_date = Column(Date, nullable=False, index=True)

    user = relationship("User", back_populates="check_ins")
    schedule = relationship("Schedule", back_populates="check_ins")

    def to_dict(self):
        return {
            "id": self.id,
            "checked_in_at": self.checked_in_at.isoformat(),
            "lat": self.lat,
            "lng": self.lng,
            "is_mock": self.is_mock,
            "session_date": self.session_date.isoformat(),
        }


# ─────────────────────────────────────────────────────────────────────────────
# Bypass Event (60-second hold unlock)
# ─────────────────────────────────────────────────────────────────────────────
class BypassEvent(db.Model):
    __tablename__ = "bypass_events"

    id = Column(Integer, primary_key=True)
    user_id = Column(Integer, ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True)
    schedule_id = Column(Integer, ForeignKey("schedules.id", ondelete="CASCADE"), nullable=False)
    used_at = Column(DateTime(timezone=True), default=utcnow, nullable=False)
    session_date = Column(Date, nullable=False)

    user = relationship("User", back_populates="bypass_events")
    schedule = relationship("Schedule", back_populates="bypass_events")

    def to_dict(self):
        return {
            "id": self.id,
            "schedule_id": self.schedule_id,
            "used_at": self.used_at.isoformat(),
            "session_date": self.session_date.isoformat(),
        }


# ─────────────────────────────────────────────────────────────────────────────
# Penalty Ledger (Stakes Mode deductions)
# ─────────────────────────────────────────────────────────────────────────────
class PenaltyLedger(db.Model):
    __tablename__ = "penalty_ledger"

    id = Column(Integer, primary_key=True)
    user_id = Column(Integer, ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True)
    schedule_id = Column(Integer, ForeignKey("schedules.id", ondelete="CASCADE"), nullable=False)
    session_date = Column(Date, nullable=False)
    amount_deducted = Column(Numeric(10, 2), nullable=False)
    # 15% to platform revenue
    platform_cut = Column(Numeric(10, 2), nullable=False)
    # 85% to anti-charity pool
    charity_cut = Column(Numeric(10, 2), nullable=False)
    # "missed" | "mock_gps"
    reason = Column(SAEnum("missed", "mock_gps", name="penalty_reason"), nullable=False, default="missed")
    created_at = Column(DateTime(timezone=True), default=utcnow, nullable=False)

    user = relationship("User", back_populates="penalty_ledger")
    schedule = relationship("Schedule", back_populates="penalty_ledger")

    def to_dict(self):
        return {
            "id": self.id,
            "session_date": self.session_date.isoformat(),
            "amount_deducted": float(self.amount_deducted),
            "platform_cut": float(self.platform_cut),
            "charity_cut": float(self.charity_cut),
            "reason": self.reason,
            "created_at": self.created_at.isoformat(),
        }


# ─────────────────────────────────────────────────────────────────────────────
# Wallet Transaction
# ─────────────────────────────────────────────────────────────────────────────
class WalletTransaction(db.Model):
    __tablename__ = "wallet_transactions"

    id = Column(Integer, primary_key=True)
    user_id = Column(Integer, ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True)
    amount = Column(Numeric(10, 2), nullable=False)
    # "topup" | "penalty"
    transaction_type = Column(
        SAEnum("topup", "penalty", name="wallet_tx_type"), nullable=False
    )
    razorpay_order_id = Column(String(255), nullable=True)
    razorpay_payment_id = Column(String(255), nullable=True, index=True)
    notes = Column(Text, nullable=True)
    created_at = Column(DateTime(timezone=True), default=utcnow, nullable=False)

    user = relationship("User", back_populates="wallet_transactions")

    def to_dict(self):
        return {
            "id": self.id,
            "amount": float(self.amount),
            "type": self.transaction_type,
            "razorpay_order_id": self.razorpay_order_id,
            "notes": self.notes,
            "created_at": self.created_at.isoformat(),
        }
