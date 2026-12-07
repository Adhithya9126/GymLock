"""
Flask application factory.
"""
from flask import Flask, jsonify
from flask_jwt_extended import JWTManager
from flask_migrate import Migrate

from config import active_config
from models import db


def create_app(config=None):
    app = Flask(__name__)
    app.config.from_object(config or active_config)

    # ── Extensions ───────────────────────────────────────────────────────────
    db.init_app(app)
    Migrate(app, db)
    JWTManager(app)

    # ── Blueprints ────────────────────────────────────────────────────────────
    from routes.auth import auth_bp
    from routes.schedule import schedule_bp
    from routes.tracking import tracking_bp
    from routes.wallet import wallet_bp

    app.register_blueprint(auth_bp, url_prefix="/api/auth")
    app.register_blueprint(schedule_bp, url_prefix="/api")
    app.register_blueprint(tracking_bp, url_prefix="/api")
    app.register_blueprint(wallet_bp, url_prefix="/api/wallet")

    # ── JSON Error Handlers ───────────────────────────────────────────────────
    @app.errorhandler(400)
    def handle_bad_request(err):
        return jsonify({"error": getattr(err, "description", "bad request")}), 400

    @app.errorhandler(404)
    def handle_not_found(_err):
        return jsonify({"error": "resource not found"}), 404

    @app.errorhandler(405)
    def handle_method_not_allowed(_err):
        return jsonify({"error": "method not allowed"}), 405

    @app.errorhandler(500)
    def handle_internal_error(_err):
        return jsonify({"error": "internal server error"}), 500

    # ── Root / Health ─────────────────────────────────────────────────────────
    @app.get("/")
    def index():
        return {
            "app": "GymLock API",
            "status": "running",
            "endpoints": {
                "health": "/health",
                "auth": "/api/auth",
                "schedules": "/api/schedules",
                "tracking": "/api/checkin",
                "wallet": "/api/wallet",
            },
        }, 200

    @app.get("/health")
    def health():
        return {"status": "ok"}, 200

    return app


if __name__ == "__main__":
    application = create_app()
    if application.config.get("SQLALCHEMY_DATABASE_URI", "").startswith("sqlite:"):
        with application.app_context():
            db.create_all()
    application.run(host="0.0.0.0", port=5000, debug=True)
