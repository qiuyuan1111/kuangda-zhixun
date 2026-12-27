"""Bounded connections are used only for reads. Never replay a transaction."""

from unittest.mock import MagicMock, Mock

import pymysql
import pytest

from monitor.domain import Fault
from monitor.infrastructure.mysql import MySQL, ReadPool


def test_pool_reuses_only_committed_connections_and_closes_idle_and_busy_leases():
    db = MySQL({}, 24)
    one, two = MagicMock(), MagicMock()
    db._connect = Mock(side_effect=[one, two])
    pool = ReadPool(db, capacity=2, timeout=0.01)
    with pool.transaction() as first:
        first.execute("SELECT 1")
    one.commit.assert_called_once()
    with pool.transaction() as current:
        assert current is first
        one.ping.assert_called_once_with(reconnect=False)
        with pool.transaction() as parallel:
            assert parallel is not current
            with pytest.raises(Fault, match="50301"), pool.transaction():
                pytest.fail("pool exhausted")
        pool.close()
        two.close.assert_called_once()
        one.close.assert_not_called()
    one.close.assert_called_once()
    with pytest.raises(Fault, match="50301"), pool.transaction():
        pytest.fail("closed pool")
    assert db._connect.call_count == 2


def test_connection_may_be_replaced_before_a_read_but_not_during_it():
    db = MySQL({}, 24)
    original, replacement, next_one = MagicMock(), MagicMock(), MagicMock()
    db._connect = Mock(side_effect=[original, replacement, next_one])
    pool = ReadPool(db, capacity=1, timeout=0.01)
    with pool.transaction():
        pass
    original.ping.side_effect = pymysql.OperationalError(2006, "gone")
    replacement.rollback.side_effect = pymysql.InterfaceError(0, "socket already closed")
    with pytest.raises(Fault, match="50301"), pool.transaction():
        raise pymysql.OperationalError(2013, "lost")
    original.close.assert_called_once()
    replacement.rollback.assert_called_once()
    replacement.close.assert_called_once()
    assert db._connect.call_count == 2
    with pool.transaction():
        pass
    next_one.commit.assert_called_once()
    pool.close()


def test_connect_or_commit_error_does_not_consume_a_slot():
    db = MySQL({}, 24)
    bad, good = MagicMock(), MagicMock()
    bad.commit.side_effect = pymysql.OperationalError(2013, "lost")
    db._connect = Mock(side_effect=[pymysql.OperationalError(2003, "unreachable"), bad, good])
    pool = ReadPool(db, capacity=1, timeout=0.01)
    for _ in range(2):
        with pytest.raises(Fault, match="50301"), pool.transaction():
            pass
    bad.close.assert_called_once()
    with pool.transaction():
        pass
    good.commit.assert_called_once()
    pool.close()
    good.close.assert_called_once()
