"""仅合并同一进程内正在执行的只读操作，完成后不保留值或异常。"""

from concurrent.futures import Future
from threading import Lock

from .domain import Fault


class SingleFlight:
    def __init__(self, capacity=40):
        self._capacity = capacity
        self._lock = Lock()
        self._pending = {}

    def read(self, key, fetch, *, timeout=2):
        if timeout <= 0:
            raise Fault(50301)
        with self._lock:
            pending = self._pending.get(key)
            leader = pending is None
            if leader:
                if len(self._pending) >= self._capacity:
                    raise Fault(50301)
                pending = self._pending[key] = Future()

        if not leader:
            try:
                return pending.result(timeout=timeout)
            except TimeoutError as exc:
                raise Fault(50301) from exc

        # 取数和等待都在锁外。先撤下键再唤醒等待者，避免下一次读取沿用旧状态。
        try:
            result = fetch()
        except BaseException as exc:
            with self._lock:
                del self._pending[key]
            pending.set_exception(exc)
            raise
        with self._lock:
            del self._pending[key]
        pending.set_result(result)
        return result
