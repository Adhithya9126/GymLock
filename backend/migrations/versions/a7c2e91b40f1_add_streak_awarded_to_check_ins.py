"""add streak_awarded to check_ins and index razorpay_payment_id

Revision ID: a7c2e91b40f1
Revises: 135c5cf25712
Create Date: 2026-12-07 02:00:00.000000

"""
from alembic import op
import sqlalchemy as sa


# revision identifiers, used by Alembic.
revision = 'a7c2e91b40f1'
down_revision = '135c5cf25712'
branch_labels = None
depends_on = None


def upgrade():
    with op.batch_alter_table('check_ins', schema=None) as batch_op:
        batch_op.add_column(
            sa.Column('streak_awarded', sa.Boolean(), nullable=False, server_default=sa.false())
        )

    with op.batch_alter_table('wallet_transactions', schema=None) as batch_op:
        batch_op.create_index(
            batch_op.f('ix_wallet_transactions_razorpay_payment_id'),
            ['razorpay_payment_id'],
            unique=False,
        )


def downgrade():
    with op.batch_alter_table('wallet_transactions', schema=None) as batch_op:
        batch_op.drop_index(batch_op.f('ix_wallet_transactions_razorpay_payment_id'))

    with op.batch_alter_table('check_ins', schema=None) as batch_op:
        batch_op.drop_column('streak_awarded')
