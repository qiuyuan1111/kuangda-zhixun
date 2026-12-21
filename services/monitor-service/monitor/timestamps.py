"""事件和 MySQL DATETIME(3) 共用 UTC 毫秒，写入前截断，避免数据库四舍五入。"""

from datetime import UTC, datetime


def utc_millis(value: datetime) -> datetime:
    if value.utcoffset() is None:
        raise ValueError("时间缺少时区")
    utc = value.astimezone(UTC)
    return utc.replace(microsecond=utc.microsecond // 1000 * 1000)


def db_time(value: datetime) -> datetime:
    return utc_millis(value).replace(tzinfo=None)
