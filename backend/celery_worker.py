"""
Celery worker entry point.
Run with:
  celery -A celery_worker.celery worker --loglevel=info
  celery -A celery_worker.celery beat --loglevel=info
"""
from app import create_app
from tasks.judgment_engine import make_celery

flask_app = create_app()
celery = make_celery(flask_app)

# Register the judgment task so Celery discovers it
@celery.task(name="tasks.judgment_engine.run_judgment")
def run_judgment_task():
    from tasks.judgment_engine import run_judgment
    run_judgment()
